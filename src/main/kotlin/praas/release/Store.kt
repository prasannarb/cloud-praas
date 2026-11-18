package praas.release

import praas.Csv
import praas.Key
import praas.Schema
import java.io.File
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Ten "regions" as folders on one machine. Each region keeps immutable versions:
 *   <root>/regions/<region>/versions/<release>/catalog.csv
 * and one global pointer names the live release for every region at once:
 *   <root>/RELEASE
 * A version is written to a temporary folder and moved into place in one atomic rename, and is never
 * overwritten. Flipping the pointer is also one atomic rename, so a reader that follows the pointer sees
 * either the old release in every region or the new one in every region.
 */
class Store(val root: File, val schema: Schema) {
    val pointer = File(root, "RELEASE")

    fun regionDir(region: String) = File(root, "regions/$region")
    fun versionDir(region: String, release: String) = File(regionDir(region), "versions/$release")
    fun catalogFile(region: String, release: String) = File(versionDir(region, release), "catalog.csv")

    /** Writes one region's catalog for a release. [crashAfter] simulates a process dying part-way through the write. */
    fun writeVersion(region: String, release: String, rows: List<Triple<Key, String, BigDecimal>>, crashAfter: Int? = null) {
        val target = versionDir(region, release)
        val body = rows.joinToString("") { (k, sku, p) ->
            (listOf(k.family, k.size) + k.base + k.option + listOf(sku, p.toPlainString())).joinToString(",") { Csv.quote(it) } + "\n" }
        val digest = sha256("# release=$release region=$region\n" + body)
        if (target.exists()) {
            // Immutable: a retry may only find the identical version. Any other content under the same id fails.
            check(manifest(region, release) == Manifest(release, rows.size, digest)) { "version $release in $region exists with different content" }
            check(verifiedRead(region, release) == release) { "version $release in $region is corrupt: its body does not match its manifest" }
            return
        }
        val tmp = File(regionDir(region), "versions/.tmp-$release-${UUID.randomUUID()}")
        tmp.mkdirs()
        File(tmp, "catalog.csv").bufferedWriter().use { w ->
            w.write("# release=$release region=$region"); w.newLine()
            rows.forEachIndexed { i, (k, sku, p) ->
                if (crashAfter != null && i == crashAfter) { w.flush(); throw SimulatedCrash("crashed after $i of ${rows.size} rows in $region") }
                w.write((listOf(k.family, k.size) + k.base + k.option + listOf(sku, p.toPlainString())).joinToString(",") { Csv.quote(it) })
                w.newLine()
            }
        }
        File(tmp, "MANIFEST").writeText("release=$release\nrows=${rows.size}\nsha256=$digest\n")
        target.parentFile.mkdirs()
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    data class Manifest(val release: String, val rows: Int, val sha256: String)

    fun manifest(region: String, release: String): Manifest {
        val m = File(versionDir(region, release), "MANIFEST").readLines().associate { it.substringBefore("=") to it.substringAfter("=") }
        return Manifest(m.getValue("release"), m.getValue("rows").toInt(), m.getValue("sha256"))
    }

    /**
     * A reader's full check of one region's catalog for a release: the whole file is read and must match the
     * manifest's release id, row count and SHA-256. Returns the release id read, or null if the copy is incomplete
     * or corrupt, in which case the reader must fail closed and serve nothing from it.
     */
    fun verifiedRead(region: String, release: String): String? = runCatching {
        val text = catalogFile(region, release).readText()
        val m = manifest(region, release)
        val rows = text.lines().drop(1).count { it.isNotBlank() }
        val id = text.lineSequence().first().substringAfter("release=").substringBefore(" ")
        if (m.release == release && id == release && rows == m.rows && sha256(text) == m.sha256) id else null
    }.getOrNull()

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Reads one region's catalog for a release: rows in file order (duplicates kept, so S1 can see them). */
    fun readVersion(region: String, release: String): List<Triple<Key, String, BigDecimal>> {
        val nb = schema.baseDims.size
        val no = schema.optionDims.size
        return catalogFile(region, release).readLines().drop(1).filter { it.isNotBlank() }.map { l ->
            val f = Csv.parseLine(l)
            Triple(Key(f[0], f[1], f.subList(2, 2 + nb), f.subList(2 + nb, 2 + nb + no)), f[2 + nb + no], BigDecimal(f[3 + nb + no]))
        }
    }

    fun header(region: String, release: String): String = catalogFile(region, release).bufferedReader().use { it.readLine() }

    fun current(): String? = if (pointer.exists()) pointer.readText().trim() else null

    /** One digest for a release across regions: the SHA-256 of every region's manifest, in region order. */
    fun releaseDigest(regions: List<String>, release: String): String =
        sha256(regions.joinToString("\n") { r -> manifest(r, release).let { "$r ${it.rows} ${it.sha256}" } })

    /**
     * Launch: compare-and-swap of the global pointer. Under an exclusive lock, the pointer must still name
     * [expected] (the release the candidate was validated against), and every region's copy of [release] must
     * pass its manifest check and match the approved [digest]. Otherwise the launch fails and the pointer
     * does not move, so a stale or losing candidate can never replace a newer release.
     */
    fun flipIf(expected: String?, release: String, regions: List<String>, digest: String, crash: String? = null) {
        val lock = File(root, ".launch.lock")
        java.io.RandomAccessFile(lock, "rw").channel.use { ch ->
            ch.lock().use {
                // Idempotent: a retry of a launch that already happened (the pointer moved, but the caller never
                // heard back) succeeds without touching the pointer, even if a later release is live by now.
                if (launched(release, digest)) return
                if (current() == release && releaseDigest(regions, release) == digest) { receipt(expected, release, digest); return }
                check(current() == expected) { "launch of $release refused: live release is ${current()}, validated against $expected" }
                regions.forEach { r -> check(verifiedRead(r, release) == release) { "launch of $release refused: $r copy fails its manifest check" } }
                check(releaseDigest(regions, release) == digest) { "launch of $release refused: content differs from what was approved" }
                // Record the intent before the rename. If the process dies between the rename and the receipt,
                // the intent plus either the live pointer or a later launch from this release proves it went live.
                // A release id names one content. Reusing it for different content would make the records ambiguous.
                check(!receipts.exists() || receipts.readLines().none { it.split(" ").let { p -> p[1] == release && p[2] != digest } }) {
                    "launch of $release refused: this release id was already used for other content"
                }
                record("prepared", expected, release, digest)
                if (crash == "before-rename") error("simulated crash before the rename")
                flip(release)
                if (crash == "after-rename") error("simulated crash after the rename")
                receipt(expected, release, digest)
            }
        }
    }

    private val receipts get() = File(root, "LAUNCHES")

    private fun record(kind: String, expected: String?, release: String, digest: String) =
        receipts.appendText("$kind $release $digest ${expected ?: "-"}\n")

    /** One line per completed launch: the release, its approved digest and the baseline it replaced. */
    private fun receipt(expected: String?, release: String, digest: String) = record("done", expected, release, digest)

    /**
     * True if this exact release and digest went live. A completed receipt proves it. A prepared record without
     * a receipt proves it only if the pointer still names the release, or a later launch was validated against
     * it, which the lock allows only while the release is live.
     */
    fun launched(release: String, digest: String): Boolean {
        if (!receipts.exists()) return false
        val lines = receipts.readLines().map { it.split(" ") }
        if (lines.any { it[0] == "done" && it[1] == release && it[2] == digest }) return true
        val prep = lines.indexOfFirst { it[0] == "prepared" && it[1] == release && it[2] == digest }
        if (prep < 0) return false
        // A release id is bound to one digest, so later evidence about the id is evidence about this digest.
        if (lines.any { it[1] == release && it[2] != digest }) return false
        return current() == release || lines.drop(prep + 1).any { it[3] == release }
    }

    /** Atomic flip of the global pointer. */
    fun flip(release: String) {
        val tmp = File(root, ".RELEASE-${UUID.randomUUID()}")
        tmp.writeText(release)
        Files.move(tmp.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Temporary folders left behind by crashed writes. Readers never see them: nothing points at them. */
    fun leftovers(regions: List<String>) = regions.sumOf { r ->
        File(regionDir(r), "versions").listFiles { f -> f.name.startsWith(".tmp-") }?.size ?: 0
    }
}

class SimulatedCrash(msg: String) : RuntimeException(msg)

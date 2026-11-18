package praas

import java.io.File
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import praas.release.Store

class RoundTripTest {
    private val aws = Aws.load(File("fixtures/aws/us-east-1_m5_r5_20261107.csv"))
    private val azure = Azure.load(File("fixtures/azure/eastus_vm_20261115.csv.gz"))
    private val gcp = Gcp.load(File("fixtures/gcp/us-east1_compute_20261115.csv.gz"))

    @Test
    fun `aws fixture has the expected On-Demand rows`() {
        assertEquals(2002, aws.rows.size)
    }

    @Test
    fun `round trip reproduces each published list exactly`() {
        for (l in listOf(aws, azure, gcp)) {
            val diff = Diff.run(Compile.run(Infer.model(l)).prices, l.prices)
            assertTrue(diff.isEmpty, "${l.schema.provider}: wrong=${diff.wrongPrice.take(3)} missing=${diff.missing.take(3)} extra=${diff.extra.take(3)}")
        }
    }

    @Test
    fun `worked example m5 xlarge Windows with SQL Std`() {
        val model = Infer.model(aws)
        val key = Key("m5", "xlarge", listOf("Shared", "Used"), listOf("Windows", "SQL Std", "No License required"))
        assertEquals(0, BigDecimal("0.856").compareTo(Compile.price(model, key)))
    }

    @Test
    fun `late usage is rated at the version in force on its charge date`() {
        val k = aws.rows.first().key
        val v1 = Version("v1", Instant.EPOCH, mapOf(k to BigDecimal("1")))
        val v2 = Version("v2", Instant.parse("2026-11-16T08:00:00Z"), mapOf(k to BigDecimal("2")))
        val r = Rater.unchecked(mapOf("s" to k), listOf(v2, v1))
        val late = Usage("a", "r", "s", Instant.parse("2026-11-10T08:00:00Z"), Instant.parse("2026-11-11T08:00:00Z"), BigDecimal.TEN, "Hrs")
        assertEquals("v1", r.rate(late).version)
        assertEquals(0, BigDecimal.TEN.compareTo(r.rate(late).cost))
    }

    @Test
    fun `azure and gcp names parse`() {
        assertEquals(Triple("E*as_v5", "8-4", 8), Azure.parseArm("Standard_E8-4as_v5"))
        val p = Gcp.parse("Commitment v1: N2D AMD Ram in Americas for 3 Years")!!
        assertEquals("N2D", p.first); assertEquals("Memory", p.second)
        assertEquals(listOf("Commitment v1", "Predefined", "Shared", "3 Year"), p.third.second)
    }

    @Test
    fun `csv parser handles quotes and commas`() {
        assertEquals(listOf("a", "b,c", "d\"e"), Csv.parseLine("\"a\",\"b,c\",\"d\"\"e\""))
    }

    @Test
    fun `held-out r5 offered set is predicted exactly from m5 rules`() {
        val train = aws.rows.filter { it.key.family == "m5" }
        val test = aws.rows.filter { it.key.family == "r5" }
        val (vcpu, base) = Infer.rateCard(aws.schema, test)
        val model = Infer.model(aws.schema, train)
            .withRateCard(listOf("r5"), mapOf("r5" to test.map { it.key.size }.distinct().sorted()), vcpu, base)
        val d = Diff.run(Compile.run(model).prices, test.associate { it.key to it.price })
        assertEquals(0, d.missing.size); assertEquals(0, d.extra.size)
    }

    @Test
    fun `a missing base rate is never priced as zero`() {
        val model = Infer.model(aws)
        val key = Key("m5", "xlarge", listOf("Shared", "Used"), listOf("Windows", "SQL Std", "No License required"))
        val noBase = model.copy(baseRates = model.baseRates - BaseKey("m5", "xlarge", listOf("Shared", "Used")))
        assertNull(Compile.price(noBase, key))
        assertNull(Compile.price(noBase, key.copy(option = aws.schema.baseOption)))
    }

    @Test
    fun `a charge period that crosses a price change is split by time`() {
        val k = aws.rows.first().key
        val t = Instant.parse("2026-11-16T08:00:00Z")
        val r = Rater.unchecked(mapOf("s" to k), listOf(Version("v1", Instant.EPOCH, mapOf(k to BigDecimal.ONE)), Version("v2", t, mapOf(k to BigDecimal("2")))))
        val u = Usage("a", "r", "s", t.minusSeconds(3600), t.plusSeconds(3600), BigDecimal("2"), "Hrs")
        assertEquals(0, BigDecimal("3").compareTo(r.rate(u).cost))
        val atBoundary = u.copy(start = t, end = t.plusSeconds(3600), quantity = BigDecimal.ONE)
        assertEquals("v2", r.rate(atBoundary).version)
    }

    @Test
    fun `a retried write must match the stored content and readers verify every byte`() {
        val dir = kotlin.io.path.createTempDirectory("store").toFile()
        val store = Store(dir, aws.schema)
        val k = aws.rows.first().key
        store.writeVersion("r01", "v1", listOf(Triple(k, "sku", BigDecimal.ONE)))
        store.writeVersion("r01", "v1", listOf(Triple(k, "sku", BigDecimal.ONE)))
        assertFailsWith<IllegalStateException> { store.writeVersion("r01", "v1", listOf(Triple(k, "sku", BigDecimal("999")))) }
        assertEquals("v1", store.verifiedRead("r01", "v1"))
        val f = store.catalogFile("r01", "v1"); f.writeText(f.readText().lines().first() + "\n")
        assertNull(store.verifiedRead("r01", "v1"))
        dir.deleteRecursively()
    }

    @Test
    fun `usage in the wrong unit is not rated`() {
        val row = aws.rows.first()
        val r = Rater(mapOf(row.sku to row.key), listOf(Version("v1", Instant.EPOCH, mapOf(row.key to row.price))), mapOf(row.sku to row.unit))
        val t = Instant.parse("2026-11-10T00:00:00Z")
        val ok = Usage("a", "r", row.sku, t, t.plusSeconds(3600), BigDecimal.ONE, row.unit)
        assertEquals(0, row.price.compareTo(r.rate(ok).cost))
        assertNull(r.rate(ok.copy(unit = "GiB")).cost)
        // Fail closed: a SKU with no unit metadata is not rated.
        val noMeta = Rater(mapOf(row.sku to row.key), listOf(Version("v1", Instant.EPOCH, mapOf(row.key to row.price))), emptyMap())
        assertNull(noMeta.rate(ok).cost)
    }

    @Test
    fun `charge periods are checked and split to the nanosecond`() {
        val k = aws.rows.first().key
        val t = Instant.parse("2026-11-16T08:00:00Z")
        val r = Rater.unchecked(mapOf("s" to k), listOf(Version("v1", Instant.EPOCH, mapOf(k to BigDecimal.ONE)), Version("v2", t, mapOf(k to BigDecimal("2")))))
        val tiny = Usage("a", "r", "s", t.minusNanos(1), t.plusNanos(1), BigDecimal("2"), "Hrs")
        assertEquals(0, BigDecimal("3").compareTo(r.rate(tiny).cost))
        assertFailsWith<IllegalArgumentException> { r.rate(tiny.copy(end = tiny.start)) }
    }

    @Test
    fun `a retry over a corrupt body fails and a stale launch is refused`() {
        val dir = kotlin.io.path.createTempDirectory("store2").toFile()
        val store = Store(dir, aws.schema)
        val k = aws.rows.first().key
        val rows = listOf(Triple(k, "sku", BigDecimal.ONE))
        store.writeVersion("r01", "v1", rows)
        val f = store.catalogFile("r01", "v1"); val good = f.readText()
        f.writeText(good.replace(",1\n", ",7\n"))
        assertFailsWith<IllegalStateException> { store.writeVersion("r01", "v1", rows) }
        f.writeText(good)
        store.writeVersion("r01", "v2", listOf(Triple(k, "sku", BigDecimal("2"))))
        store.writeVersion("r01", "v3", listOf(Triple(k, "sku", BigDecimal("3"))))
        store.flipIf(null, "v1", listOf("r01"), store.releaseDigest(listOf("r01"), "v1"))
        store.flipIf("v1", "v2", listOf("r01"), store.releaseDigest(listOf("r01"), "v2"))
        assertFailsWith<IllegalStateException> { store.flipIf("v1", "v3", listOf("r01"), store.releaseDigest(listOf("r01"), "v3")) }
        assertFailsWith<IllegalStateException> { store.flipIf("v2", "v3", listOf("r01"), "0".repeat(64)) }
        assertEquals("v2", store.current())
        dir.deleteRecursively()
    }

    @Test
    fun `a launch retried after it committed succeeds and never rolls back a later release`() {
        val dir = kotlin.io.path.createTempDirectory("store3").toFile()
        val store = Store(dir, aws.schema)
        val k = aws.rows.first().key
        val r = listOf("r01")
        for ((v, p) in listOf("v1" to "1", "v2" to "2", "v3" to "3")) store.writeVersion("r01", v, listOf(Triple(k, "sku", BigDecimal(p))))
        fun d(v: String) = store.releaseDigest(r, v)
        store.flipIf(null, "v1", r, d("v1"))
        store.flipIf("v1", "v2", r, d("v2"))
        store.flipIf("v1", "v2", r, d("v2"))           // retry after the pointer moved
        assertEquals("v2", store.current())
        store.flipIf("v2", "v3", r, d("v3"))
        store.flipIf("v1", "v2", r, d("v2"))           // a very late retry of v2 does not roll v3 back
        assertEquals("v3", store.current())
        assertFailsWith<IllegalStateException> { store.flipIf("v1", "v2", r, "0".repeat(64)) }
        dir.deleteRecursively()
    }

    @Test
    fun `a launch interrupted after its rename is recognised even after a successor launches`() {
        val dir = kotlin.io.path.createTempDirectory("store4").toFile()
        val store = Store(dir, aws.schema)
        val k = aws.rows.first().key
        val r = listOf("r01")
        for ((v, p) in listOf("v0" to "0", "v1" to "1", "v2" to "2", "v3" to "3")) store.writeVersion("r01", v, listOf(Triple(k, "sku", BigDecimal(p))))
        fun d(v: String) = store.releaseDigest(r, v)
        store.flipIf(null, "v0", r, d("v0"))
        assertFailsWith<IllegalStateException> { store.flipIf("v0", "v1", r, d("v1"), crash = "after-rename") }
        assertEquals("v1", store.current())
        store.flipIf("v1", "v2", r, d("v2"))
        store.flipIf("v0", "v1", r, d("v1"))           // retry of v1 reports success and leaves v2 live
        assertEquals("v2", store.current())
        // A launch that died before its rename never went live: it does not count as launched, and its retry launches it.
        assertFailsWith<IllegalStateException> { store.flipIf("v2", "v3", r, d("v3"), crash = "before-rename") }
        assertEquals("v2", store.current())
        assertTrue(!store.launched("v3", d("v3")))
        store.flipIf("v2", "v3", r, d("v3"))
        assertEquals("v3", store.current())
        dir.deleteRecursively()
    }

    @Test
    fun `a release id is bound to one digest, so a failed attempt is never counted as launched`() {
        val dir = kotlin.io.path.createTempDirectory("store5").toFile()
        val store = Store(dir, aws.schema)
        val k = aws.rows.first().key
        val r = listOf("r01")
        for ((v, p) in listOf("v0" to "0", "v1" to "1", "v2" to "2")) store.writeVersion("r01", v, listOf(Triple(k, "sku", BigDecimal(p))))
        fun d(v: String) = store.releaseDigest(r, v)
        store.flipIf(null, "v0", r, d("v0"))
        assertFailsWith<IllegalStateException> { store.flipIf("v0", "v1", r, d("v1"), crash = "before-rename") }
        // Versions are immutable, so v1 cannot be rewritten with other content under the same id.
        assertFailsWith<IllegalStateException> { store.writeVersion("r01", "v1", listOf(Triple(k, "sku", BigDecimal("1.5")))) }
        store.flipIf("v0", "v1", r, d("v1"))
        store.flipIf("v1", "v2", r, d("v2"))
        // Later launches from v1 prove only that v1's own digest went live, never another digest under the same id.
        assertTrue(store.launched("v1", d("v1")))
        assertTrue(!store.launched("v1", "0".repeat(64)))
        assertEquals("v2", store.current())
        dir.deleteRecursively()
    }
}

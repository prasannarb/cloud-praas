package praas

import java.io.File
import java.math.BigDecimal

/**
 * Adapter for the Google Cloud Billing Catalog API (Compute Engine SKUs), exported to CSV.
 * Google prices a machine by component: one SKU per vCPU-hour and one per GiB-hour of memory.
 * The machine series, purchase program, custom shape and sole tenancy are folded into the description.
 * So here the "family" is the machine series and the "size" is the component (vCPU or Memory).
 */
object Gcp {
    val SCHEMA = Schema(
        provider = "Google Cloud",
        baseDims = listOf("location"),
        optionDims = listOf("program", "shape", "tenancy", "term"),
        baseOption = listOf("Standard", "Predefined", "Shared", "None"),
    )

    private val PROGRAMS = listOf(
        "Spot Preemptible ", "Commitment v1: ", "Sole Tenancy Premium for ", "Sole Tenancy Overcommit Premium for ",
        "Committed Use Discount Premium for ", "DWS Defined Duration ", "DWS Calendar Mode ", "Reserved ",
        "Memory Optimized Upgrade Premium for ",
    )
    private val DESC = Regex(
        """^(?<series>.*?)\s*(?<shape>Custom Extended |Custom )?(?<sole>Sole Tenancy )?(?:Instance )?""" +
            """(?<res>Core|Cpu|Ram|RAM)(?: running)? in (?<geo>.+?)(?: for (?<years>\d) Years?)?(?: in Calendar Mode)?$""")

    /** Description -> (series, component, location, option values), or null if it does not parse. */
    fun parse(description: String): Triple<String, String, Pair<String, List<String>>>? {
        val program = PROGRAMS.firstOrNull { description.startsWith(it) }
        val m = DESC.matchEntire(description.removePrefix(program ?: "")) ?: return null
        val g = m.groups
        val series = g["series"]!!.value.replace(Regex(""" (AMD|Arm|Intel)\b"""), "").trim().ifEmpty { "N1" }
        val resource = if (g["res"]!!.value in setOf("Core", "Cpu")) "vCPU" else "Memory"
        val option = listOf(
            program?.trim()?.removeSuffix(":")?.removeSuffix(" for") ?: "Standard",
            g["shape"]?.value?.trim() ?: "Predefined",
            if (g["sole"] != null) "Sole Tenancy" else "Shared",
            g["years"]?.value?.let { "$it Year" } ?: "None",
        )
        return Triple(series, resource, g["geo"]!!.value to option)
    }

    fun load(file: File): PublishedList {
        val all = Csv.read(file)
        val comp = all.filter { it["resourceGroup"] in setOf("CPU", "RAM") }
        val rows = linkedMapOf<Key, Row>()
        val unparsed = mutableListOf<String>()
        var duplicate = 0
        for (r in comp) {
            val d = r.getValue("description")
            val (series, resource, rest) = parse(d) ?: run { unparsed += d; null } ?: continue
            val key = Key(series, resource, listOf(rest.first), rest.second)
            if (key in rows) { duplicate++; continue }
            rows[key] = Row(key, 1, BigDecimal(r.getValue("unitPrice")).stripTrailingZeros(), r.getValue("skuId"), r.getValue("usageUnit"))
        }
        val notes = listOf(
            "${all.size - comp.size} SKUs that are not vCPU or memory components (GPU, local SSD, TPU, legacy shared-core) left out",
            "${unparsed.size} component descriptions that do not parse left out" +
                if (unparsed.isNotEmpty()) ", for example \"${unparsed.first()}\"" else "",
            "$duplicate components with the same key as an earlier SKU left out",
        )
        return PublishedList(SCHEMA, "Google Cloud Billing Catalog API, Compute Engine, us-east1", "retrieved 15 Nov 2026",
            rows.values.toList(), notes)
    }

    /** Predefined machine shapes used to show machine prices: name -> (series, vCPU, GiB). */
    val SHAPES = mapOf(
        "n2-standard-4" to Triple("N2", 4, 16), "n2d-standard-8" to Triple("N2D", 8, 32),
        "e2-standard-4" to Triple("E2", 4, 16), "c3-standard-8" to Triple("C3", 8, 32),
        "n4-standard-8" to Triple("N4", 8, 32), "c4-standard-8" to Triple("C4", 8, 30),
    )

    /** Machine price = vCPU x vCPU rate + GiB x memory rate, for one location and option. */
    fun machinePrice(prices: Map<Key, BigDecimal?>, series: String, vcpu: Int, gib: Int,
                     location: String, option: List<String>): BigDecimal? {
        val c = prices[Key(series, "vCPU", listOf(location), option)] ?: return null
        val m = prices[Key(series, "Memory", listOf(location), option)] ?: return null
        return c.multiply(BigDecimal(vcpu)).add(m.multiply(BigDecimal(gib))).stripTrailingZeros()
    }
}

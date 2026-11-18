package praas

import java.io.File
import java.math.BigDecimal

/**
 * Adapter for the Azure Retail Prices API (serviceName "Virtual Machines"), exported to CSV.
 * Azure folds dimensions into names: the operating system is in productName, Spot and
 * Low Priority are in skuName, and the family and vCPU count are in armSkuName.
 */
object Azure {
    val SCHEMA = Schema(
        provider = "Azure",
        baseDims = emptyList(),
        optionDims = listOf("service", "os", "capacity", "purchase"),
        baseOption = listOf("Virtual Machines", "Linux", "Regular", "Consumption"),
    )

    /** Standard_D4ds_v5 -> family D*ds_v5, size 4, 4 vCPU. Constrained sizes: Standard_E8-4as_v5 -> size 8-4. */
    private val ARM = Regex("""^Standard_([A-Z]+)(\d+)(-\d+)?(.*)$""")

    /**
     * The vCPU count is the nominal size by default. With [active], a constrained size (E8-4as_v5) counts its active
     * vCPUs (4), which is what Microsoft bills software licenses on for these sizes.
     */
    fun parseArm(arm: String, active: Boolean = false): Triple<String, String, Int>? {
        val m = ARM.matchEntire(arm) ?: return null
        val (series, n, constrained, rest) = m.destructured
        val v = if (active && constrained.isNotEmpty()) constrained.drop(1).toInt() else n.toInt()
        return Triple("$series*$rest", n + constrained, v)
    }

    fun load(file: File, active: Boolean = false): PublishedList {
        val all = Csv.read(file)
        val hourly = all.filter { it["type"] in setOf("Consumption", "DevTestConsumption") }
        val byKey = linkedMapOf<Key, Pair<Row, String>>()
        var unparsed = 0
        var superseded = 0
        for (r in hourly) {
            val (family, size, vcpu) = parseArm(r.getValue("armSkuName"), active) ?: run { unparsed++; null } ?: continue
            val product = r.getValue("productName")
            val sku = r.getValue("skuName")
            val key = Key(family, size, emptyList(), listOf(
                if (product.contains("Cloud Services") || product.contains("CloudServices")) "Cloud Services" else "Virtual Machines",
                if (product.contains("Windows")) "Windows" else "Linux",
                when { sku.endsWith("Spot") -> "Spot"; sku.endsWith("Low Priority") -> "Low Priority"; else -> "Regular" },
                r.getValue("type"),
            ))
            val row = Row(key, vcpu, BigDecimal(r.getValue("retailPrice")).stripTrailingZeros(),
                r.getValue("skuId") + "/" + r.getValue("type"), r.getValue("unitOfMeasure"))
            val start = r.getValue("effectiveStartDate")
            val prev = byKey[key]
            if (prev != null) superseded++
            if (prev == null || start > prev.second) byKey[key] = row to start
        }
        val notes = listOf(
            "${all.size - hourly.size} reservation rows left out (priced per term, not per hour)",
            "$unparsed hourly rows whose armSkuName does not follow Standard_<series><vCPU>... (Basic tier and a few others) left out",
            "$superseded rows with the same key and an older effectiveStartDate left out",
        )
        return PublishedList(SCHEMA, "Azure Retail Prices API, Virtual Machines, eastus", "retrieved 15 Nov 2026",
            byKey.values.map { it.first }, notes)
    }
}

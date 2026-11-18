package praas

import java.io.File
import java.math.BigDecimal

/** Adapter for the AWS Price List API bulk CSV (AmazonEC2). */
object Aws {
    val SCHEMA = Schema(
        provider = "AWS",
        baseDims = listOf("tenancy", "capacity"),
        optionDims = listOf("os", "software", "license"),
        baseOption = listOf("Linux", "NA", "No License required"),
    )

    /**
     * Keeps the On-Demand hourly rows of the "Compute Instance" product family, streaming the file
     * so the full 300 MB regional list fits in memory. The first five lines are metadata.
     * [families], if given, limits the rows to those instance families.
     */
    fun load(file: File, families: Set<String>? = null): PublishedList = Csv.reader(file).use { r ->
        val meta = (1..5).associate { Csv.parseLine(r.readLine()).let { it[0] to it[1] } }
        val header = Csv.parseLine(r.readLine())
        val col = header.withIndex().associate { it.value to it.index }
        val iFam = col.getValue("Product Family"); val iTerm = col.getValue("TermType"); val iUnit = col.getValue("Unit")
        val rows = ArrayList<Row>()
        var nonNumericVcpu = 0
        r.lineSequence().forEach { line ->
            if (!line.contains("OnDemand") || !line.contains("Compute Instance")) return@forEach
            val f = Csv.parseLine(line)
            if (f[iFam] != "Compute Instance" || f[iTerm] != "OnDemand" || f[iUnit] != "Hrs") return@forEach
            fun v(n: String) = f[col.getValue(n)]
            val parts = v("Instance Type").split(".", limit = 2)
            if (parts.size != 2) return@forEach
            if (families != null && parts[0] !in families) return@forEach
            val vcpu = v("vCPU").toIntOrNull() ?: run { nonNumericVcpu++; return@forEach }
            rows += Row(
                Key(parts[0], parts[1], listOf(v("Tenancy"), v("CapacityStatus")),
                    listOf(v("Operating System"), v("Pre Installed S/W"), v("License Model"))),
                vcpu, BigDecimal(v("PricePerUnit")).stripTrailingZeros(), v("SKU"), "Hrs",
            )
        }
        PublishedList(SCHEMA, "AWS Price List API, AmazonEC2, us-east-1",
            meta.getValue("Version"), rows,
            if (nonNumericVcpu > 0) listOf("$nonNumericVcpu rows without a numeric vCPU count skipped") else emptyList())
    }
}

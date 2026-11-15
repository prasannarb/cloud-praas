package praas

import java.io.File
import java.math.BigDecimal

/**
 * One offered combination of dimension values: the catalog key of the paper.
 * vCPU is not a dimension; it is derived from the instance size.
 */
data class Offer(
    val family: String,
    val size: String,
    val tenancy: String,
    val capacity: String,
    val os: String,
    val software: String,
    val license: String,
) {
    val option: Option get() = Option(os, software, license)
    override fun toString() = "$family.$size|$tenancy|$capacity|$os|$software|$license"
}

/** The OS / pre-installed software / licence choice that add-on rules are keyed by. */
data class Option(val os: String, val software: String, val license: String) {
    override fun toString() = listOf(os, software, license).filter { it != "NA" }.joinToString(" + ")
}

/** One published On-Demand price row. */
data class PriceRow(val offer: Offer, val vcpu: Int, val price: BigDecimal, val sku: String)

/** Header lines of an AWS price-list CSV that identify exactly which list was used. */
data class ListVersion(val version: String, val publicationDate: String)

object PriceList {
    /** The base option: other options are priced as an add-on over it. */
    val BASE = Option("Linux", "NA", "No License required")

    /** Dimension names in the order used for keys, filter rules and reports. */
    val DIMENSIONS = listOf("size", "tenancy", "capacity", "os", "software", "license")

    fun dimension(o: Offer, name: String): String = when (name) {
        "size" -> o.size; "tenancy" -> o.tenancy; "capacity" -> o.capacity
        "os" -> o.os; "software" -> o.software; "license" -> o.license
        else -> error("unknown dimension $name")
    }

    /**
     * Reads an AWS Price List API bulk CSV (EC2) and keeps the On-Demand hourly rows of
     * the "Compute Instance" product family. The first five lines are metadata.
     */
    fun load(file: File): Pair<ListVersion, List<PriceRow>> {
        val lines = file.readLines()
        val meta = lines.take(5).associate { l -> parseCsvLine(l).let { it[0] to it[1] } }
        val header = parseCsvLine(lines[5])
        val col = header.withIndex().associate { it.value to it.index }
        fun List<String>.f(name: String) = this[col.getValue(name)]
        val rows = lines.drop(6).map(::parseCsvLine)
            .filter { it.f("Product Family") == "Compute Instance" && it.f("TermType") == "OnDemand" && it.f("Unit") == "Hrs" }
            .map { r ->
                val (family, size) = r.f("Instance Type").split(".", limit = 2)
                PriceRow(
                    Offer(family, size, r.f("Tenancy"), r.f("CapacityStatus"),
                        r.f("Operating System"), r.f("Pre Installed S/W"), r.f("License Model")),
                    r.f("vCPU").toInt(), BigDecimal(r.f("PricePerUnit")).stripTrailingZeros(), r.f("SKU"),
                )
            }
        return ListVersion(meta.getValue("Version"), meta.getValue("Publication Date")) to rows
    }

    /** Minimal RFC 4180 line parser: quoted fields, doubled quotes inside quotes. */
    fun parseCsvLine(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        var quoted = false
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }
}

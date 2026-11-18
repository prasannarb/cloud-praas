package praas

import java.math.BigDecimal
import java.math.RoundingMode

/** Human-readable summaries of the inferred rate rules (what a pricing team would write by hand). */
object Rules {
    fun describe(rule: OptionRule): String = when (rule) {
        is OptionRule.AddPerVcpu -> if (rule.table.keys == setOf(1)) "add \$${rule.table.getValue(1).toPlainString()}" else "add " + describeAddOn(rule.table)
        is OptionRule.Ratio -> "base × ${rule.factor.toPlainString()}"
    }

    /** Describe an add-on table (vCPU -> amount) by the simplest exact rule. */
    fun describeAddOn(table: Map<Int, BigDecimal>): String {
        val pts = table.toSortedMap()
        if (pts.values.all { it.signum() == 0 }) return "none (\$0)"
        val (vMax, pMax) = pts.entries.last()
        for (floor in listOf(1, 2, 4, 8)) {
            val c = pMax.divide(BigDecimal(maxOf(vMax, floor)), 6, RoundingMode.HALF_UP).stripTrailingZeros()
            if (pts.all { (v, p) -> c.multiply(BigDecimal(maxOf(v, floor))).compareTo(p) == 0 })
                return if (floor == 1) "\$${c.toPlainString()} × vCPU" else "\$${c.toPlainString()} × max(vCPU, $floor)"
        }
        // Flat fee that steps up with size: group consecutive sizes with the same amount.
        val steps = mutableListOf<Pair<Int, BigDecimal>>()
        for ((v, p) in pts) if (steps.isEmpty() || steps.last().second.compareTo(p) != 0) steps += v to p
        if (steps.size <= 3)
            return "flat " + steps.joinToString(", then ") { (v, p) -> "\$${p.toPlainString()} from $v vCPU" }
        return "per-size table (${pts.size} values)"
    }

    /** Describe a family's base price over sizes as a per-vCPU rate if it is exactly linear. */
    fun describeBase(prices: Map<Int, BigDecimal>): String {
        if (prices.values.all { it.signum() == 0 }) return "\$0"
        val (vMax, pMax) = prices.entries.maxBy { it.key }
        val c = pMax.divide(BigDecimal(vMax), 6, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (prices.all { (v, p) -> c.multiply(BigDecimal(v)).compareTo(p) == 0 })
            "\$${c.toPlainString()} × vCPU" else "per-size table (${prices.size} values)"
    }
}

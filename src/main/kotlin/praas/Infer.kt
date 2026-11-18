package praas

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Reverse direction: published rows -> catalog model. The same code runs on every provider.
 * Filter rules come from what is missing; rate rules from how prices differ.
 */
object Infer {
    fun model(list: PublishedList): CatalogModel = model(list.schema, list.rows)

    fun model(schema: Schema, rows: List<Row>): CatalogModel {
        val dims = schema.dims
        val keys = rows.map { it.key }
        val families = keys.map { it.family }.distinct().sorted()
        val sizes = keys.groupBy { it.family }.mapValues { (_, k) -> k.map { it.size }.distinct().sorted() }
        val domains = dims.withIndex().drop(1).associate { (i, d) -> d to keys.map { it.values[i] }.distinct().sorted() }
        val globalDomains = listOf(keys.map { it.size }.distinct().sorted()) + dims.drop(1).map { domains.getValue(it) }

        // Filter rules, step 1: value pairs that never appear together are forbidden.
        val forbidden = mutableSetOf<ForbiddenPair>()
        for (i in dims.indices) for (j in i + 1 until dims.size) {
            val seen = keys.map { it.values[i] to it.values[j] }.toSet()
            for (a in globalDomains[i]) for (b in globalDomains[j])
                if ((a to b) !in seen) forbidden += ForbiddenPair(dims[i], a, dims[j], b)
        }
        // Filter rules, step 2: combinations every pair allows but that are still absent, per family.
        val offered = keys.map { it.family to it.values }.toSet()
        val exclusions = mutableSetOf<Pair<String, List<String>>>()
        for (f in families)
            for (combo in cartesian(listOf(sizes.getValue(f)) + dims.drop(1).map { domains.getValue(it) }))
                if (allowedByPairs(dims, combo, forbidden) && (f to combo) !in offered) exclusions += f to combo

        val (vcpu, baseRates) = rateCard(schema, rows)
        val (rules, overrides) = optionRules(schema, rows, baseRates)
        return CatalogModel(schema, families, sizes, domains, forbidden, exclusions, vcpu, baseRates, rules, overrides)
    }

    /** The per-family inputs: vCPU per size and the base-option price for each combination of base dimensions. */
    fun rateCard(schema: Schema, rows: List<Row>): Pair<Map<Pair<String, String>, Int>, Map<BaseKey, BigDecimal>> {
        val vcpu = rows.associate { (it.key.family to it.key.size) to it.vcpu }
        val base = rows.filter { it.key.option == schema.baseOption }
            .associate { BaseKey(it.key.family, it.key.size, it.key.base) to it.price }
        return vcpu to base
    }

    private class Point(val family: String, val size: String, val vcpu: Int, val base: BigDecimal, val price: BigDecimal) {
        val delta: BigDecimal get() = price.subtract(base).stripTrailingZeros()
    }

    /**
     * For each option, try the two rule shapes and keep the one that more families follow exactly:
     * an amount added per vCPU count, or a factor on the base price. A family that does not follow
     * the chosen rule gets an override. Ties go to the first family in sorted order.
     */
    fun optionRules(schema: Schema, rows: List<Row>, baseRates: Map<BaseKey, BigDecimal>):
            Pair<Map<GroupKey, OptionRule>, Map<Pair<String, GroupKey>, Map<String, BigDecimal>>> {
        val groups = linkedMapOf<GroupKey, MutableList<Point>>()
        val orphans = linkedMapOf<Pair<String, GroupKey>, MutableMap<String, BigDecimal>>()
        for (r in rows.sortedWith(compareBy({ it.key.family }, { it.key.size }))) {
            val k = r.key
            if (k.option == schema.baseOption) continue
            val base = baseRates[BaseKey(k.family, k.size, k.base)]
            if (base == null) {
                // No base row for this option: record the whole published price as a per-family override.
                orphans.getOrPut(k.family to GroupKey(k.base, k.option)) { mutableMapOf() }[k.size] = r.price
                continue
            }
            groups.getOrPut(GroupKey(k.base, k.option)) { mutableListOf() } += Point(k.family, k.size, r.vcpu, base, r.price)
        }
        val rules = mutableMapOf<GroupKey, OptionRule>()
        val overrides = mutableMapOf<Pair<String, GroupKey>, Map<String, BigDecimal>>()
        for ((g, pts) in groups) {
            val byFamily = pts.groupBy { it.family }
            val add = OptionRule.AddPerVcpu(pts.groupBy { it.vcpu }.mapValues { (_, p) -> mode(p.map { it.delta }) })
            val ratio = ratioRule(pts)
            fun fits(rule: OptionRule, fp: List<Point>) = fp.all { apply(rule, it.base, it.vcpu)?.compareTo(it.price) == 0 }
            val addFit = byFamily.values.count { fits(add, it) }
            val ratioFit = ratio?.let { r -> byFamily.values.count { fits(r, it) } } ?: -1
            val rule = if (ratioFit > addFit) ratio!! else add
            rules[g] = rule
            for ((f, fp) in byFamily) if (!fits(rule, fp)) overrides[f to g] = fp.associate { it.size to it.delta }
        }
        for ((fg, bySize) in orphans) overrides[fg] = (overrides[fg] ?: emptyMap()) + bySize
        return rules to overrides
    }

    private fun ratioRule(pts: List<Point>): OptionRule.Ratio? {
        val usable = pts.filter { it.base.signum() > 0 }
        if (usable.isEmpty()) return null
        val scale = pts.maxOf { it.price.stripTrailingZeros().scale().coerceAtLeast(0) }
        var best: OptionRule.Ratio? = null
        var bestFit = -1
        for (digits in listOf(2, 3, 4, 6)) {
            val f = mode(usable.map { it.price.divide(it.base, digits, RoundingMode.HALF_UP).stripTrailingZeros() })
            val r = OptionRule.Ratio(f, scale)
            val fit = pts.count { apply(r, it.base, it.vcpu)?.compareTo(it.price) == 0 }
            if (fit > bestFit) { best = r; bestFit = fit }
        }
        return best
    }

    fun apply(rule: OptionRule, base: BigDecimal, vcpu: Int): BigDecimal? = when (rule) {
        is OptionRule.AddPerVcpu -> rule.table[vcpu]?.let { base.add(it).stripTrailingZeros() }
        is OptionRule.Ratio -> base.multiply(rule.factor).setScale(rule.scale, RoundingMode.HALF_UP).stripTrailingZeros()
    }

    /** Most common value; ties go to the value seen first. */
    private fun <T> mode(xs: List<T>): T {
        val counts = linkedMapOf<T, Int>()
        for (x in xs) counts[x] = (counts[x] ?: 0) + 1
        return counts.maxBy { it.value }.key
    }

    fun allowedByPairs(dims: List<String>, combo: List<String>, forbidden: Set<ForbiddenPair>): Boolean {
        for (i in dims.indices) for (j in i + 1 until dims.size)
            if (ForbiddenPair(dims[i], combo[i], dims[j], combo[j]) in forbidden) return false
        return true
    }

    fun cartesian(domains: List<List<String>>): Sequence<List<String>> = sequence {
        if (domains.isEmpty()) { yield(emptyList()); return@sequence }
        for (head in domains.first()) for (tail in cartesian(domains.drop(1))) yield(listOf(head) + tail)
    }
}

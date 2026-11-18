package praas

import java.math.BigDecimal

/** Result of compiling a model: every key the rules allow, with its price (null if no rate rule covers it). */
data class Compiled(val prices: Map<Key, BigDecimal?>, val combinations: Long)

/**
 * Forward direction, the paper's Stage 1 (scoped compilation), the same for every provider:
 * Cartesian product of dimension values -> filter rules -> rate rules -> catalog.
 */
object Compile {
    fun run(model: CatalogModel): Compiled {
        val s = model.schema
        val dims = s.dims
        val nb = s.baseDims.size
        val out = linkedMapOf<Key, BigDecimal?>()
        var combinations = 0L
        for (family in model.families) {
            val sizes = model.sizes[family] ?: continue
            for (combo in Infer.cartesian(listOf(sizes) + dims.drop(1).map { model.domains.getValue(it) })) {
                combinations++
                if (!Infer.allowedByPairs(dims, combo, model.forbiddenPairs)) continue
                if ((family to combo) in model.exclusions) continue
                val key = Key(family, combo[0], combo.subList(1, 1 + nb), combo.subList(1 + nb, combo.size))
                out[key] = price(model, key)
            }
        }
        return Compiled(out, combinations)
    }

    fun price(model: CatalogModel, k: Key): BigDecimal? {
        val vcpu = model.vcpu[k.family to k.size] ?: return null
        val base = model.baseRates[BaseKey(k.family, k.size, k.base)]
        if (k.option == model.schema.baseOption) return base
        val g = GroupKey(k.base, k.option)
        // An option published without its base row (it happens in real lists) is priced only by a reviewed
        // per-family override, which then holds the whole price. A shared rule never prices it from zero.
        model.overrides[k.family to g]?.let { o -> return o[k.size]?.let { (base ?: BigDecimal.ZERO).add(it).stripTrailingZeros() } }
        if (base == null) return null
        val rule = model.rules[g] ?: return null
        return Infer.apply(rule, base, vcpu)
    }
}

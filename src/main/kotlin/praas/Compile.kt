package praas

import java.math.BigDecimal

/** Result of compiling a model: every key the rules allow, with its price (null if no rate rule covers it). */
data class Compiled(val prices: Map<Offer, BigDecimal?>, val combinations: Long)

/**
 * Forward direction, the paper's Stage 1 (Algorithm 1, scoped compilation):
 * Cartesian product of dimension values -> filter rules -> rate rules -> catalog.
 */
object Compile {
    fun run(model: CatalogModel): Compiled {
        val dims = PriceList.DIMENSIONS
        val out = linkedMapOf<Offer, BigDecimal?>()
        var combinations = 0L
        for (family in model.families) {
            for (combo in Infer.cartesian(dims.map { model.domains.getValue(it) })) {
                combinations++
                if (!Infer.allowedByPairs(dims, combo, model.forbiddenPairs)) continue
                if (combo in model.exclusions) continue
                val offer = Offer(family, combo[0], combo[1], combo[2], combo[3], combo[4], combo[5])
                out[offer] = price(model, offer)
            }
        }
        return Compiled(out, combinations)
    }

    /** Rate rule: base price of the family at this size, plus the shared add-on for the option. */
    fun price(model: CatalogModel, o: Offer): BigDecimal? {
        val vcpu = model.vcpu[o.family to o.size] ?: return null
        val base = model.baseRates[BaseKey(o.family, o.tenancy, o.capacity, o.size)] ?: BigDecimal.ZERO
        if (o.option == PriceList.BASE) return base
        val key = AddOnKey(o.tenancy, o.capacity, o.option)
        val table = model.overrides[o.family to key] ?: model.addOns[key] ?: return null
        val addOn = table[vcpu] ?: return null
        return base.add(addOn).stripTrailingZeros()
    }
}

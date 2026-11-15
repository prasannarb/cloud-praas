package praas

import java.math.BigDecimal

/**
 * Reverse direction: published rows -> catalog model.
 * Filter rules come from what is missing; rate rules from how prices differ.
 */
object Infer {
    fun model(rows: List<PriceRow>): CatalogModel {
        val offers = rows.map { it.offer }
        val dims = PriceList.DIMENSIONS
        val domains = dims.associateWith { d -> offers.map { PriceList.dimension(it, d) }.distinct().sorted() }

        // Filter rules, step 1: value pairs that never appear together are forbidden.
        val forbidden = mutableSetOf<ForbiddenPair>()
        for (i in dims.indices) for (j in i + 1 until dims.size) {
            val seen = offers.map { PriceList.dimension(it, dims[i]) to PriceList.dimension(it, dims[j]) }.toSet()
            for (a in domains.getValue(dims[i])) for (b in domains.getValue(dims[j]))
                if ((a to b) !in seen) forbidden += ForbiddenPair(dims[i], a, dims[j], b)
        }
        // Filter rules, step 2: combinations every pair allows but that are still absent.
        val offered = offers.map { o -> dims.map { PriceList.dimension(o, it) } }.toSet()
        val exclusions = cartesian(dims.map { domains.getValue(it) })
            .filter { combo -> allowedByPairs(dims, combo, forbidden) && combo !in offered }
            .toSet()

        val card = rateCard(rows)
        // Add-ons: price minus the base price of the same family, size, tenancy and capacity.
        val perFamily = mutableMapOf<Pair<String, AddOnKey>, MutableMap<Int, BigDecimal>>()
        for (r in rows) {
            val o = r.offer
            if (o.option == PriceList.BASE) continue
            val base = card.second[BaseKey(o.family, o.tenancy, o.capacity, o.size)] ?: BigDecimal.ZERO
            perFamily.getOrPut(o.family to AddOnKey(o.tenancy, o.capacity, o.option)) { mutableMapOf() }[r.vcpu] =
                r.price.subtract(base).stripTrailingZeros()
        }
        // The first family (sorted) defines the shared add-on; a family that differs on any size gets an override.
        val addOns = mutableMapOf<AddOnKey, MutableMap<Int, BigDecimal>>()
        val overrides = mutableMapOf<Pair<String, AddOnKey>, Map<Int, BigDecimal>>()
        for ((fk, table) in perFamily.entries.sortedBy { it.key.first }) {
            val shared = addOns.getOrPut(fk.second) { table.toMutableMap() }
            val differs = table.any { (v, p) -> shared[v]?.compareTo(p)?.let { it != 0 } ?: false }
            if (differs) overrides[fk] = table
            else table.forEach { (v, p) -> shared.putIfAbsent(v, p) }
        }
        return CatalogModel(
            families = offers.map { it.family }.distinct().sorted(),
            domains = domains,
            forbiddenPairs = forbidden,
            exclusions = exclusions,
            vcpu = card.first,
            baseRates = card.second,
            addOns = addOns,
            overrides = overrides,
        )
    }

    /** The per-family inputs: vCPU per size and the base-option price for each tenancy and capacity status. */
    fun rateCard(rows: List<PriceRow>): Pair<Map<Pair<String, String>, Int>, Map<BaseKey, BigDecimal>> {
        val vcpu = rows.associate { (it.offer.family to it.offer.size) to it.vcpu }
        val base = rows.filter { it.offer.option == PriceList.BASE }
            .associate { BaseKey(it.offer.family, it.offer.tenancy, it.offer.capacity, it.offer.size) to it.price }
        return vcpu to base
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

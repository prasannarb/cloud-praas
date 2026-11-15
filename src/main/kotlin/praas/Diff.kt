package praas

import java.math.BigDecimal

/** Line-by-line comparison of a compiled catalog with the published one (the paper's "review the diff"). */
data class CatalogDiff(
    val exact: Int,
    val wrongPrice: List<Triple<Offer, BigDecimal, BigDecimal?>>,
    /** Published, but the rules did not produce it. */
    val missing: List<Offer>,
    /** Produced by the rules, but not published. */
    val extra: List<Offer>,
) {
    val published get() = exact + wrongPrice.size + missing.size
    val isEmpty get() = wrongPrice.isEmpty() && missing.isEmpty() && extra.isEmpty()
}

object Diff {
    fun run(compiled: Map<Offer, BigDecimal?>, published: Map<Offer, BigDecimal>): CatalogDiff {
        var exact = 0
        val wrong = mutableListOf<Triple<Offer, BigDecimal, BigDecimal?>>()
        val missing = mutableListOf<Offer>()
        for ((offer, price) in published) {
            if (offer !in compiled) { missing += offer; continue }
            val got = compiled[offer]
            if (got != null && got.compareTo(price) == 0) exact++ else wrong += Triple(offer, price, got)
        }
        val extra = compiled.keys.filter { it !in published }
        return CatalogDiff(exact, wrong, missing, extra)
    }
}

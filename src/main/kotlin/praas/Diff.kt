package praas

import java.math.BigDecimal

/** Line-by-line comparison of a compiled catalog with the published one (the paper's "review the diff"). */
data class CatalogDiff(
    val exact: Int,
    val wrongPrice: List<Triple<Key, BigDecimal, BigDecimal?>>,
    /** Published, but the rules did not produce it. */
    val missing: List<Key>,
    /** Produced by the rules, but not published. */
    val extra: List<Key>,
) {
    val published get() = exact + wrongPrice.size + missing.size
    val isEmpty get() = wrongPrice.isEmpty() && missing.isEmpty() && extra.isEmpty()
}

object Diff {
    fun run(compiled: Map<Key, BigDecimal?>, published: Map<Key, BigDecimal>): CatalogDiff {
        var exact = 0
        val wrong = mutableListOf<Triple<Key, BigDecimal, BigDecimal?>>()
        val missing = mutableListOf<Key>()
        for ((key, price) in published) {
            if (key !in compiled) { missing += key; continue }
            val got = compiled[key]
            if (got != null && got.compareTo(price) == 0) exact++ else wrong += Triple(key, price, got)
        }
        val extra = compiled.keys.filter { it !in published }
        return CatalogDiff(exact, wrong, missing, extra)
    }
}

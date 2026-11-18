package praas

import java.math.BigDecimal

/**
 * How a provider's price list is laid out, the only part of the model that differs by provider.
 * A catalog key is a family, a size, and one value for each dimension in [baseDims] and [optionDims].
 */
data class Schema(
    val provider: String,
    /** The rate card is keyed by family, size and these dimensions (for example tenancy). */
    val baseDims: List<String>,
    /** Options are priced relative to the base option (for example operating system). */
    val optionDims: List<String>,
    val baseOption: List<String>,
) {
    val dims get() = listOf("size") + baseDims + optionDims
}

/** One offered combination of dimension values: the catalog key of the paper. */
data class Key(val family: String, val size: String, val base: List<String>, val option: List<String>) {
    /** Values in [Schema.dims] order. */
    val values get() = listOf(size) + base + option
    override fun toString() = "$family.$size|" + (base + option).joinToString("|")
}

/** One published price row. vCPU is not a dimension; it is derived from the size. */
data class Row(val key: Key, val vcpu: Int, val price: BigDecimal, val sku: String, val unit: String)

/** A provider's published list, already mapped onto the common schema. */
data class PublishedList(
    val schema: Schema,
    val source: String,
    val version: String,
    val rows: List<Row>,
    /** What the adapter skipped and why, for the report. */
    val notes: List<String> = emptyList(),
) {
    val prices get() = rows.associate { it.key to it.price }
}

/** A filter rule: value [a] of dimension [dimA] is never offered together with value [b] of [dimB]. */
data class ForbiddenPair(val dimA: String, val a: String, val dimB: String, val b: String) {
    override fun toString() = "$dimA=$a never with $dimB=$b"
}

/** Base price of one family at one size, for one combination of the base dimensions. */
data class BaseKey(val family: String, val size: String, val base: List<String>)

/** Option rules are shared across families: keyed by the base dimensions and the option only. */
data class GroupKey(val base: List<String>, val option: List<String>)

/** A rate rule for one option, relative to the base price. */
sealed interface OptionRule {
    /** Price = base + amount, where the amount depends only on the vCPU count (licences, software). */
    data class AddPerVcpu(val table: Map<Int, BigDecimal>) : OptionRule
    /** Price = base x factor, rounded to [scale] decimals (discounts, premiums). */
    data class Ratio(val factor: BigDecimal, val scale: Int) : OptionRule
}

/**
 * The declarative catalog model of the paper, Section "Catalog model":
 * dimensions with their value domains, filter rules that prune the Cartesian product,
 * and rate rules (a base rate card per family plus option rules shared by all families).
 */
data class CatalogModel(
    val schema: Schema,
    val families: List<String>,
    /** Size domain of each family. Compilation is scoped to a family's own sizes. */
    val sizes: Map<String, List<String>>,
    /** Domains of the other dimensions. */
    val domains: Map<String, List<String>>,
    val forbiddenPairs: Set<ForbiddenPair>,
    /** (family, values) that every pairwise rule allows but that are still not offered. */
    val exclusions: Set<Pair<String, List<String>>>,
    val vcpu: Map<Pair<String, String>, Int>,
    val baseRates: Map<BaseKey, BigDecimal>,
    val rules: Map<GroupKey, OptionRule>,
    /** Family-specific amounts over the base price, by size, where a family does not follow the shared rule. */
    val overrides: Map<Pair<String, GroupKey>, Map<String, BigDecimal>> = emptyMap(),
) {
    /** Replace the families and their rate card, keeping the shared filter and option rules. */
    fun withRateCard(families: List<String>, sizes: Map<String, List<String>>,
                     vcpu: Map<Pair<String, String>, Int>, baseRates: Map<BaseKey, BigDecimal>): CatalogModel {
        // An exclusion carries over to a new family when every source family that has the size excludes it.
        val shared = exclusions.groupBy({ it.second }, { it.first }).filter { (combo, fs) ->
            val withSize = this.sizes.filterValues { combo[0] in it }.keys
            withSize.isNotEmpty() && fs.toSet() == withSize
        }.keys
        val carried = families.flatMap { f -> shared.filter { it[0] in (sizes[f] ?: emptyList()) }.map { f to it } }
        return copy(families = families, sizes = sizes, vcpu = vcpu, baseRates = baseRates, overrides = emptyMap(),
            exclusions = exclusions.filter { it.first in families }.toSet() + carried)
    }
}

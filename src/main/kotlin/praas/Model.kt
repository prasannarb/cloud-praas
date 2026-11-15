package praas

import java.math.BigDecimal

/** A filter rule: value [a] of dimension [dimA] is never offered together with value [b] of [dimB]. */
data class ForbiddenPair(val dimA: String, val a: String, val dimB: String, val b: String) {
    override fun toString() = "$dimA=$a never with $dimB=$b"
}

/** Base price of one family, tenancy and capacity status at one size (the "rate card"). */
data class BaseKey(val family: String, val tenancy: String, val capacity: String, val size: String)

/** Add-on rules are shared across families: keyed by tenancy, capacity status and option only. */
data class AddOnKey(val tenancy: String, val capacity: String, val option: Option)

/**
 * The declarative catalog model of the paper, Section "Catalog model":
 * dimensions with their value domains, filter rules that prune the Cartesian product,
 * and rate rules (a base rate card per family plus add-ons shared by all families).
 */
data class CatalogModel(
    val families: List<String>,
    val domains: Map<String, List<String>>,
    val forbiddenPairs: Set<ForbiddenPair>,
    /** Combinations that every pairwise rule allows but that are still not offered (higher-order rules). */
    val exclusions: Set<List<String>>,
    /** Derived attribute: vCPU count of each (family, size). */
    val vcpu: Map<Pair<String, String>, Int>,
    val baseRates: Map<BaseKey, BigDecimal>,
    /** Add-on over the base option, as a function of vCPU count. */
    val addOns: Map<AddOnKey, Map<Int, BigDecimal>>,
    /** Family-specific add-ons where a family does not follow the shared rule. */
    val overrides: Map<Pair<String, AddOnKey>, Map<Int, BigDecimal>> = emptyMap(),
) {
    /** Replace the families and their rate card, keeping the shared filter and add-on rules. */
    fun withRateCard(families: List<String>, vcpu: Map<Pair<String, String>, Int>, baseRates: Map<BaseKey, BigDecimal>) =
        copy(families = families, vcpu = vcpu, baseRates = baseRates, overrides = emptyMap())
}

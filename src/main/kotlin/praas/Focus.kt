package praas

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/** One usage line, the FOCUS columns the rater needs. */
data class Usage(
    val account: String,
    val resourceId: String,
    val skuPriceId: String,
    val start: Instant,
    val end: Instant,
    val quantity: BigDecimal,
    val unit: String,
    /** ListCost as written in the file, under the price list the file was generated from. */
    val listCost: BigDecimal? = null,
)

/** A price-list version and the moment it takes effect. */
data class Version(val name: String, val effectiveFrom: Instant, val prices: Map<Key, BigDecimal?>)

/**
 * Synthetic usage in the FinOps Open Cost and Usage Specification (FOCUS 1.1) column set,
 * the common billing format AWS, Azure and Google Cloud all export. Usage is generated from the
 * published list's SKUs, so it is an independent record of what is offered; the rater prices it
 * from a compiled catalog.
 */
object Focus {
    val COLUMNS = listOf(
        "BillingAccountId", "SubAccountId", "ProviderName", "PublisherName", "InvoiceIssuerName", "BillingCurrency",
        "BillingPeriodStart", "BillingPeriodEnd", "ChargePeriodStart", "ChargePeriodEnd", "ChargeCategory",
        "ChargeDescription", "PricingCategory", "ServiceCategory", "ServiceName", "RegionId", "ResourceId",
        "SkuId", "SkuPriceId", "ConsumedQuantity", "ConsumedUnit", "PricingQuantity", "PricingUnit",
        "ListUnitPrice", "ListCost", "BilledCost", "EffectiveCost",
    )

    /**
     * Account 000 runs every published SKU for one hour on the first day, so every SKU is billed at least once.
     * Accounts 001..[customers] each run a random handful of SKUs every day of the period.
     */
    fun generate(list: PublishedList, customers: Int, seed: Long, from: Instant, days: Int): List<Usage> {
        val rnd = Random(seed)
        val rows = list.rows.sortedBy { it.sku }
        val out = ArrayList<Usage>()
        val hour = Duration.ofHours(1)
        rows.forEachIndexed { i, r -> out += Usage("acct-000", "res-000-$i", r.sku, from, from + hour, BigDecimal.ONE, r.unit) }
        for (c in 1..customers) {
            val acct = "acct-%03d".format(c)
            val picks = List(rnd.nextInt(3, 21)) { rows[rnd.nextInt(rows.size)] }.distinct()
            for ((j, r) in picks.withIndex()) {
                val perDay = BigDecimal(rnd.nextInt(1, 25))
                for (d in 0 until days) {
                    val s = from + Duration.ofDays(d.toLong())
                    out += Usage(acct, "res-${acct.substring(5)}-$j", r.sku, s, s + Duration.ofDays(1), perDay, r.unit)
                }
            }
        }
        return out
    }

    /** Writes the usage as a FOCUS CSV, costed at [prices] (the published list). */
    fun write(file: File, list: PublishedList, usage: List<Usage>, prices: Map<String, BigDecimal>) {
        val provider = list.schema.provider
        val region = list.source.substringAfterLast(", ")
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { w ->
            w.write(COLUMNS.joinToString(",")); w.newLine()
            for (u in usage) {
                val p = prices.getValue(u.skuPriceId)
                val cost = u.quantity.multiply(p).stripTrailingZeros().toPlainString()
                val month = u.start.toString().substring(0, 7)
                w.write(listOf(
                    u.account, u.account, provider, provider, provider, "USD",
                    "$month-01T00:00:00Z", java.time.YearMonth.parse(month).plusMonths(1).atDay(1).toString() + "T00:00:00Z", u.start.toString(), u.end.toString(), "Usage",
                    "", "Standard", "Compute", "Compute", region, u.resourceId,
                    u.skuPriceId.substringBefore("/"), u.skuPriceId, u.quantity.toPlainString(), u.unit,
                    u.quantity.toPlainString(), u.unit, p.toPlainString(), cost, cost, cost,
                ).joinToString(",") { Csv.quote(it) })
                w.newLine()
            }
        }
    }

    fun read(file: File): List<Usage> = Csv.read(file).map {
        Usage(it.getValue("BillingAccountId"), it.getValue("ResourceId"), it.getValue("SkuPriceId"),
            Instant.parse(it.getValue("ChargePeriodStart")), Instant.parse(it.getValue("ChargePeriodEnd")),
            BigDecimal(it.getValue("PricingQuantity")), it.getValue("PricingUnit"), BigDecimal(it.getValue("ListCost")))
    }
}

/** Result of rating one usage line. */
data class Rated(val usage: Usage, val version: String?, val cost: BigDecimal?)

/**
 * Prices FOCUS usage from compiled catalogs. The SKU registry (SkuPriceId -> catalog key) comes from the
 * published list; the price comes from the version in force at the start of the charge period, so
 * usage that arrives late is still rated at the price that applied when it was used.
 */
class Rater(private val registry: Map<String, Key>, versions: List<Version>,
            /**
             * Pricing unit of each SKU in the published list. Usage in any other unit is not rated, and neither is
             * usage of a SKU with no unit here (fail closed), unless the rater was built with [unchecked].
             */
            private val units: Map<String, String>,
            private val checkUnits: Boolean = true) {
    companion object {
        /** A rater that skips the unit check, for tests about time and version selection only. */
        fun unchecked(registry: Map<String, Key>, versions: List<Version>) = Rater(registry, versions, emptyMap(), false)
    }
    private val versions = versions.sortedBy { it.effectiveFrom }

    fun versionAt(t: Instant): Version? = versions.lastOrNull { !it.effectiveFrom.isAfter(t) }

    fun rate(u: Usage): Rated {
        require(u.end.isAfter(u.start)) { "charge period must end after it starts: ${u.start} to ${u.end}" }
        val v = versionAt(u.start) ?: return Rated(u, null, null)
        val key = registry[u.skuPriceId] ?: return Rated(u, v.name, null)
        // Usage in a unit other than the SKU's pricing unit is rejected, never multiplied as if it matched.
        if (checkUnits && units[u.skuPriceId] != u.unit) return Rated(u, v.name, null)
        // A charge period that crosses one or more effective times is split at each, and the quantity is
        // allocated in proportion to the time spent in each piece (usage is assumed even within the period).
        val cuts = versions.map { it.effectiveFrom }.filter { it.isAfter(u.start) && it.isBefore(u.end) }
        if (cuts.isEmpty()) {
            val p = v.prices[key] ?: return Rated(u, v.name, null)
            return Rated(u, v.name, u.quantity.multiply(p).stripTrailingZeros())
        }
        val bounds = listOf(u.start) + cuts + listOf(u.end)
        fun nanos(a: Instant, b: Instant) = BigDecimal(Duration.between(a, b).toNanos())
        val total = nanos(u.start, u.end)
        var cost = BigDecimal.ZERO
        val names = mutableListOf<String>()
        for (i in 0 until bounds.size - 1) {
            val vi = versionAt(bounds[i]) ?: return Rated(u, null, null)
            val p = vi.prices[key] ?: return Rated(u, vi.name, null)
            val share = nanos(bounds[i], bounds[i + 1])
            cost = cost.add(u.quantity.multiply(share).multiply(p).divide(total, 12, RoundingMode.HALF_EVEN))
            names += vi.name
        }
        return Rated(u, names.joinToString("+"), cost.stripTrailingZeros())
    }
}

/** Candidate changes applied to a model, to show what shadow billing reports before release. */
object Changes {
    /** Raise one family's base rate card by [pct] percent, rounded to 6 decimals. */
    fun raiseFamily(m: CatalogModel, family: String, pct: Int): CatalogModel {
        val f = BigDecimal.ONE.add(BigDecimal(pct).movePointLeft(2))
        return m.copy(baseRates = m.baseRates.mapValues { (k, v) ->
            if (k.family == family) v.multiply(f).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros() else v
        })
    }

    /** A decimal slip: one shared option rule multiplied by ten. */
    fun slipOptionRule(m: CatalogModel, group: GroupKey): CatalogModel {
        val ten = BigDecimal.TEN
        val r = when (val rule = m.rules.getValue(group)) {
            is OptionRule.AddPerVcpu -> OptionRule.AddPerVcpu(rule.table.mapValues { it.value.multiply(ten) })
            is OptionRule.Ratio -> OptionRule.Ratio(rule.factor.multiply(ten), rule.scale)
        }
        return m.copy(rules = m.rules + (group to r))
    }
}

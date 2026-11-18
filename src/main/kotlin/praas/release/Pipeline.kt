package praas.release

import io.temporal.activity.Activity
import io.temporal.activity.ActivityInterface
import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import io.temporal.failure.ActivityFailure
import io.temporal.workflow.Async
import io.temporal.workflow.Functions
import io.temporal.workflow.QueryMethod
import io.temporal.workflow.SignalMethod
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import praas.CatalogModel
import praas.Compile
import praas.Key
import praas.PublishedList
import praas.Rater
import praas.Usage
import praas.Version
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** A fault injected into one release, to see which check stops it. */
/** [factor] and [seed] are used by the mutation study: a price factor or offset, and the seed that picks the row. */
data class Fault(val kind: String, val region: String? = null, val factor: String? = null, val seed: Int = 0)

/**
 * Everything the activities share. The workflow passes only release ids and region names;
 * the activities look up the candidate model here and read and write the regions on disk.
 */
class Lab(
    val store: Store,
    val published: PublishedList,
    val regions: List<String>,
    /** Regional price = primary price x factor, rounded to 6 decimals. */
    val factor: Map<String, BigDecimal>,
    /** Region policies for P1: no increase, or no change at all, for the keys of one family. */
    val noIncrease: Map<String, String>,
    val noChange: Map<String, String>,
    /** P2: contract prices in the primary region. */
    val contract: Map<Key, BigDecimal>,
    val usage: List<Usage>,
    val flipAt: Instant,
) {
    val primary get() = regions.first()
    val skuOf: Map<Key, String> = published.rows.associate { it.key to it.sku }
    val keyOf: Map<String, Key> = published.rows.associate { it.sku to it.key }
    val models = ConcurrentHashMap<String, CatalogModel>()
    val faults = ConcurrentHashMap<String, Fault>()

    /**
     * Regional price, following what the public AWS lists show across regions: the base price is scaled by the
     * region's factor and an option's add-on stays the same in dollars. [base] is the primary price of the key's
     * base option, or null for a key that is itself a base option or has none.
     */
    fun regional(p: BigDecimal, base: BigDecimal?, region: String, release: String): BigDecimal {
        val f = faults[release]
        val k = when {
            f?.kind == "wrong-factor" && f.region == region -> factor.getValue(region).add(BigDecimal("0.09"))
            f?.kind == "factor-off" && f.region == region -> factor.getValue(region).add(BigDecimal(f.factor!!))
            else -> factor.getValue(region)
        }
        return withFactor(p, base, k)
    }

    fun withFactor(p: BigDecimal, base: BigDecimal?, k: BigDecimal): BigDecimal =
        if (base == null) scale(p, k) else scale(base, k).add(p.subtract(base)).stripTrailingZeros()

    fun baseOf(k: Key): Key? = if (k.option == published.schema.baseOption) null else k.copy(option = published.schema.baseOption)

    /** Component-priced lists carry up to nine decimals, so keep at least the primary price's precision. */
    fun scale(p: BigDecimal, k: BigDecimal): BigDecimal =
        if (k.compareTo(BigDecimal.ONE) == 0) p.stripTrailingZeros()
        else p.multiply(k).setScale(maxOf(6, p.stripTrailingZeros().scale()), RoundingMode.HALF_UP).stripTrailingZeros()

    /** Components with no partner in the published list: recorded exceptions for S3, not violations. */
    val knownOrphans: Set<Key> = published.rows.map { it.key }.toSet().let { keys ->
        keys.filter { k -> partner(k)?.let { it !in keys } ?: false }.toSet()
    }

    companion object {
        fun partner(k: Key): Key? = when (k.size) { "vCPU" -> k.copy(size = "Memory"); "Memory" -> k.copy(size = "vCPU"); else -> null }

        @Volatile lateinit var current: Lab
    }
}

@ActivityInterface
interface ReleaseActivities {
    /** Stage 1: compile the candidate for one region and write it as an immutable version. Returns the row count. */
    fun compile(release: String, region: String): Int
    /** Stage 2: structural and policy checks on what was written. Returns violations. */
    fun validate(release: String, region: String, baseline: String?): List<String>
    /** Stage 3: rate FOCUS usage against the live and candidate versions, in every region. */
    fun shadow(release: String, baseline: String?): List<String>
    /** The live release when the run starts: the baseline every check compares against. */
    fun baseline(): String?
    /** Digest of the candidate across regions, shown to the approver and bound to the approval. */
    fun digest(release: String): String
    /** Stage 4: compare-and-swap of the global pointer. */
    fun flip(release: String, baseline: String?, digest: String)
}

class ReleaseActivitiesImpl : ReleaseActivities {
    private val lab get() = Lab.current

    override fun compile(release: String, region: String): Int {
        val model = lab.models.getValue(release)
        val fault = lab.faults[release]
        val compiled = Compile.run(model).prices
        val unpriced = compiled.filterValues { it == null }.keys
        check(unpriced.isEmpty()) { "compile: ${unpriced.size} offered keys have no rate rule, for example ${unpriced.first()}" }
        val rows = compiled.entries.map { (k, p) ->
            Triple(k, lab.skuOf[k] ?: "UNREGISTERED", lab.regional(p!!, lab.baseOf(k)?.let { compiled[it] }, region, release))
        }.toMutableList()
        if (fault?.region == region) when (fault.kind) {
            "decimal-slip" -> {
                // A hand edit: one option add-on typed ten times too large ("0.46 for 0.046").
                val prices = rows.associate { it.first to it.third }
                val i = rows.indexOfFirst { r -> r.first.option != model.schema.baseOption &&
                    prices[r.first.copy(option = model.schema.baseOption)]?.let { r.third > it } == true }
                val k = rows[i].first
                val base = prices.getValue(k.copy(option = model.schema.baseOption))
                rows[i] = Triple(k, rows[i].second, base.add(rows[i].third.subtract(base).multiply(BigDecimal.TEN)).stripTrailingZeros())
            }
            "dropped-row" -> rows.removeAt(rows.size / 2)
            "swapped-sku" -> {
                val i = rows.size / 3; val j = rows.size / 3 + 1
                val a = rows[i]; val b = rows[j]
                rows[i] = Triple(a.first, b.second, a.third); rows[j] = Triple(b.first, a.second, b.third)
            }
            "duplicate-row" -> rows.add(rows[rows.size / 3])
            // Mutation-study operators: the row is drawn from the seed.
            "scale-row" -> { val i = kotlin.random.Random(fault.seed * 31 + 1).nextInt(rows.size)
                rows[i] = Triple(rows[i].first, rows[i].second, rows[i].third.multiply(BigDecimal(fault.factor!!)).setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros()) }
            "drop-row" -> rows.removeAt(kotlin.random.Random(fault.seed * 31 + 2).nextInt(rows.size))
            "dup-row" -> rows.add(rows[kotlin.random.Random(fault.seed * 31 + 3).nextInt(rows.size)])
            "swap-sku-random" -> { val r = kotlin.random.Random(fault.seed * 31 + 4)
                val i = r.nextInt(rows.size); var j = r.nextInt(rows.size); while (j == i) j = r.nextInt(rows.size)
                val a = rows[i]; val b = rows[j]
                rows[i] = Triple(a.first, b.second, a.third); rows[j] = Triple(b.first, a.second, b.third) }
            "orphan-component" -> rows.removeIf { it.first.size == "Memory" && it.first.family == model.families.first() &&
                it.first.option == model.schema.baseOption }
        }
        // The attempt number is read only when a crash is injected, so the activity also runs outside Temporal (Bench.kt).
        val crash = if (fault?.kind == "crash-mid-write" && fault.region == region && Activity.getExecutionContext().info.attempt == 1) rows.size / 2 else null
        lab.store.writeVersion(region, release, rows, crash)
        return rows.size
    }

    override fun validate(release: String, region: String, baseline: String?): List<String> {
        val f = lab.faults[release]
        if (f?.kind == "validator-down" && f.region == region) throw IllegalStateException("validator for $region unreachable")
        val schema = lab.published.schema
        val model = lab.models.getValue(release)
        val rows = lab.store.readVersion(region, release)
        val out = mutableListOf<String>()
        fun v(code: String, msg: String) { out += "$code $region: $msg" }

        // S1 key uniqueness
        rows.groupingBy { it.first }.eachCount().filter { it.value > 1 }.forEach { v("S1", "duplicate key ${it.key}") }
        val cand = rows.associate { it.first to it.third }
        val live = baseline?.let { lab.store.readVersion(region, it).associate { r -> r.first to r.third } } ?: emptyMap()
        // S2 completeness: every key live in this region is still offered, with a price above zero where it had one
        (live.keys - cand.keys).forEach { v("S2", "$it is live but missing from the candidate (no retirement recorded)") }
        cand.filter { (k, p) -> p.signum() < 0 || (p.signum() == 0 && (live[k]?.signum() ?: 0) > 0) }
            .forEach { (k, p) -> v("S2", "$k has price ${p.toPlainString()}") }
        // S3 component completeness (component-priced catalogs); orphans already in the published list are recorded exceptions
        for (k in cand.keys) {
            val other = Lab.partner(k) ?: continue
            if (other !in cand && k !in lab.knownOrphans) v("S3", "$k has no ${other.size} component")
        }
        // S4 rating reachability
        rows.filter { it.second !in lab.keyOf }.forEach { v("S4", "${it.first} has no SKU the rater can resolve") }
        rows.filter { it.second in lab.keyOf && lab.keyOf[it.second] != it.first }
            .forEach { v("S4", "${it.first} carries SKU ${it.second}, which the rater resolves to ${lab.keyOf[it.second]}") }

        val changed = cand.filter { (k, p) -> live[k]?.compareTo(p) != 0 }
        // P1 region policy
        lab.noIncrease[region]?.let { fam ->
            changed.filter { (k, p) -> k.family == fam && live[k] != null && p > live.getValue(k) }
                .forEach { (k, p) -> v("P1", "increase on $k (${live[k]?.toPlainString()} to ${p.toPlainString()}) under no-increase") } }
        lab.noChange[region]?.let { fam ->
            changed.filter { (k, _) -> k.family == fam && k in live }.forEach { (k, _) -> v("P1", "change on $k under no-change") } }
        // P2 contract baseline (primary region)
        if (region == lab.primary) for ((k, p) in lab.contract) {
            val got = cand[k]
            if (got == null || got.compareTo(p) != 0) v("P2", "contract price for $k is ${p.toPlainString()}, candidate ${got?.toPlainString()}")
        }
        // P3 rule conformance for changed keys
        for ((k, p) in changed) {
            val rule = Compile.price(model, k)?.let { lab.regional(it, lab.baseOf(k)?.let { model.baseRates[praas.BaseKey(k.family, k.size, k.base)] }, region, release) }
            if (rule == null || rule.compareTo(p) != 0) v("P3", "$k is ${p.toPlainString()}, rules give ${rule?.toPlainString()}")
        }
        // X1 cross-region: same keys as the primary, base prices times the regional factor, add-ons unchanged
        if (region != lab.primary) {
            val prim = lab.store.readVersion(lab.primary, release).associate { it.first to it.third }
            (prim.keys - cand.keys).forEach { v("X1", "$it offered in ${lab.primary} but missing") }
            (cand.keys - prim.keys).forEach { v("X1", "$it not offered in ${lab.primary}") }
            val k = lab.factor.getValue(region)
            for ((key, p) in cand) {
                val pp = prim[key] ?: continue
                val want = lab.withFactor(pp, lab.baseOf(key)?.let { prim[it] }, k)
                if (want.compareTo(p) != 0) v("X1", "$key is ${p.toPlainString()}, the regional rule (factor ${k.toPlainString()}) gives ${want.toPlainString()}")
            }
        }
        return out
    }

    override fun shadow(release: String, baseline: String?): List<String> {
        val out = mutableListOf<String>()
        val units = lab.published.rows.associate { it.sku to it.unit }
        // The same synthetic usage is rated in every region, against that region's live and candidate copies.
        for (region in lab.regions) {
            // The candidate is rated from the SKUs written in its own file, so a swapped SKU shows up here too.
            val rows = lab.store.readVersion(region, release)
            // Two rows that resolve to one key would collapse into one price below, so they are reported here
            // even when shadow billing runs without Stage 2 in front of it.
            rows.groupingBy { lab.keyOf[it.second] }.eachCount().filter { it.value > 1 && it.key != null }
                .forEach { out += "SB1 $region: ${it.value} rows resolve to ${it.key}" }
            val cand = rows.associate { lab.keyOf[it.second] to it.third as BigDecimal? }.filterKeys { it != null }.mapKeys { it.key!! }
            val unrated = lab.usage.map { it.skuPriceId }.toSet().filter { cand[lab.keyOf[it]] == null }
            unrated.take(5).forEach { out += "SB1 $region: SKU $it in usage cannot be rated by the candidate" }
            if (unrated.size > 5) out += "SB1 $region: ${unrated.size - 5} more SKUs cannot be rated"
            if (baseline == null) continue
            val live = lab.store.readVersion(region, baseline).associate { it.first to it.third as BigDecimal? }
            val v1 = Version(baseline, Instant.EPOCH, live)
            val r = Rater(lab.keyOf, listOf(v1, Version(release, lab.flipAt, cand)), units)
            val old = Rater(lab.keyOf, listOf(v1), units)
            val before = lab.usage.groupBy { it.account }.mapValues { (_, u) -> u.sumOf { old.rate(it).cost ?: BigDecimal.ZERO } }
            val after = lab.usage.groupBy { it.account }.mapValues { (_, u) -> u.sumOf { r.rate(it).cost ?: BigDecimal.ZERO } }
            for ((a, b) in before) {
                if (b.signum() == 0) continue
                val pct = after.getValue(a).subtract(b).toDouble() / b.toDouble() * 100
                if (pct > 10.0) out += "SB2 $region: account $a bill rises ${"%.1f".format(pct)}% (limit 10%)"
            }
        }
        return out
    }

    override fun baseline(): String? = lab.store.current()

    override fun digest(release: String): String = lab.store.releaseDigest(lab.regions, release)

    override fun flip(release: String, baseline: String?, digest: String) {
        try { lab.store.flipIf(baseline, release, lab.regions, digest) }
        catch (e: IllegalStateException) { throw io.temporal.failure.ApplicationFailure.newNonRetryableFailure(e.message, "LaunchRefused") }
    }
}

@WorkflowInterface
interface ReleaseWorkflow {
    @WorkflowMethod
    fun release(release: String, regions: List<String>): List<String>

    /** The approver approves one exact candidate: the digest shown to them must match. */
    @SignalMethod
    fun decide(approve: Boolean, digest: String)

    @QueryMethod
    fun candidateDigest(): String?

    @QueryMethod
    fun status(): String
}

/**
 * The release as a durable workflow: compile every region in parallel, validate every region in parallel,
 * shadow-bill, wait for a person to approve, then flip the pointer. Any violation, any failed region or
 * a rejection ends the run before the flip, so the live release does not change.
 */
class ReleaseWorkflowImpl : ReleaseWorkflow {
    private var state = "STARTED"
    private var decision: Boolean? = null
    private var approvedDigest: String? = null
    private var digest: String? = null
    private val acts = Workflow.newActivityStub(
        ReleaseActivities::class.java,
        ActivityOptions.newBuilder()
            .setStartToCloseTimeout(Duration.ofMinutes(5))
            .setRetryOptions(RetryOptions.newBuilder().setInitialInterval(Duration.ofMillis(200)).setMaximumAttempts(3).build())
            .build(),
    )

    override fun release(release: String, regions: List<String>): List<String> {
        val baseline: String?
        try {
            baseline = acts.baseline()
            state = "COMPILING"
            regions.map { r -> Async.function(Functions.Func { acts.compile(release, r) }) }.forEach { it.get() }
            state = "VALIDATING"
            val violations = regions.map { r -> Async.function(Functions.Func { acts.validate(release, r, baseline) }) }.flatMap { it.get() }
            state = "SHADOW_BILLING"
            val all = violations + acts.shadow(release, baseline)
            if (all.isNotEmpty()) { state = "REJECTED_BY_CHECKS"; return all }
            digest = acts.digest(release)
        } catch (e: ActivityFailure) {
            state = "FAILED"
            return listOf("RUN ${e.cause?.message ?: e.message}")
        }
        state = "AWAITING_APPROVAL"
        Workflow.await(Duration.ofDays(2)) { decision != null }
        if (decision != true) { state = "NOT_APPROVED"; return listOf("APPROVAL not approved") }
        if (approvedDigest != digest) { state = "NOT_APPROVED"; return listOf("APPROVAL was given for different content ($approvedDigest), candidate is $digest") }
        try {
            acts.flip(release, baseline, digest!!)
        } catch (e: ActivityFailure) {
            state = "LAUNCH_REFUSED"
            return listOf("LAUNCH ${e.cause?.message ?: e.message}")
        }
        state = "RELEASED"
        return emptyList()
    }

    override fun decide(approve: Boolean, digest: String) { decision = approve; approvedDigest = digest }
    override fun candidateDigest() = digest
    override fun status() = state
}

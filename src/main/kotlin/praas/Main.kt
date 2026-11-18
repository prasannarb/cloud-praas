package praas

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/**
 * Runs the same pipeline on the public price lists of three providers and writes results/report.md:
 *  A. Round trip: infer a model from the published rows, compile it forward, diff against the published list.
 *  B. Held-out family (AWS): infer rules from m5 only, give the compiler r5's base rate card, predict the rest of r5.
 *  C. Shadow billing: FOCUS usage generated from each published list, rated from the compiled catalog,
 *     then two candidate changes rated the same way, and late-dated usage rated across the flip.
 */
fun main(args: Array<String>) {
    val aws = File(args.getOrElse(0) { "fixtures/aws/us-east-1_m5_r5_20261107.csv" })
    val azure = File(args.getOrElse(1) { "fixtures/azure/eastus_vm_20261115.csv.gz" })
    val gcp = File(args.getOrElse(2) { "fixtures/gcp/us-east1_compute_20261115.csv.gz" })
    val report = Report.build(Aws.load(aws), Azure.load(azure), Gcp.load(gcp), File("results"))
    println(report)
    File("results/report.md").writeText(report)
}

object Report {
    /** Start of the synthetic billing period, and the moment a candidate version takes effect (midnight Pacific). */
    val PERIOD_START: Instant = Instant.parse("2026-11-01T07:00:00Z")
    val FLIP: Instant = Instant.parse("2026-11-16T08:00:00Z")

    fun build(aws: PublishedList, azure: PublishedList, gcp: PublishedList, out: File): String {
        val sb = StringBuilder()
        fun line(s: String = "") = sb.appendLine(s)
        line("# cloud-praas: one catalog model, three public price lists")
        line()
        line("The same inference, compiler, diff and rater run on AWS, Azure and Google Cloud.")
        line("Only the adapters differ: each maps a provider's list onto family, size, base dimensions and option dimensions.")
        line()
        val lists = listOf(aws, azure, gcp)
        val models = lists.associate { it.schema.provider to Infer.model(it) }
        val compiled = lists.associate { it.schema.provider to Compile.run(models.getValue(it.schema.provider)) }

        line("## A. Round trip: published list -> model -> compiled list")
        line()
        line("| | AWS | Azure | Google Cloud |")
        line("|---|---|---|---|")
        fun rowOf(label: String, f: (PublishedList, CatalogModel, Compiled, CatalogDiff) -> Any) {
            line("| $label | " + lists.joinToString(" | ") { l ->
                val p = l.schema.provider
                f(l, models.getValue(p), compiled.getValue(p), Diff.run(compiled.getValue(p).prices, l.prices)).toString()
            } + " |")
        }
        rowOf("Source") { l, _, _, _ -> l.source }
        rowOf("Version") { l, _, _, _ -> l.version }
        rowOf("Family / size") { l, _, _, _ -> when (l.schema.provider) { "Google Cloud" -> "machine series / component"; else -> "instance family / size" } }
        rowOf("Base dimensions") { l, _, _, _ -> l.schema.baseDims.joinToString().ifEmpty { "none" } }
        rowOf("Option dimensions") { l, _, _, _ -> l.schema.optionDims.joinToString() }
        rowOf("Published rows in scope") { l, _, _, _ -> l.rows.size }
        rowOf("Families") { _, m, _, _ -> m.families.size }
        rowOf("Cartesian product, scoped to each family's sizes") { _, _, c, _ -> c.combinations }
        rowOf("Filter rules: forbidden value pairs") { _, m, _, _ -> m.forbiddenPairs.size }
        rowOf("Filter rules: higher-order exclusions (distinct value combinations)") { _, m, _, _ -> m.exclusions.map { it.second }.distinct().size }
        rowOf("Rate card entries (base option)") { _, m, _, _ -> m.baseRates.size }
        rowOf("Option rules: add per vCPU / factor on base") { _, m, _, _ ->
            "${m.rules.values.count { it is OptionRule.AddPerVcpu }} / ${m.rules.values.count { it is OptionRule.Ratio }}" }
        rowOf("Family-specific overrides (of family × option pairs)") { l, m, _, _ ->
            "${m.overrides.size} of ${l.rows.filter { it.key.option != l.schema.baseOption }.map { it.key.family to GroupKey(it.key.base, it.key.option) }.distinct().size}" }
        rowOf("Option rows priced by a shared rule (no override)") { l, m, _, _ ->
            val opt = l.rows.filter { it.key.option != l.schema.baseOption }
            val shared = opt.count { (it.key.family to GroupKey(it.key.base, it.key.option)) !in m.overrides }
            "$shared of ${opt.size} (${pct(shared, opt.size)})" }
        rowOf("Numbers stored by the model: base prices + rule entries + override entries") { _, m, _, _ ->
            val rule = m.rules.values.sumOf { when (it) { is OptionRule.AddPerVcpu -> it.table.size; is OptionRule.Ratio -> 2 } }
            val over = m.overrides.values.sumOf { it.size }
            "${m.baseRates.size + rule + over} (${m.baseRates.size} + $rule + $over)" }
        rowOf("Filter entries stored by the model: forbidden pairs + per-family exclusions") { _, m, _, _ ->
            "${m.forbiddenPairs.size + m.exclusions.size} (${m.forbiddenPairs.size} + ${m.exclusions.size})" }
        rowOf("Flat list for comparison: published prices / offered keys") { l, _, _, _ -> "${l.rows.size} / ${l.rows.size}" }
        rowOf("Compiled rows identical to published") { _, _, _, d -> "${d.exact} of ${d.published}" }
        rowOf("Wrong price / missing / extra") { _, _, _, d -> "${d.wrongPrice.size} / ${d.missing.size} / ${d.extra.size}" }
        line()
        for (l in lists) {
            line("${l.schema.provider} adapter notes:")
            line()
            l.notes.forEach { line("- $it") }
            line()
        }
        line("Largest shared option rules, by rows they price:")
        line()
        for (l in lists) {
            val m = models.getValue(l.schema.provider)
            val use = l.rows.filter { it.key.option != l.schema.baseOption }
                .groupingBy { GroupKey(it.key.base, it.key.option) }.eachCount()
            line("${l.schema.provider}:")
            line()
            use.entries.sortedByDescending { it.value }.take(5).forEach { (g, n) ->
                val ov = m.overrides.keys.count { it.second == g }
                line("- ${(g.base + g.option).joinToString(", ")}: ${Rules.describe(m.rules.getValue(g))} " +
                    "($n rows, ${ov} famil${if (ov == 1) "y" else "ies"} overridden)")
            }
            line()
        }

        heldOut(aws, ::line)
        gcpMachines(gcp, compiled.getValue("Google Cloud"), ::line)

        line("## C. Shadow billing in FOCUS format")
        line()
        line("For each provider: 100 synthetic accounts plus one account that runs every published SKU once,")
        line("daily usage for November 2026 (Pacific), written as a FOCUS 1.1 CSV costed at the published price,")
        line("then read back and rated from the compiled catalog. The SKU registry (SkuPriceId to catalog key) comes")
        line("from the published list and the price from the compiled one, so a SKU the compiler drops or misprices shows up as a billing difference.")
        line()
        line("| | AWS | Azure | Google Cloud |")
        line("|---|---|---|---|")
        val results = lists.map { shadow(it, models.getValue(it.schema.provider), compiled.getValue(it.schema.provider), out) }
        fun srow(label: String, f: (Shadow) -> Any) = line("| $label | " + results.joinToString(" | ") { f(it).toString() } + " |")
        srow("FOCUS usage lines") { it.lines }
        srow("SKUs billed, of SKUs published") { "${it.skusPriced} of ${it.skusPublished}" }
        srow("Lines where the compiled price gives the published cost") { "${it.exactLines} of ${it.lines}" }
        srow("Candidate 1") { it.c1.name }
        srow("Accounts affected, largest increase, policy (no account over 10%)") { it.c1.summary }
        srow("Candidate 2") { it.c2.name }
        srow("Accounts affected, largest increase, policy (no account over 10%)") { it.c2.summary }
        srow("Late-dated lines (charged before the flip, rated after it)") { it.lateLines }
        srow("Rated at the version in force on the charge date") { "${it.lateCorrect} of ${it.lateLines}" }
        srow("Cost difference if rated at the newest version instead") { "\$" + it.lateNaiveDelta.toPlainString() }
        line()
        line("Candidate 2 is a decimal slip: the shared option rule that prices the most usage, multiplied by ten. The rule is shared, so one edit")
        line("moves every family that uses it, and the per-account check catches it before release.")
        line()
        line("FOCUS files: ${lists.joinToString { "results/focus/" + slug(it.schema.provider) + ".csv" }} (not committed; rerun to regenerate).")
        return sb.toString()
    }

    private fun heldOut(aws: PublishedList, line: (String) -> Unit) {
        val train = aws.rows.filter { it.key.family == "m5" }
        val test = aws.rows.filter { it.key.family == "r5" }
        if (train.isEmpty() || test.isEmpty()) return
        val (vcpu, base) = Infer.rateCard(aws.schema, test)
        val model = Infer.model(aws.schema, train)
            .withRateCard(listOf("r5"), mapOf("r5" to test.map { it.key.size }.distinct().sorted()), vcpu, base)
        val predicted = Compile.run(model).prices
        val published = test.associate { it.key to it.price }
        val inputs = test.filter { it.key.option == aws.schema.baseOption }.map { it.key }.toSet()
        val d = Diff.run(predicted.filterKeys { it !in inputs }, published.filterKeys { it !in inputs })
        line("## B. Held-out family (AWS): rules learned on m5, r5 predicted")
        line("")
        line("Inputs for r5: its base rate card only (${inputs.size} Linux rows). Everything else is predicted.")
        line("")
        line("| | |")
        line("|---|---|")
        line("| r5 rows to predict | ${d.published} |")
        line("| Predicted exactly (offered and price) | ${d.exact} (${pct(d.exact, d.published)}) |")
        line("| Offered but predicted absent / predicted but not offered | ${d.missing.size} / ${d.extra.size} |")
        line("| Wrong price | ${d.wrongPrice.size} |")
        line("")
        line("| Tenancy | r5 rows predicted | Exact |")
        line("|---|---|---|")
        val pub = published.filterKeys { it !in inputs }
        for ((t, ks) in pub.keys.groupBy { it.base[0] }.toSortedMap()) {
            val ex = ks.count { k -> predicted[k]?.compareTo(pub.getValue(k)) == 0 }
            line("| $t | ${ks.size} | $ex (${pct(ex, ks.size)}) |")
        }
        line("")
    }

    private fun gcpMachines(gcp: PublishedList, c: Compiled, line: (String) -> Unit) {
        line("## Google Cloud machine prices compiled from component rules")
        line("")
        line("Machine price = vCPU × vCPU rate + GiB × memory rate, location Americas.")
        line("")
        line("| Machine | On demand | Spot | 1-year commitment | 3-year commitment |")
        line("|---|---|---|---|---|")
        val opts = listOf(
            listOf("Standard", "Predefined", "Shared", "None"), listOf("Spot Preemptible", "Predefined", "Shared", "None"),
            listOf("Commitment v1", "Predefined", "Shared", "1 Year"), listOf("Commitment v1", "Predefined", "Shared", "3 Year"),
        )
        for ((name, s) in Gcp.SHAPES) {
            val cells = opts.map { o -> Gcp.machinePrice(c.prices, s.first, s.second, s.third, "Americas", o)?.let { "\$" + it.setScale(6, RoundingMode.HALF_UP).toPlainString() } ?: "n/a" }
            line("| $name | ${cells.joinToString(" | ")} |")
        }
        line("")
    }

    data class Candidate(val name: String, val summary: String)
    data class Shadow(val lines: Int, val skusPublished: Int, val skusPriced: Int, val exactLines: Int,
                      val c1: Candidate, val c2: Candidate, val lateLines: Int, val lateCorrect: Int, val lateNaiveDelta: BigDecimal)

    private fun slug(p: String) = p.lowercase().replace(" ", "_")

    fun shadow(list: PublishedList, model: CatalogModel, compiled: Compiled, out: File): Shadow {
        val file = File(out, "focus/${slug(list.schema.provider)}.csv")
        val usage = Focus.generate(list, 100, 20261115, PERIOD_START, 30)
        Focus.write(file, list, usage, list.rows.associate { it.sku to it.price })
        val lines = Focus.read(file)
        val registry = list.rows.associate { it.sku to it.key }
        val units = list.rows.associate { it.sku to it.unit }
        val v1 = Version("compiled", Instant.EPOCH, compiled.prices)
        val base = Rater(registry, listOf(v1), units)
        val rated = lines.map { base.rate(it) }
        val priced = rated.filter { it.cost != null }.map { it.usage.skuPriceId }.toSet()
        val exact = rated.count { it.cost != null && it.cost.compareTo(it.usage.listCost) == 0 }

        fun candidate(name: String, m: CatalogModel): Candidate {
            val v2 = Version("candidate", FLIP, Compile.run(m).prices)
            val r = Rater(registry, listOf(v1, v2), units)
            val old = rated.groupBy { it.usage.account }.mapValues { (_, xs) -> xs.sumOf { it.cost ?: BigDecimal.ZERO } }
            val new = lines.map { r.rate(it) }.groupBy { it.usage.account }.mapValues { (_, xs) -> xs.sumOf { it.cost ?: BigDecimal.ZERO } }
            val change = old.keys.associateWith { a ->
                val o = old.getValue(a); val n = new.getValue(a)
                if (o.signum() == 0) 0.0 else n.subtract(o).toDouble() / o.toDouble() * 100
            }
            val affected = change.count { it.value != 0.0 }
            val max = change.values.maxOrNull() ?: 0.0
            return Candidate(name, "$affected, ${"%.1f".format(max)}%, ${if (max <= 10.0) "pass" else "fail"}")
        }
        val famUse = rated.groupBy { registry[it.usage.skuPriceId]?.family }.mapValues { it.value.size }
        val topFamily = famUse.filterKeys { it != null }.maxBy { it.value }.key!!
        // The shared option rule that prices the most usage lines and is not zero.
        val topGroup = rated.mapNotNull { registry[it.usage.skuPriceId] }
            .filter { k -> k.option != list.schema.baseOption && (k.family to GroupKey(k.base, k.option)) !in model.overrides }
            .map { GroupKey(it.base, it.option) }
            .filter { g -> when (val r = model.rules.getValue(g)) {
                is OptionRule.AddPerVcpu -> r.table.values.any { it.signum() != 0 }
                is OptionRule.Ratio -> r.factor.compareTo(BigDecimal.ONE) != 0 } }
            .groupingBy { it }.eachCount().maxBy { it.value }.key
        val c1 = candidate("$topFamily base rate +5% from 16 Nov", Changes.raiseFamily(model, topFamily, 5))
        val c2 = candidate("${(topGroup.base + topGroup.option).joinToString(" ")} rule ×10 from 16 Nov",
            Changes.slipOptionRule(model, topGroup))

        // Late-dated usage: lines charged before the flip that reach the rater after it.
        val v2 = Version("candidate", FLIP, Compile.run(Changes.raiseFamily(model, topFamily, 5)).prices)
        val r = Rater(registry, listOf(v1, v2), units)
        // Lines whose whole charge period ends by the flip. Lines that cross it are split by time (see Rater).
        val late = lines.filter { !it.end.isAfter(FLIP) && registry[it.skuPriceId]?.family == topFamily }
        val correct = late.count { r.rate(it).version == "compiled" }
        val naive = Rater(registry, listOf(v2.copy(effectiveFrom = Instant.EPOCH)), units)
        val delta = late.sumOf { (naive.rate(it).cost ?: BigDecimal.ZERO).subtract(r.rate(it).cost ?: BigDecimal.ZERO) }
        return Shadow(lines.size, list.rows.size, priced.size, exact, c1, c2, late.size, correct,
            delta.setScale(2, RoundingMode.HALF_UP))
    }

    private fun pct(a: Int, b: Int) = if (b == 0) "n/a" else "%.1f%%".format(100.0 * a / b)
}

package praas

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Leave one family out. For each family F: learn the option rules from every other family, give the compiler
 * F's base rate card only, and predict every other published price of F. Three baselines get the same inputs:
 *  - ratio scaling: option price = F's base price x the median option/base ratio of the other families;
 *  - nearest family: option price = F's base price + the add-on, at the same vCPU count, of the family closest to F
 *    in base price per vCPU among the families that sell that option at that vCPU count;
 *  - modal add-on: option price = F's base price + the add-on most of those families charge.
 * Results are given for all rows and without Spot, low-priority and preemptible rows.
 * Writes results/lofo.md, and the wall-clock time of each list's run to results/lofo_time.md.
 */
fun main(args: Array<String>) {
    val sb = StringBuilder("# Leave one family out\n\n")
    val time = StringBuilder("# Leave one family out, run time\n\nMachine: ${Machine.describe()}.\n\n" +
        "Wall-clock seconds for one run over each list, after loading it. Loading is not included.\n\n" +
        "| List | Rows | Seconds |\n|---|---|---|\n")
    val awsFile = File(args.getOrElse(0) { "fixtures/aws/us-east-1_m5_r5_20261107.csv" })
    val lists = listOf(awsFile.name to { Aws.load(awsFile) },
        "eastus_vm_20261115.csv.gz" to { Azure.load(File("fixtures/azure/eastus_vm_20261115.csv.gz")) },
        "us-east1_compute_20261115.csv.gz" to { Gcp.load(File("fixtures/gcp/us-east1_compute_20261115.csv.gz")) })
    for ((name, load) in lists) {
        val list = load()
        val t0 = System.nanoTime()
        sb.append(Lofo.run(list))
        val secs = (System.nanoTime() - t0) / 1e9
        time.appendLine("| $name | ${"%,d".format(list.rows.size)} | ${"%.1f".format(secs)} |")
    }
    File("results").mkdirs()
    File("results/lofo.md").writeText(sb.toString())
    File("results/lofo_time.md").writeText(time.toString())
    println(sb)
}

object Lofo {
    /** One method's predictions. A row with no prediction counts as wrong in every accuracy column. */
    class Tally {
        var n = 0; var exact = 0; var within1 = 0; var none = 0
        val errs = ArrayList<BigDecimal>()
        val famN = HashMap<String, Int>(); val famExact = HashMap<String, Int>()
        fun add(pred: BigDecimal?, pub: BigDecimal, fam: String = "") {
            n++; famN.merge(fam, 1, Int::plus)
            if (pred == null) { none++; return }
            val d = pred.subtract(pub).abs()
            errs += d
            if (pred.compareTo(pub) == 0) { exact++; famExact.merge(fam, 1, Int::plus) }
            if (pub.signum() == 0) { if (d.signum() == 0) within1++ } else if (d.divide(pub, 6, RoundingMode.HALF_UP) <= BigDecimal("0.01")) within1++
        }
        fun cell(x: Int) = if (n == 0) "n/a" else "%.1f%%".format(100.0 * x / n)
        fun coverage() = cell(n - none)
        /** Mean over families of each family's exact share, so large families do not dominate. */
        fun macro() = if (famN.isEmpty()) "n/a" else "%.1f%%".format(100.0 * famN.entries.sumOf { (f, k) -> (famExact[f] ?: 0).toDouble() / k } / famN.size)
        fun medianErr() = if (errs.isEmpty()) "n/a" else "%.4f".format(errs.sorted()[errs.size / 2].toDouble())
        fun meanErr() = if (errs.isEmpty()) "n/a" else "%.4f".format(errs.sumOf { it.toDouble() } / errs.size)
    }

    /** Spot, low-priority and preemptible prices are out of scope: they move with demand and no rate rule sets them. */
    fun isSpot(option: List<String>) = option.any { o -> listOf("Spot", "Low Priority", "Preemptible").any { o.contains(it, ignoreCase = true) } }

    private class Methods { val model = Tally(); val ratio = Tally(); val nearest = Tally(); val modal = Tally() }

    fun run(list: PublishedList): String {
        val s = list.schema
        val byFamily = list.rows.groupBy { it.key.family }
        val families = byFamily.keys.sorted()
        val (_, allBase) = Infer.rateCard(s, list.rows)
        val all = Methods(); val inScope = Methods()
        val byOption = HashMap<String, Tally>()
        val perFamily = mutableListOf<Triple<String, Int, Int>>()
        val byGroup = list.rows.filter { it.key.option != s.baseOption }.groupBy { GroupKey(it.key.base, it.key.option) }
        var skipped = 0
        // Per-family base price per vCPU (median over its base rows), used to rank donor families.
        val perVcpu = byFamily.mapValues { (_, rows) ->
            rows.filter { it.key.option == s.baseOption && it.vcpu > 0 }
                .map { it.price.divide(BigDecimal(it.vcpu), 8, RoundingMode.HALF_UP) }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        }
        // Every family's add-on in dollars for each (vCPU count, base, option): option price minus its base price.
        val baseAt = HashMap<Triple<String, Int, List<String>>, BigDecimal>()
        list.rows.filter { it.key.option == s.baseOption }.forEach { baseAt[Triple(it.key.family, it.vcpu, it.key.base)] = it.price }
        val addOns = HashMap<Triple<Int, List<String>, List<String>>, HashMap<String, BigDecimal>>()
        list.rows.filter { it.key.option != s.baseOption }.forEach { r ->
            val b = baseAt[Triple(r.key.family, r.vcpu, r.key.base)] ?: return@forEach
            addOns.getOrPut(Triple(r.vcpu, r.key.base, r.key.option)) { HashMap() }.putIfAbsent(r.key.family, r.price.subtract(b))
        }
        for (f in families) {
            val test = byFamily.getValue(f)
            val inputs = test.filter { it.key.option == s.baseOption }
            val targets = test.filter { it.key.option != s.baseOption }
            if (inputs.isEmpty() || targets.isEmpty()) { skipped++; continue }
            val train = list.rows.filter { it.key.family != f }
            val trainBase = allBase.filterKeys { it.family != f }
            val (rules, _) = Infer.optionRules(s, train, trainBase)
            val base = inputs.associate { BaseKey(f, it.key.size, it.key.base) to it.price }
            val ratios = HashMap<GroupKey, Pair<BigDecimal, Int>>()
            val mine = perVcpu[f]
            var famExact = 0
            for (r in targets) {
                val k = r.key
                val b = base[BaseKey(f, k.size, k.base)]
                val g = GroupKey(k.base, k.option)
                val pm = if (b == null) null else rules[g]?.let { Infer.apply(it, b, r.vcpu) }
                if (pm != null && pm.compareTo(r.price) == 0) famExact++
                byOption.getOrPut((k.base + k.option).joinToString(", ")) { Tally() }.add(pm, r.price, f)
                // Ratio scaling: median option/base ratio of the other families, rounded to the group's published precision.
                val (rf, sc) = ratios.getOrPut(g) {
                    val grp = byGroup[g].orEmpty().filter { it.key.family != f }
                    val pts = grp
                        .mapNotNull { t -> allBase[BaseKey(t.key.family, t.key.size, t.key.base)]?.takeIf { it.signum() > 0 }?.let { t.price.divide(it, 8, RoundingMode.HALF_UP) } }
                        .sorted()
                    val scale = grp.maxOfOrNull { it.price.scale().coerceAtLeast(0) } ?: 4
                    (if (pts.isEmpty()) BigDecimal(-1) else pts[pts.size / 2]) to scale
                }
                val pr = if (b == null || rf.signum() < 0) null else b.multiply(rf).setScale(sc, RoundingMode.HALF_UP)
                // Donors: the other families that sell this option at this vCPU count, with a base price there.
                val donors = addOns[Triple(r.vcpu, k.base, k.option)]?.filterKeys { it != f }.orEmpty()
                // Nearest family: the donor whose base price per vCPU is closest to F's, ties by name.
                val near = if (mine == null) null else donors.keys.filter { perVcpu[it] != null }
                    .minWithOrNull(compareBy<String>({ perVcpu[it]!!.subtract(mine).abs() }, { it }))
                val pn = if (b == null || near == null) null else b.add(donors.getValue(near)).stripTrailingZeros()
                // Modal add-on: the add-on most donors charge, ties to the smaller amount.
                val mode = donors.values.groupingBy { it.stripTrailingZeros() }.eachCount().entries
                    .sortedWith(compareBy<Map.Entry<BigDecimal, Int>>({ -it.value }, { it.key })).firstOrNull()?.key
                val pmo = if (b == null || mode == null) null else b.add(mode).stripTrailingZeros()
                for (m in if (isSpot(k.option)) listOf(all) else listOf(all, inScope)) {
                    m.model.add(pm, r.price, f); m.ratio.add(pr, r.price, f); m.nearest.add(pn, r.price, f); m.modal.add(pmo, r.price, f)
                }
            }
            perFamily += Triple(f, famExact, targets.size)
        }
        val sb = StringBuilder()
        sb.appendLine("## ${s.provider}: ${list.source}, ${families.size - skipped} families held out one at a time")
        sb.appendLine()
        sb.appendLine("Rows predicted: ${all.model.n}, of which ${inScope.model.n} are not Spot, low-priority or preemptible. " +
            "Families skipped (no base rows or no option rows): $skipped.")
        sb.appendLine()
        sb.appendLine("Accuracy columns count a row with no prediction as wrong. Macro exact is the mean of the families' exact shares. " +
            "Dollar errors are absolute, per hour, over the rows a method predicts.")
        sb.appendLine()
        for ((title, m) in listOf("All rows" to all, "Without Spot, low-priority and preemptible rows" to inScope)) {
            if (title != "All rows" && m.model.n == all.model.n) continue
            sb.appendLine("$title:")
            sb.appendLine()
            sb.appendLine("| Method | Coverage | Exact | Within 1% | Macro exact | Median error (\$/h) | Mean error (\$/h) |")
            sb.appendLine("|---|---|---|---|---|---|---|")
            for ((name, t) in listOf("Catalog model (shared rules)" to m.model, "Ratio scaling" to m.ratio,
                    "Nearest family (per option and size)" to m.nearest, "Modal add-on" to m.modal))
                sb.appendLine("| $name | ${t.coverage()} | ${t.cell(t.exact)} | ${t.cell(t.within1)} | ${t.macro()} | ${t.medianErr()} | ${t.meanErr()} |")
            sb.appendLine()
        }
        sb.appendLine("Catalog model by option, largest ten:")
        sb.appendLine()
        sb.appendLine("| Option | Rows | Exact | Within 1% |")
        sb.appendLine("|---|---|---|---|")
        byOption.entries.sortedByDescending { it.value.n }.take(10).forEach { (o, t) -> sb.appendLine("| $o | ${t.n} | ${t.cell(t.exact)} | ${t.cell(t.within1)} |") }
        sb.appendLine()
        val shares = perFamily.map { it.second.toDouble() / it.third }.sorted()
        if (shares.isNotEmpty()) {
            fun q(p: Double) = "%.0f%%".format(100 * shares[((shares.size - 1) * p).toInt()])
            sb.appendLine("Per family, share of rows the model predicts exactly: median ${q(0.5)}, quartiles ${q(0.25)} and ${q(0.75)}, " +
                "${shares.count { it == 1.0 }} of ${shares.size} families fully exact.")
            sb.appendLine()
        }
        return sb.toString()
    }
}

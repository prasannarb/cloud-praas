package praas

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Leave one family out. For each family F: learn the option rules from every other family, give the compiler
 * F's base rate card only, and predict every other published price of F. Two baselines get the same inputs:
 *  - ratio scaling: option price = F's base price x the median option/base ratio of the other families;
 *  - nearest family: option price = F's base price + the add-on of the other family whose base price per vCPU
 *    is closest to F's, at the same vCPU count.
 * Writes results/lofo.md.
 */
fun main(args: Array<String>) {
    val sb = StringBuilder("# Leave one family out\n\n")
    val awsFile = File(args.getOrElse(0) { "fixtures/aws/us-east-1_m5_r5_20261107.csv" })
    sb.append(Lofo.run(Aws.load(awsFile)))
    sb.append(Lofo.run(Azure.load(File("fixtures/azure/eastus_vm_20261115.csv.gz"))))
    sb.append(Lofo.run(Gcp.load(File("fixtures/gcp/us-east1_compute_20261115.csv.gz"))))
    File("results").mkdirs()
    File("results/lofo.md").writeText(sb.toString())
    println(sb)
}

object Lofo {
    class Tally { var n = 0; var exact = 0; var within1 = 0; var none = 0
        fun add(pred: BigDecimal?, pub: BigDecimal) {
            n++
            if (pred == null) { none++; return }
            if (pred.compareTo(pub) == 0) exact++
            val d = pred.subtract(pub).abs()
            if (pub.signum() == 0) { if (d.signum() == 0) within1++ } else if (d.divide(pub, 6, RoundingMode.HALF_UP) <= BigDecimal("0.01")) within1++
        }
        fun cell(x: Int) = if (n == 0) "n/a" else "%.1f%%".format(100.0 * x / n)
    }

    fun run(list: PublishedList): String {
        val s = list.schema
        val byFamily = list.rows.groupBy { it.key.family }
        val families = byFamily.keys.sorted()
        val (_, allBase) = Infer.rateCard(s, list.rows)
        val model = Tally(); val ratio = Tally(); val nearest = Tally()
        val byOption = HashMap<String, Tally>()
        val perFamily = mutableListOf<Triple<String, Int, Int>>()
        val byGroup = list.rows.filter { it.key.option != s.baseOption }.groupBy { GroupKey(it.key.base, it.key.option) }
        var skipped = 0
        // Per-family base price per vCPU (median over its base rows), for the nearest-family baseline.
        val perVcpu = byFamily.mapValues { (_, rows) ->
            rows.filter { it.key.option == s.baseOption && it.vcpu > 0 }
                .map { it.price.divide(BigDecimal(it.vcpu), 8, RoundingMode.HALF_UP) }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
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
            // Ratio baseline: median option/base ratio of the other families, rounded to the group's published precision.
            val ratios = HashMap<GroupKey, Pair<BigDecimal, Int>>()
            val nearestFam = perVcpu[f]?.let { mine -> perVcpu.filterKeys { it != f }.filterValues { it != null }
                .minByOrNull { (_, v) -> v!!.subtract(mine).abs() }?.key }
            val nearRows = nearestFam?.let { nf -> byFamily.getValue(nf).associateBy { Triple(it.vcpu, it.key.base, it.key.option) } } ?: emptyMap()
            val nearBase = nearestFam?.let { nf -> byFamily.getValue(nf).filter { it.key.option == s.baseOption }
                .associate { (it.vcpu to it.key.base) to it.price } } ?: emptyMap()
            var famExact = 0
            for (r in targets) {
                val k = r.key
                val b = base[BaseKey(f, k.size, k.base)]
                val g = GroupKey(k.base, k.option)
                val pm = if (b == null) null else rules[g]?.let { Infer.apply(it, b, r.vcpu) }
                model.add(pm, r.price); byOption.getOrPut((k.base + k.option).joinToString(", ")) { Tally() }.add(pm, r.price); if (pm != null && pm.compareTo(r.price) == 0) famExact++
                val (rf, sc) = ratios.getOrPut(g) {
                    val grp = byGroup[g].orEmpty().filter { it.key.family != f }
                    val pts = grp
                        .mapNotNull { t -> allBase[BaseKey(t.key.family, t.key.size, t.key.base)]?.takeIf { it.signum() > 0 }?.let { t.price.divide(it, 8, RoundingMode.HALF_UP) } }
                        .sorted()
                    val scale = grp.maxOfOrNull { it.price.scale().coerceAtLeast(0) } ?: 4
                    (if (pts.isEmpty()) BigDecimal(-1) else pts[pts.size / 2]) to scale
                }
                ratio.add(if (b == null || rf.signum() < 0) null else b.multiply(rf).setScale(rf.let { sc }, RoundingMode.HALF_UP), r.price)
                val nr = nearRows[Triple(r.vcpu, k.base, k.option)]
                val nb = nearBase[r.vcpu to k.base]
                nearest.add(if (b == null || nr == null || nb == null) null else b.add(nr.price.subtract(nb)).stripTrailingZeros(), r.price)
            }
            perFamily += Triple(f, famExact, targets.size)
        }
        val sb = StringBuilder()
        sb.appendLine("## ${s.provider}: ${list.source}, ${families.size - skipped} families held out one at a time")
        sb.appendLine()
        sb.appendLine("Rows predicted: ${model.n}. Families skipped (no base rows or no option rows): $skipped.")
        sb.appendLine()
        sb.appendLine("| Method | Exact | Within 1% | No prediction |")
        sb.appendLine("|---|---|---|---|")
        for ((name, t) in listOf("Catalog model (shared rules)" to model, "Ratio scaling" to ratio, "Nearest family" to nearest))
            sb.appendLine("| $name | ${t.cell(t.exact)} | ${t.cell(t.within1)} | ${t.cell(t.none)} |")
        sb.appendLine()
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

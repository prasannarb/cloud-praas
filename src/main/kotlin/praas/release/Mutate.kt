package praas.release

import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.testing.TestWorkflowEnvironment
import praas.Aws
import praas.BaseKey
import praas.CatalogModel
import praas.Changes
import praas.Focus
import praas.Infer
import praas.OptionRule
import praas.PublishedList
import praas.Report
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.random.Random

/**
 * A bounded randomized mutation study of the release checks, on the AWS m5 and r5 catalog.
 *
 * The operators, their parameters and the seeds are fixed below and reported with the results. Each mutation is
 * one candidate release built from the live release v0. Harmful mutations are errors a person or a tool could make
 * (a wrong price in one row, a lost or doubled row, a swapped SKU, a wrong regional factor, a mistyped entry in a
 * reviewed rule). Harmless mutations are a rerelease with no change and an allowed price change. Every candidate
 * goes through the same workflow as the release experiment. A candidate that a check stops never reaches
 * approval, and one that passes every check is declined by the approver, so the live release never moves. A
 * harmful mutation that reaches approval has escaped every check. A harmless one stopped by a check is a false
 * positive. Writes results/mutations.md.
 */
fun main(args: Array<String>) {
    val seeds = (1..(args.getOrNull(0)?.toInt() ?: 20)).toList()
    val out = File("results/mutations-regions").also { it.deleteRecursively() }
    try {
        val aws = Aws.load(File("fixtures/aws/us-east-1_m5_r5_20261107.csv"))
        val md = MutationStudy(aws, out).run(seeds)
        File("results/mutations.md").writeText(md)
        println(md)
    } catch (e: Throwable) { e.printStackTrace(); System.exit(1) }
    System.exit(0)
}

class MutationStudy(private val list: PublishedList, private val root: File) {
    private val regions = (1..10).map { "r%02d".format(it) }
    private val factors = listOf("1", "1.02", "1.04", "1.05", "1.08", "1.1", "1.12", "1.15", "1.2", "1.25").map(::BigDecimal)
    private val v0 = Infer.model(list)
    private val frozen = v0.families.first()
    private val other = v0.families.last()

    data class Mutation(val op: String, val harmful: Boolean, val detail: String, val model: CatalogModel, val fault: Fault?)
    /** [equivalent]: every region's written catalog is identical to v0, so the mutation changed nothing (for example a $0 row scaled). */
    data class Result(val m: Mutation, val seed: Int, val passed: Boolean, val checks: Set<String>, val equivalent: Boolean)

    /** The fixed operators. Each seed draws its own row, region, rule entry and factor. */
    private fun mutations(seed: Int): List<Mutation> {
        val rnd = Random(seed)
        fun region() = regions[rnd.nextInt(regions.size)]
        fun factor() = listOf("0.5", "0.9", "0.99", "1.01", "1.1", "2", "10")[rnd.nextInt(7)]
        val out = mutableListOf<Mutation>()
        // Row-level errors in one region's written catalog.
        run { val r = region(); val f = factor(); out += Mutation("row price × factor", true, "$r ×$f", v0, Fault("scale-row", r, f, seed)) }
        run { val r = region(); out += Mutation("row dropped", true, r, v0, Fault("drop-row", r, null, seed)) }
        run { val r = region(); out += Mutation("row doubled", true, r, v0, Fault("dup-row", r, null, seed)) }
        run { val r = region(); out += Mutation("two SKUs swapped", true, r, v0, Fault("swap-sku-random", r, null, seed)) }
        run { val r = regions.drop(1)[rnd.nextInt(9)]; val d = listOf("0.01", "0.03", "0.09")[rnd.nextInt(3)]
              out += Mutation("regional factor off", true, "$r +$d", v0, Fault("factor-off", r, d, seed)) }
        // Errors in the reviewed model, which every region then compiles consistently.
        run {
            val adds = v0.rules.filterValues { it is OptionRule.AddPerVcpu && it.table.values.any { v -> v.signum() > 0 } }.keys.sortedBy { it.toString() }
            val g = adds[rnd.nextInt(adds.size)]
            val t = (v0.rules.getValue(g) as OptionRule.AddPerVcpu).table
            val vc = t.keys.sorted()[rnd.nextInt(t.size)]
            val f = factor()
            val m = v0.copy(rules = v0.rules + (g to OptionRule.AddPerVcpu(t + (vc to t.getValue(vc).multiply(BigDecimal(f)).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()))))
            out += Mutation("shared rule entry × factor", true, "${(g.base + g.option).joinToString(" ")} at $vc vCPU ×$f", m, null)
        }
        run {
            val keys = v0.baseRates.keys.sortedBy { it.toString() }
            val k: BaseKey = keys[rnd.nextInt(keys.size)]
            val f = factor()
            val m = v0.copy(baseRates = v0.baseRates + (k to v0.baseRates.getValue(k).multiply(BigDecimal(f)).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()))
            out += Mutation("base rate × factor", true, "${k.family}.${k.size} ${k.base.joinToString(" ")} ×$f", m, null)
        }
        // Harmless candidates.
        out += Mutation("no change (rerelease)", false, "", v0, null)
        run { val p = 1 + rnd.nextInt(5); out += Mutation("allowed change", false, "$other base +$p%", Changes.raiseFamily(v0, other, p), null) }
        return out
    }

    fun run(seeds: List<Int>): String {
        root.mkdirs()
        val lab = Lab(
            store = Store(root, list.schema), published = list, regions = regions,
            factor = regions.zip(factors).toMap(),
            noIncrease = mapOf("r09" to frozen), noChange = mapOf("r10" to frozen),
            contract = list.rows.filter { it.key.family == frozen }.sortedBy { it.key.toString() }.take(25).associate { it.key to it.price },
            usage = Focus.generate(list, 100, 20261115, Report.PERIOD_START, 30),
            flipAt = Report.FLIP,
        )
        Lab.current = lab
        val env = TestWorkflowEnvironment.newInstance(TestEnvironmentOptions.newBuilder().setUseTimeskipping(false).build())
        env.newWorker("mut").apply {
            registerWorkflowImplementationTypes(ReleaseWorkflowImpl::class.java)
            registerActivitiesImplementations(ReleaseActivitiesImpl())
        }
        env.start()
        fun go(id: String, model: CatalogModel, fault: Fault?, approve: Boolean): Pair<String, List<String>> {
            lab.models[id] = model
            fault?.let { lab.faults[id] = it }
            val wf = env.workflowClient.newWorkflowStub(ReleaseWorkflow::class.java,
                WorkflowOptions.newBuilder().setTaskQueue("mut").setWorkflowId("mut-$id").build())
            WorkflowClient.start(wf::release, id, regions)
            while (true) {
                val s = wf.status()
                if (s == "AWAITING_APPROVAL") { wf.decide(approve, wf.candidateDigest()!!); break }
                if (s in setOf("REJECTED_BY_CHECKS", "FAILED", "RELEASED", "NOT_APPROVED", "LAUNCH_REFUSED")) break
                Thread.sleep(10)
            }
            @Suppress("UNCHECKED_CAST")
            val v = WorkflowStub.fromTyped(wf).getResult(List::class.java) as List<String>
            return wf.status() to v
        }
        check(go("v0", v0, null, true).first == "RELEASED")
        val results = mutableListOf<Result>()
        for (seed in seeds) for ((i, m) in mutations(seed).withIndex()) {
            val (state, v) = go("s$seed-m$i", m.model, m.fault, approve = false)
            val passed = state == "NOT_APPROVED"
            val same = regions.all { r -> runCatching { lab.store.readVersion(r, "s$seed-m$i") == lab.store.readVersion(r, "v0") }.getOrDefault(false) }
            results += Result(m, seed, passed, v.filter { !it.startsWith("APPROVAL") }.map { it.substringBefore(" ") }.toSet(), same)
        }
        env.close()

        val sb = StringBuilder()
        sb.appendLine("# Randomized mutation study (AWS m5 and r5, ten regions)")
        sb.appendLine()
        sb.appendLine("Seeds: ${seeds.joinToString()}. Every candidate starts from the live release v0. A candidate that a check stops never reaches approval, and one that passes every check is declined by the approver, so the live release never moves.")
        sb.appendLine("Factors are drawn from {0.5, 0.9, 0.99, 1.01, 1.1, 2, 10}; regional factor errors from {+0.01, +0.03, +0.09}.")
        sb.appendLine()
        sb.appendLine("A harmful mutation is equivalent when every region's written catalog is identical to v0 (it scaled a \$0 price, for example). Equivalent mutations change nothing, so they are counted apart and not as escapes.")
        sb.appendLine()
        sb.appendLine("| Operator | Harmful | Candidates | Equivalent | Stopped by a check | Reached approval | Checks that fired |")
        sb.appendLine("|---|---|---|---|---|---|---|")
        for ((op, all) in results.groupBy { it.m.op }) {
            val harmfulOp = all.first().m.harmful
            val rs = if (harmfulOp) all.filter { !it.equivalent } else all
            val stopped = rs.count { !it.passed }
            sb.appendLine("| $op | ${if (harmfulOp) "yes" else "no"} | ${all.size} | ${if (harmfulOp) all.size - rs.size else 0} | $stopped | ${rs.size - stopped} | " +
                rs.flatMap { it.checks }.groupingBy { it }.eachCount().toSortedMap().entries.joinToString(", ") { "${it.key} (${it.value})" }.ifEmpty { "none" } + " |")
        }
        val eq = results.filter { it.m.harmful && it.equivalent }
        val harm = results.filter { it.m.harmful && !it.equivalent }; val ok = results.filter { !it.m.harmful }
        sb.appendLine()
        sb.appendLine("Harmful: ${harm.size + eq.size} candidates, ${eq.size} equivalent, ${harm.size} effective, ${harm.count { !it.passed }} stopped, ${harm.count { it.passed }} escaped. " +
            "Harmless: ${ok.size} candidates, ${ok.count { !it.passed }} stopped (false positives).")
        sb.appendLine()
        sb.appendLine("Escaped mutations:")
        sb.appendLine()
        harm.filter { it.passed }.forEach { sb.appendLine("- seed ${it.seed}: ${it.m.op}, ${it.m.detail}") }
        if (harm.none { it.passed }) sb.appendLine("- none")
        sb.appendLine()
        sb.appendLine("False positives:")
        sb.appendLine()
        ok.filter { !it.passed }.forEach { sb.appendLine("- seed ${it.seed}: ${it.m.op}, ${it.m.detail}: ${it.checks.joinToString()}") }
        if (ok.all { it.passed }) sb.appendLine("- none")
        return sb.toString()
    }
}

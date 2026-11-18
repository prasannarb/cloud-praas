package praas.release

import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowStub
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.testing.TestWorkflowEnvironment
import praas.Aws
import praas.Azure
import praas.CatalogModel
import praas.Changes
import praas.Compile
import praas.Key
import praas.Focus
import praas.Gcp
import praas.GroupKey
import praas.Infer
import praas.OptionRule
import praas.PublishedList
import praas.Report
import java.io.File
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stage 2 to 4 on one machine: a Temporal workflow (in-process test server, no Temporal install needed)
 * publishes each candidate to ten region folders, validates every region, shadow-bills, waits for an
 * approval signal and flips one pointer. A reader polls the regions the whole time.
 * Writes results/release.md.
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "results/regions" })
    out.deleteRecursively()
    val sb = StringBuilder()
    sb.appendLine("# Local release pipeline: ten regions, one pointer")
    sb.appendLine()
    sb.appendLine("Each region is a folder on this machine. Region r01 is the primary. Regions r02 to r10 scale each base price by a")
    sb.appendLine("regional factor and keep each option's add-on in dollars, which is how the public AWS lists for us-east-1, us-west-2")
    sb.appendLine("and eu-west-1 behave. r09 forbids increases on one family, r10 forbids any change to it, and")
    sb.appendLine("25 keys of that family in r01 are under a contract price. The workflow runs on Temporal's in-process test server.")
    sb.appendLine("A reader thread follows the pointer and reads all ten regions in a loop for the whole run.")
    sb.appendLine()
    try {
    val aws = Aws.load(File("fixtures/aws/us-east-1_m5_r5_20261107.csv"))
    sb.append(Simulation(aws, File(out, "aws")).run(full = true))
    sb.append(Simulation(Azure.load(File("fixtures/azure/eastus_vm_20261115.csv.gz")), File(out, "azure")).run(full = false))
    sb.append(Simulation(Gcp.load(File("fixtures/gcp/us-east1_compute_20261115.csv.gz")), File(out, "gcp")).run(full = false))
    sb.append(InPlace.demo(aws, File(out, "inplace")))
    File("results").mkdirs()
    File("results/release.md").writeText(sb.toString())
    println(sb)
    } catch (e: Throwable) { e.printStackTrace(); System.exit(1) }
    System.exit(0)
}

class Simulation(private val list: PublishedList, private val root: File) {
    private val regions = (1..10).map { "r%02d".format(it) }
    private val factors = listOf("1", "1.02", "1.04", "1.05", "1.08", "1.1", "1.12", "1.15", "1.2", "1.25").map(::BigDecimal)
    private val v0 = Infer.model(list)
    private val frozen = v0.families.first()
    private val raised = v0.families.last()

    data class Outcome(val release: String, val scenario: String, val state: String, val checks: Map<String, Int>,
                       val before: String?, val after: String?, val example: String?)

    fun run(full: Boolean): String {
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
        val queue = "release"
        env.newWorker(queue).apply {
            registerWorkflowImplementationTypes(ReleaseWorkflowImpl::class.java)
            registerActivitiesImplementations(ReleaseActivitiesImpl())
        }
        env.start()
        val reader = Reader(lab.store, regions).also { it.start() }
        val outcomes = mutableListOf<Outcome>()
        var live: CatalogModel = v0

        val done = setOf("REJECTED_BY_CHECKS", "FAILED", "RELEASED", "NOT_APPROVED", "LAUNCH_REFUSED")
        fun start(id: String, model: CatalogModel, fault: Fault? = null): ReleaseWorkflow {
            lab.models[id] = model
            fault?.let { lab.faults[id] = it }
            val wf = env.workflowClient.newWorkflowStub(ReleaseWorkflow::class.java,
                WorkflowOptions.newBuilder().setTaskQueue(queue).setWorkflowId("release-${root.name}-$id").build())
            WorkflowClient.start(wf::release, id, regions)
            return wf
        }
        fun awaitApproval(wf: ReleaseWorkflow): Boolean {
            while (true) {
                val s = wf.status()
                if (s == "AWAITING_APPROVAL") return true
                if (s in done) return false
                Thread.sleep(20)
            }
        }
        fun finish(id: String, scenario: String, wf: ReleaseWorkflow, before: String?, model: CatalogModel): Outcome {
            @Suppress("UNCHECKED_CAST")
            val v = WorkflowStub.fromTyped(wf).getResult(List::class.java) as List<String>
            val o = Outcome(id, scenario, wf.status(), v.groupingBy { it.substringBefore(" ") }.eachCount().toSortedMap(),
                before, lab.store.current(), v.firstOrNull())
            outcomes += o
            if (o.state == "RELEASED") live = model
            return o
        }

        fun release(id: String, scenario: String, model: CatalogModel, fault: Fault? = null, approve: Boolean = true,
                    signWrong: Boolean = false): Outcome {
            val before = lab.store.current()
            val wf = start(id, model, fault)
            if (awaitApproval(wf)) wf.decide(approve, if (signWrong) "0".repeat(64) else wf.candidateDigest()!!)
            return finish(id, scenario, wf, before, model)
        }

        /** Two candidates validated against the same live release, both approved: only the first may launch. */
        fun race(a: String, b: String, scenario: String, ma: CatalogModel, mb: CatalogModel) {
            val before = lab.store.current()
            val wa = start(a, ma); val wb = start(b, mb)
            check(awaitApproval(wa) && awaitApproval(wb)) { "race candidates did not both pass the checks" }
            wa.decide(true, wa.candidateDigest()!!)
            finish(a, "$scenario, approved first", wa, before, ma)
            wb.decide(true, wb.candidateDigest()!!)
            finish(b, "$scenario, approved second (stale baseline)", wb, before, mb)
        }


        release("v0", "Bootstrap: the published list, compiled", v0)
        release("v1", "$raised base rate +5% (a normal change)", Changes.raiseFamily(v0, raised, 5))
        if (full) {
            release("v2-rejected", "Same kind of change, approver says no", Changes.raiseFamily(live, raised, 2), approve = false)
            release("v2", "$raised base rate +2%, worker crashes half-way through writing r04", Changes.raiseFamily(live, raised, 2),
                Fault("crash-mid-write", "r04"))
            release("v3-a", "Validator for r08 unreachable", Changes.raiseFamily(live, raised, 1), Fault("validator-down", "r08"))
            release("v3-b", "Hand edit in r06: one add-on typed ten times too large", live, Fault("decimal-slip", "r06"))
            release("v3-c", "One row dropped from r03", live, Fault("dropped-row", "r03"))
            release("v3-d", "One row written twice in r02", live, Fault("duplicate-row", "r02"))
            release("v3-e", "Wrong regional factor in r07", live, Fault("wrong-factor", "r07"))
            release("v3-f", "Most used shared add-on rule ×10 in the model", slip(live))
            release("v3-g", "$frozen base rate +1% (breaks contract and region policy)", Changes.raiseFamily(live, frozen, 1))
            release("v3-h", "New m5 size launched without registering its SKUs", newKey(live))
            release("v3-i", "Two known SKUs swapped between keys in r05", live, Fault("swapped-sku", "r05"))
            release("v3-j", "Approval signed for different content", Changes.raiseFamily(live, raised, 1), signWrong = true)
            race("v4-a", "v4-b", "Two candidates from the same live release", Changes.raiseFamily(live, raised, 1),
                Changes.raiseFamily(live, raised, 3))
        } else if (list.schema.provider == "Google Cloud") {
            release("v2-a", "Memory component dropped for one series in r05", live, Fault("orphan-component", "r05"))
            release("v2-b", "Most used shared rule ×10 in the model", slip(live))
        } else {
            release("v2-a", "Hand edit in r06: one add-on typed ten times too large", live, Fault("decimal-slip", "r06"))
            release("v2-b", "Most used shared rule ×10 in the model", slip(live))
        }
        reader.stop()
        env.close()

        val sb = StringBuilder()
        sb.appendLine("## ${list.schema.provider} (${list.rows.size} keys per region)")
        sb.appendLine()
        sb.appendLine("| Release | Scenario | Outcome | Checks that fired | Live before → after |")
        sb.appendLine("|---|---|---|---|---|")
        for (o in outcomes) sb.appendLine("| ${o.release} | ${o.scenario} | ${o.state.lowercase().replace('_', ' ')} | " +
            (o.checks.entries.joinToString(", ") { "${it.key} ×${it.value}" }.ifEmpty { "none" }) + " | ${o.before ?: "none"} → ${o.after} |")
        sb.appendLine()
        sb.appendLine("First violation of each stopped release:")
        sb.appendLine()
        outcomes.filter { it.example != null }.forEach { sb.appendLine("- ${it.release}: ${it.example}") }
        sb.appendLine()
        sb.appendLine("Reader: ${reader.reads.get()} reads of all ten regions, each reading every row of every region's catalog and checking " +
            "its row count and SHA-256 against the version's manifest. ${reader.failed.get()} failed that check, " +
            "${reader.mixed.get()} saw more than one release, " +
            "releases seen: ${reader.seen.sorted().joinToString()}.")
        sb.appendLine("Temporary folders left by crashed writes: ${lab.store.leftovers(regions)} (no pointer leads to them).")
        sb.appendLine()
        return sb.toString()
    }

    /** The shared option rule (positive add-on or a factor other than 0 and 1) that prices the most keys, multiplied by ten. */
    private fun slip(m: CatalogModel): CatalogModel {
        val g = list.rows.filter { it.key.option != list.schema.baseOption }
            .filter { (it.key.family to GroupKey(it.key.base, it.key.option)) !in m.overrides }
            .map { GroupKey(it.key.base, it.key.option) }
            .filter { g -> when (val r = m.rules.getValue(g)) {
                is OptionRule.AddPerVcpu -> r.table.values.any { it.signum() > 0 }
                is OptionRule.Ratio -> r.factor.signum() > 0 && r.factor.compareTo(BigDecimal.ONE) != 0 } }
            .groupingBy { it }.eachCount().maxBy { it.value }.key
        return Changes.slipOptionRule(m, g)
    }

    /**
     * A new size launched in one family without registering its SKUs: a copy of the family's smallest size,
     * with the same vCPU count, rate card and exclusions, so every new key is priced by the rules but the
     * billing system has never seen it.
     */
    private fun newKey(m: CatalogModel): CatalogModel {
        val f = m.families.sorted().first()
        val s = m.sizes.getValue(f).first()
        val n = "$s-new"
        return m.copy(
            sizes = m.sizes + (f to (m.sizes.getValue(f) + n)),
            vcpu = m.vcpu + ((f to n) to m.vcpu.getValue(f to s)),
            baseRates = m.baseRates + m.baseRates.filterKeys { it.family == f && it.size == s }.mapKeys { it.key.copy(size = n) },
            exclusions = m.exclusions + m.exclusions.filter { it.first == f && it.second[0] == s }.map { f to (listOf(n) + it.second.drop(1)) },
            overrides = m.overrides + m.overrides.filterKeys { it.first == f }.mapValues { (_, o) -> o[s]?.let { o + (n to it) } ?: o })
    }
}

/** Polls the live release in every region: follow the pointer, then read each region's header. */
class Reader(private val store: Store, private val regions: List<String>) {
    val reads = AtomicInteger()
    val mixed = AtomicInteger()
    /** Reads where some region's copy failed the manifest check (incomplete or corrupt). */
    val failed = AtomicInteger()
    val seen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val running = AtomicBoolean(true)
    private val thread = Thread {
        while (running.get()) {
            val id = store.current() ?: continue
            // Pin one release id, then read every region's whole catalog and check it against its manifest.
            val got = regions.map { store.verifiedRead(it, id) }
            reads.incrementAndGet()
            if (null in got) { failed.incrementAndGet(); continue }
            val ids = got.filterNotNull().toSet()
            seen += ids
            if (ids.size > 1 || ids.single() != id) mixed.incrementAndGet()
        }
    }

    fun start() = thread.start()
    fun stop() { running.set(false); thread.join() }
}

/**
 * The comparison: the same rollout done by overwriting each region's live file in turn,
 * with no versions and no pointer. A reader polling the ten live files sees a mix during the rollout.
 */
object InPlace {
    fun demo(list: PublishedList, root: File): String {
        val regions = (1..10).map { "r%02d".format(it) }
        val store = Store(root, list.schema)
        val v0 = Infer.model(list)
        val models = listOf("v0" to v0, "v1" to Changes.raiseFamily(v0, v0.families.last(), 5))
        for ((id, m) in models) for (r in regions) {
            val rows = Compile.run(m).prices.filterValues { it != null }.map { (k, p) -> Triple(k, "sku", p!!) }
            store.writeVersion(r, id, rows)
        }
        fun live(r: String) = File(store.regionDir(r), "live.csv")
        for (r in regions) Files.copy(store.catalogFile(r, "v0").toPath(), live(r).toPath(), StandardCopyOption.REPLACE_EXISTING)
        val reads = AtomicInteger(); val mixed = AtomicInteger(); val running = AtomicBoolean(true)
        val t = Thread {
            while (running.get()) {
                val got = regions.map { r -> runCatching { live(r).bufferedReader().use { it.readLine() } }.getOrNull()
                    ?.substringAfter("release=")?.substringBefore(" ") ?: "partial" }.toSet()
                reads.incrementAndGet()
                if (got.size > 1) mixed.incrementAndGet()
            }
        }
        t.start()
        Thread.sleep(50)
        for (r in regions) {
            Files.copy(store.catalogFile(r, "v1").toPath(), live(r).toPath(), StandardCopyOption.REPLACE_EXISTING)
            Thread.sleep(20)
        }
        Thread.sleep(50)
        running.set(false); t.join()
        return "## Comparison: overwrite each region in turn (AWS, no versions, no pointer)\n\n" +
            "The same v0 to v1 change, copied over each region's live file one region at a time, 20 ms apart.\n" +
            "Reader: ${reads.get()} reads of the first line of all ten regions (one schedule, 20 ms apart), ${mixed.get()} (${"%.1f".format(100.0 * mixed.get() / reads.get())}%) saw more than one release " +
            "or a file part-way through being written.\n"
    }
}

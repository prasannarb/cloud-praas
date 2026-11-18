package praas.release

import praas.Aws
import praas.Azure
import praas.Changes
import praas.Compile
import praas.Diff
import praas.Focus
import praas.Gcp
import praas.Infer
import praas.PublishedList
import praas.Report
import java.io.File
import java.lang.management.ManagementFactory
import java.math.BigDecimal

/**
 * Prototype cost. For each list it times Stage 1 (infer, compile, diff against the published list) and one
 * release of a 5 percent base-rate change through Stages 2 to 4 on ten regions: compile every region, validate
 * every region, shadow-bill, and launch. The release steps call the activity methods directly, without Temporal
 * orchestration or time waiting for approval, so their sum adds the stage medians, and no end-to-end
 * duration was measured. Each step runs once to warm up and then five times, and the median is reported. The heap column adds
 * the heap pools' individual peaks, a conservative bound on heap use. Writes results/bench.md.
 */
fun main() {
    val lists = listOf(
        "AWS m5 and r5, us-east-1" to { Aws.load(File("fixtures/aws/us-east-1_m5_r5_20261107.csv")) },
        "Azure VMs, East US" to { Azure.load(File("fixtures/azure/eastus_vm_20261115.csv.gz")) },
        "Google Compute Engine, us-east1" to { Gcp.load(File("fixtures/gcp/us-east1_compute_20261115.csv.gz")) })
    val rt = Runtime.getRuntime()
    val sb = StringBuilder("# Prototype cost\n\n")
    sb.appendLine("Machine: ${praas.Machine.describe()}.")
    sb.appendLine()
    sb.appendLine("JVM ${System.getProperty("java.version")}, ${rt.availableProcessors()} cores, max heap ${rt.maxMemory() / (1 shl 20)} MB. " +
        "Each step ran once to warm up and then five times. Times are medians in milliseconds. The release steps call the activity " +
        "methods directly, without Temporal orchestration or approval. The heap column adds the heap pools' individual peaks.")
    sb.appendLine()
    sb.appendLine("| List | Prices | Load | Infer | Compile | Diff | Compile 10 regions | Validate 10 regions | Shadow bill | Launch | Heap pool peaks, summed (MB) |")
    sb.appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
    val tmp = kotlin.io.path.createTempDirectory("bench").toFile()
    for ((name, load) in lists) {
        System.gc()
        ManagementFactory.getMemoryPoolMXBeans().forEach { it.resetPeakUsage() }
        fun <T> time(f: () -> T): Pair<Long, T> { f(); val ts = (1..5).map { val t0 = System.nanoTime(); f(); System.nanoTime() - t0 }.sorted(); return ts[2] / 1_000_000 to f() }
        val (tLoad, list) = time(load)
        val (tInfer, model) = time { Infer.model(list) }
        val (tCompile, compiled) = time { Compile.run(model) }
        val (tDiff, _) = time { Diff.run(compiled.prices, list.prices) }
        val stage = release(list, File(tmp, name.take(5)))
        val peak = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.HEAP }.sumOf { it.peakUsage.used } / (1 shl 20)
        sb.appendLine("| $name | ${"%,d".format(list.prices.size)} | $tLoad | $tInfer | $tCompile | $tDiff | ${stage[0]} | ${stage[1]} | ${stage[2]} | ${stage[3]} | $peak |")
    }
    tmp.deleteRecursively()
    sb.appendLine()
    File("results").mkdirs()
    File("results/bench.md").writeText(sb.toString())
    println(sb)
}

/** Medians, in ms, of compile, validate, shadow and launch for one release of a 5 percent change on ten regions. */
private fun release(list: PublishedList, root: File): List<Long> {
    val regions = (1..10).map { "r%02d".format(it) }
    val factors = listOf("1", "1.02", "1.04", "1.05", "1.08", "1.1", "1.12", "1.15", "1.2", "1.25").map(::BigDecimal)
    val v0 = Infer.model(list)
    val samples = List(4) { mutableListOf<Long>() }
    for (rep in 0..5) {
        val dir = File(root, "rep$rep").also { it.mkdirs() }
        val lab = Lab(store = Store(dir, list.schema), published = list, regions = regions, factor = regions.zip(factors).toMap(),
            noIncrease = emptyMap(), noChange = emptyMap(), contract = emptyMap(),
            usage = Focus.generate(list, 100, 20261115, Report.PERIOD_START, 30), flipAt = Report.FLIP)
        Lab.current = lab
        val act = ReleaseActivitiesImpl()
        lab.models["v0"] = v0
        regions.forEach { act.compile("v0", it) }
        act.flip("v0", null, act.digest("v0"))
        lab.models["v1"] = Changes.raiseFamily(v0, v0.families.last(), 5)
        val t = LongArray(4)
        var t0 = System.nanoTime(); regions.parallelStream().forEach { act.compile("v1", it) }; t[0] = System.nanoTime() - t0
        t0 = System.nanoTime(); val v = regions.parallelStream().map { act.validate("v1", it, "v0") }.toList().flatten(); t[1] = System.nanoTime() - t0
        t0 = System.nanoTime(); val s = act.shadow("v1", "v0"); t[2] = System.nanoTime() - t0
        t0 = System.nanoTime(); act.flip("v1", "v0", act.digest("v1")); t[3] = System.nanoTime() - t0
        check(lab.store.current() == "v1") { "bench release did not launch: ${v.take(3)} ${s.take(3)}" }
        if (rep > 0) t.forEachIndexed { i, x -> samples[i] += x / 1_000_000 }
        dir.deleteRecursively()
    }
    return samples.map { it.sorted()[2] }
}

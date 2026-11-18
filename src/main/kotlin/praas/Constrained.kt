package praas

import java.io.File

/**
 * Azure constrained-vCPU sizes (for example E8-4as_v5): compare the model and the held-out experiment with the
 * nominal vCPU count against the active count. Writes results/constrained.md.
 */
fun main() {
    val f = File("fixtures/azure/eastus_vm_20261115.csv.gz")
    val sb = StringBuilder("# Azure constrained vCPU sizes: nominal against active vCPU count\n\n")
    for ((label, active) in listOf("nominal" to false, "active" to true)) {
        val l = Azure.load(f, active)
        val m = Infer.model(l)
        val cons = l.rows.filter { it.key.size.contains("-") }
        val opt = l.rows.filter { it.key.option != l.schema.baseOption }
        val shared = opt.count { (it.key.family to GroupKey(it.key.base, it.key.option)) !in m.overrides }
        val consOpt = cons.filter { it.key.option != l.schema.baseOption }
        val consShared = consOpt.count { (it.key.family to GroupKey(it.key.base, it.key.option)) !in m.overrides }
        val exact = Compile.run(m).prices.let { p -> l.rows.count { p[it.key]?.compareTo(it.price) == 0 } }
        // Windows rows of constrained sizes priced exactly by the shared Windows rule.
        val win = consOpt.filter { it.key.option[1] == "Windows" }
        val winRule = win.count { r ->
            val base = m.baseRates[BaseKey(r.key.family, r.key.size, r.key.base)]
            val rule = m.rules[GroupKey(r.key.base, r.key.option)]
            base != null && rule != null && Infer.apply(rule, base, r.vcpu)?.compareTo(r.price) == 0 }
        sb.appendLine("## vCPU count: $label\n")
        sb.appendLine("- Rows: ${l.rows.size}, of which constrained sizes: ${cons.size}")
        sb.appendLine("- Round trip exact: $exact of ${l.rows.size}")
        sb.appendLine("- Option rows priced by a shared rule: $shared of ${opt.size} (${"%.1f".format(100.0 * shared / opt.size)}%)")
        sb.appendLine("- Constrained option rows priced by a shared rule: $consShared of ${consOpt.size}")
        sb.appendLine("- Constrained Windows rows the shared Windows rule prices exactly: $winRule of ${win.size}\n")
        sb.append(Lofo.run(l))
        sb.appendLine()
    }
    File("results/constrained.md").writeText(sb.toString())
    println(sb)
}

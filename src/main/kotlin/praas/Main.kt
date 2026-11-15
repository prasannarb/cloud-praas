package praas

import java.io.File

/**
 * Runs the two experiments on the public AWS fixture and prints a report:
 *  A. Round trip: infer a model from all rows, compile it forward, diff against the published list.
 *  B. Held-out: infer rules from m5 only, give the compiler r5's base rate card, predict every other r5 row.
 */
fun main(args: Array<String>) {
    val fixture = File(args.getOrElse(0) { "fixtures/aws/us-east-1_m5_r5_20261107.csv" })
    val report = Report.build(fixture)
    println(report)
    File("results").mkdirs()
    File("results/report.md").writeText(report)
}

object Report {
    fun build(fixture: File): String {
        val (version, rows) = PriceList.load(fixture)
        val published = rows.associate { it.offer to it.price }
        val sb = StringBuilder()
        fun line(s: String = "") = sb.appendLine(s)

        line("# cloud-praas: round trip on the public AWS price list")
        line()
        line("Source: AWS Price List API, AmazonEC2, us-east-1, version ${version.version} (published ${pacific(version.publicationDate)}).")
        line("Scope: On-Demand hourly rows of the m5 and r5 families, all sizes (${rows.size} rows).")
        line()

        // A. Round trip
        val model = Infer.model(rows)
        val compiled = Compile.run(model)
        val diff = Diff.run(compiled.prices, published)
        line("## A. Round trip: published list -> model -> compiled list")
        line()
        line("| | |")
        line("|---|---|")
        line("| Cartesian product of dimension values | ${compiled.combinations} |")
        line("| Offered (published rows) | ${published.size} |")
        line("| Filter rules: forbidden value pairs | ${model.forbiddenPairs.size} |")
        line("| Filter rules: higher-order exclusions | ${model.exclusions.size} |")
        line("| Rate card entries (base option per family, tenancy, capacity, size) | ${model.baseRates.size} |")
        line("| Shared add-on rules (tenancy, capacity, option) | ${model.addOns.size} |")
        line("| Family-specific add-on overrides | ${model.overrides.size} |")
        line("| Compiled rows identical to published | ${diff.exact} of ${diff.published} |")
        line("| Wrong price / missing / extra | ${diff.wrongPrice.size} / ${diff.missing.size} / ${diff.extra.size} |")
        line()
        line("Base rate cards (Linux, Used):")
        line()
        for (fam in model.families) for (ten in listOf("Shared", "Dedicated")) {
            val pts = model.baseRates.filterKeys { it.family == fam && it.tenancy == ten && it.capacity == "Used" }
                .mapKeys { model.vcpu.getValue(fam to it.key.size) }
            line("- $fam, $ten: ${Rules.describeBase(pts)}")
        }
        line()
        line("Shared add-on rules (Shared tenancy, Used), over Linux:")
        line()
        model.addOns.filterKeys { it.tenancy == "Shared" && it.capacity == "Used" }
            .entries.sortedBy { it.key.option.toString() }
            .forEach { (k, t) ->
                val o = model.overrides.keys.filter { it.second == k }.map { it.first }
                line("- ${k.option}: ${Rules.describeAddOn(t)}" + if (o.isNotEmpty()) "  (override for ${o.joinToString()})" else "")
            }
        line()

        // B. Held-out family
        val train = rows.filter { it.offer.family == "m5" }
        val test = rows.filter { it.offer.family == "r5" }
        val card = Infer.rateCard(test)
        val heldOut = Infer.model(train).withRateCard(listOf("r5"), card.first, card.second)
        val predicted = Compile.run(heldOut).prices
        val testPublished = test.associate { it.offer to it.price }
        val inputs = test.filter { it.offer.option == PriceList.BASE }.map { it.offer }.toSet()
        val d = Diff.run(predicted.filterKeys { it !in inputs }, testPublished.filterKeys { it !in inputs })
        line("## B. Held-out family: rules learned on m5, r5 predicted")
        line()
        line("Inputs for r5: its base rate card only (${inputs.size} Linux rows). Everything else is predicted.")
        line()
        line("| | |")
        line("|---|---|")
        line("| r5 rows to predict | ${d.published} |")
        line("| Predicted exactly (offered and price) | ${d.exact} (${pct(d.exact, d.published)}) |")
        line("| Offered but predicted absent / predicted but not offered | ${d.missing.size} / ${d.extra.size} |")
        line("| Wrong price | ${d.wrongPrice.size} |")
        line()
        line("By tenancy:")
        line()
        val toPredict = testPublished.keys.filter { it !in inputs }
        for ((ten, offers) in toPredict.groupBy { it.tenancy }.toSortedMap()) {
            val wrong = d.wrongPrice.count { it.first.tenancy == ten }
            line("- $ten: ${offers.size - wrong} of ${offers.size} exact (${pct(offers.size - wrong, offers.size)})")
        }
        line()
        line("Wrong prices by tenancy and option:")
        line()
        d.wrongPrice.groupingBy { "${it.first.tenancy}, ${it.first.option}" }.eachCount()
            .entries.sortedByDescending { it.value }
            .forEach { line("- ${it.key}: ${it.value}") }
        line()
        line("Example misses:")
        line()
        d.wrongPrice.take(5).forEach { (o, pub, got) ->
            line("- $o: published \$${pub.toPlainString()}, predicted \$${got?.toPlainString() ?: "none"}")
        }
        return sb.toString()
    }

    /** Project convention: report times in US Pacific time. */
    private fun pacific(utc: String): String =
        java.time.Instant.parse(utc).atZone(java.time.ZoneId.of("America/Los_Angeles"))
            .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a 'PT'", java.util.Locale.US))

    private fun pct(a: Int, b: Int) = if (b == 0) "n/a" else "%.1f%%".format(100.0 * a / b)
}

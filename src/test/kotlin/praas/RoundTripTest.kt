package praas

import java.io.File
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoundTripTest {
    private val fixture = File("fixtures/aws/us-east-1_m5_r5_20261107.csv")
    private val rows = PriceList.load(fixture).second

    @Test
    fun `fixture has the expected On-Demand rows`() {
        assertEquals(2002, rows.size)
    }

    @Test
    fun `round trip reproduces the published list exactly`() {
        val compiled = Compile.run(Infer.model(rows))
        val diff = Diff.run(compiled.prices, rows.associate { it.offer to it.price })
        assertTrue(diff.isEmpty, "wrong=${diff.wrongPrice.take(3)} missing=${diff.missing.take(3)} extra=${diff.extra.take(3)}")
    }

    @Test
    fun `worked example m5 xlarge Windows with SQL Std`() {
        val model = Infer.model(rows)
        val offer = Offer("m5", "xlarge", "Shared", "Used", "Windows", "SQL Std", "No License required")
        assertEquals(0, BigDecimal("0.856").compareTo(Compile.price(model, offer)))
    }

    @Test
    fun `csv parser handles quotes and commas`() {
        assertEquals(listOf("a", "b,c", "d\"e"), PriceList.parseCsvLine("\"a\",\"b,c\",\"d\"\"e\""))
    }
}

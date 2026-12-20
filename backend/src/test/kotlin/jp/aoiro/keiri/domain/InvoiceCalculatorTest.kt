package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InvoiceCalculatorTest {
    private fun input(vararg amounts: Long, mode: String = "EXCLUSIVE", rate: Int = 10, withholding: Boolean = false, wh: Long? = null) = InvoiceInput(
        invoiceNo = "ST-000002-A", issueDate = "2026-11-30", clientName = "SCALE Signal",
        items = amounts.mapIndexed { i, a -> InvoiceItem("項目${i + 1}", a) },
        taxMode = mode, taxRate = rate, withholding = withholding, withholdingAmount = wh,
    )

    @Test
    fun exclusiveTax() {
        assertEquals(InvoiceTotals(300_000, 30_000, 330_000, 0, 330_000), InvoiceCalculator.totals(input(300_000)))
        // 端数は請求書1枚で1回だけ切り捨てる
        assertEquals(InvoiceTotals(2_005, 200, 2_205, 0, 2_205), InvoiceCalculator.totals(input(1_003, 1_002)))
    }

    @Test
    fun inclusiveTax() {
        assertEquals(InvoiceTotals(300_000, 30_000, 330_000, 0, 330_000), InvoiceCalculator.totals(input(330_000, mode = "INCLUSIVE")))
        assertEquals(InvoiceTotals(10_186, 814, 11_000, 0, 11_000), InvoiceCalculator.totals(input(11_000, mode = "INCLUSIVE", rate = 8)))
    }

    @Test
    fun withholdingOnSubtotal() {
        // 税抜 300,000 円 × 10.21% = 30,630 円
        assertEquals(InvoiceTotals(300_000, 30_000, 330_000, 30_630, 299_370), InvoiceCalculator.totals(input(300_000, withholding = true)))
        // 100万円を超える部分は 20.42%
        assertEquals(102_100 + 102_100, InvoiceCalculator.totals(input(1_500_000, withholding = true)).withholdingTax)
        // 手で入れた額が優先
        assertEquals(30_000, InvoiceCalculator.totals(input(300_000, withholding = true, wh = 30_000)).withholdingTax)
        assertEquals(0, InvoiceCalculator.totals(input(300_000, withholding = false, wh = 30_000)).withholdingTax)
    }

    @Test
    fun nextNumber() {
        assertEquals("ST-000003-A", InvoiceCalculator.nextNumber("ST-000002-A"))
        assertEquals("INV-2027-001", InvoiceCalculator.nextNumber("INV-2027-000"))
        assertEquals("100", InvoiceCalculator.nextNumber("99"))
        assertEquals("ABC-2", InvoiceCalculator.nextNumber("ABC"))
        assertEquals("0001", InvoiceCalculator.nextNumber(null))
    }

    @Test
    fun validation() {
        input(300_000).normalized().validate()
        val e = assertFailsWith<ValidationException> {
            input(300_000).copy(clientName = " ", periodFrom = "2026-11-30", periodTo = "2026-11-01", issuer = InvoiceIssuer(registrationNo = "T123"))
                .normalized().validate()
        }
        assertTrue("請求先（取引先）を入れてください" in e.errors, e.errors.toString())
        assertTrue("対象期間の開始が終了より後になっています" in e.errors, e.errors.toString())
        assertTrue("登録番号は T と13桁の数字です" in e.errors, e.errors.toString())
        assertFailsWith<ValidationException> { input(-100).normalized().validate() }
        assertFailsWith<ValidationException> { input(100, withholding = true, wh = 110).normalized().validate() }
        // 名前も金額もない行は捨てる
        assertEquals(1, input(100, 0).copy(items = listOf(InvoiceItem("A", 100), InvoiceItem(" ", 0))).normalized().items.size)
    }
}

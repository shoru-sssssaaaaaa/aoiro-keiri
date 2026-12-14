package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class ConsumptionTaxCalculatorTest {
    @Test
    fun `2割特例 税込550万円の売上`() {
        // 課税標準額 5,000,000 → 国税 390,000 → 2割 78,000 → 地方 22,000
        val r = ConsumptionTaxCalculator.calculate(ConsumptionTaxMethod.SPECIAL_20, 5_500_000, 0)
        assertEquals(5_000_000, r.taxableBase10)
        assertEquals(390_000, r.nationalTaxOnSales)
        assertEquals(78_000, r.nationalTaxPayable)
        assertEquals(22_000, r.localTaxPayable)
        assertEquals(100_000, r.totalPayable)
    }

    @Test
    fun `3割特例`() {
        val r = ConsumptionTaxCalculator.calculate(ConsumptionTaxMethod.SPECIAL_30, 5_500_000, 0)
        assertEquals(117_000, r.nationalTaxPayable)
        assertEquals(33_000, r.localTaxPayable)
    }

    @Test
    fun `千円未満と百円未満の切捨`() {
        val r = ConsumptionTaxCalculator.calculate(ConsumptionTaxMethod.SPECIAL_20, 1_234_567, 0)
        assertEquals(1_122_000, r.taxableBase10) // 1,122,333 → 1,122,000
        assertEquals(87_516, r.nationalTaxOnSales)
        assertEquals(17_500, r.nationalTaxPayable) // 17,503 → 17,500
        assertEquals(4_900, r.localTaxPayable) // 4,935 → 4,900
    }
}

package jp.aoiro.keiri.domain

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class DepreciationCalculatorTest {
    @Test
    fun `償却率は国税庁の表と一致`() {
        assertEquals(250, DepreciationCalculator.straightLineRate1000(4))
        assertEquals(334, DepreciationCalculator.straightLineRate1000(3))
        assertEquals(167, DepreciationCalculator.straightLineRate1000(6))
        assertEquals(143, DepreciationCalculator.straightLineRate1000(7))
        assertEquals(67, DepreciationCalculator.straightLineRate1000(15))
    }

    @Test
    fun `定額法 PC 40万円 4年 7月使用開始`() {
        val pc = AssetForDepreciation(400_000, 4, LocalDate.of(2026, 7, 1), DepreciationMethod.STRAIGHT_LINE, businessRatio = 80)
        val y1 = DepreciationCalculator.forYear(pc, 2026)
        assertEquals(50_000, y1.depreciation) // 100,000 × 6/12
        assertEquals(40_000, y1.deductible) // 事業割合 80%
        assertEquals(100_000, DepreciationCalculator.forYear(pc, 2027).depreciation)
        // 最終年は備忘価額 1 円を残す
        val last = DepreciationCalculator.forYear(pc, 2030)
        assertEquals(49_999, last.depreciation)
        assertEquals(1, last.closingBookValue)
        assertEquals(0, DepreciationCalculator.forYear(pc, 2031).depreciation)
    }

    @Test
    fun `少額特例の上限は取得日で変わる`() {
        assertEquals(300_000, SmallAmountAsset.costLimit(LocalDate.of(2026, 3, 31)))
        assertEquals(400_000, SmallAmountAsset.costLimit(LocalDate.of(2026, 4, 1)))
    }

    @Test
    fun `少額減価償却資産と一括償却資産`() {
        val small = AssetForDepreciation(250_000, 4, LocalDate.of(2026, 3, 1), DepreciationMethod.SMALL_AMOUNT)
        assertEquals(250_000, DepreciationCalculator.forYear(small, 2026).depreciation)
        val lump = AssetForDepreciation(150_001, 4, LocalDate.of(2026, 3, 1), DepreciationMethod.LUMP_SUM_3Y)
        assertEquals(50_000, DepreciationCalculator.forYear(lump, 2026).depreciation)
        assertEquals(50_001, DepreciationCalculator.forYear(lump, 2028).depreciation)
    }
}

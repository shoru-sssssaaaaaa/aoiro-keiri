package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class HouseholdAllocatorTest {
    @Test
    fun `事業割合30%の家賃`() {
        assertEquals(840_000, HouseholdAllocator.privatePortion(1_200_000, 30.0))
    }

    @Test
    fun `端数は事業分を切捨`() {
        // 事業分 3333.3 → 3333、家事分 6667
        assertEquals(6_667, HouseholdAllocator.privatePortion(10_000, 33.333))
    }
}

class HouseholdRuleMatchTest {
    private val rent = 1
    private val utilities = 2
    private val rules = listOf(
        AllocationRule(10, "家賃", rent, null, 30.0),
        AllocationRule(11, "マンション管理費", rent, "管理費", 25.0),
        AllocationRule(12, "管理費（駐車場）", rent, "駐車場管理費", 100.0),
    )

    @Test
    fun `キーワードに当たる明細はそのルール、それ以外は科目全体のルール`() {
        val lines = listOf(
            ExpenseLine(rent, 1_200_000, "大家 家賃"),
            ExpenseLine(rent, 240_000, "〇〇管理組合 マンション管理費"),
            ExpenseLine(rent, 60_000, "駐車場管理費"),
            ExpenseLine(utilities, 50_000, "電力会社"),
        )
        val result = HouseholdAllocator.allocate(rules, lines) { "地代家賃" }.associateBy { it.ruleId }
        assertEquals(1_200_000, result.getValue(10).total)
        assertEquals(840_000, result.getValue(10).privatePortion)
        assertEquals(240_000, result.getValue(11).total)
        assertEquals(180_000, result.getValue(11).privatePortion)
        // 長いキーワードが優先され、事業割合100%なので家事分なし
        assertEquals(60_000, result.getValue(12).total)
        assertEquals(0, result.getValue(12).privatePortion)
    }

    @Test
    fun `全角半角と大文字小文字は区別しない`() {
        val r = listOf(AllocationRule(1, "ネット", utilities, "ＮＴＴ", 50.0))
        assertEquals(1, HouseholdAllocator.matchRule(ExpenseLine(utilities, 1, "ntt東日本"), r)?.id)
    }

    @Test
    fun `ルールのない科目は按分しない`() {
        assertEquals(null, HouseholdAllocator.matchRule(ExpenseLine(utilities, 1, "電力"), rules))
    }

    @Test
    fun `返金でマイナスになったルールは家事分0`() {
        val result = HouseholdAllocator.allocate(rules.take(1), listOf(ExpenseLine(rent, -1000, "返金"))) { "地代家賃" }
        assertEquals(0, result.single().privatePortion)
    }
}

class RentBreakdownTest {
    private val rent = 1
    private val rules = listOf(
        AllocationRule(1, "家賃", rent, null, 30.0),
        AllocationRule(2, "管理費", rent, "管理組合", 50.0),
    )

    @Test
    fun `支払先ごとにルールの割合で必要経費を出す`() {
        val lines = listOf(
            "大家A" to ExpenseLine(rent, 1_200_000, "大家A 家賃"),
            "管理組合" to ExpenseLine(rent, 240_000, "管理組合 管理費"),
        )
        // 家事分 840,000 + 120,000
        val rows = RentBreakdown.distribute(lines, rules, 960_000).associateBy { it.partner }
        assertEquals(360_000, rows.getValue("大家A").deductible)
        assertEquals(120_000, rows.getValue("管理組合").deductible)
    }

    @Test
    fun `按分の仕訳がなければ全額が必要経費`() {
        val rows = RentBreakdown.distribute(listOf("大家A" to ExpenseLine(rent, 100_000, "")), rules, 0)
        assertEquals(100_000, rows.single().deductible)
    }

    @Test
    fun `ルールを消したあとは支払額の比で配り、合計は合う`() {
        val lines = listOf("A" to ExpenseLine(rent, 100_000, ""), "B" to ExpenseLine(rent, 300_000, ""))
        val rows = RentBreakdown.distribute(lines, emptyList(), 100_000)
        assertEquals(listOf(75_000L, 225_000L), rows.map { it.deductible })
    }
}

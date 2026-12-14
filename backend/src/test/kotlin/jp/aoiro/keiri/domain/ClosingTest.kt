package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ClosingTest {
    @Test
    fun `青色申告特別控除は所得が上限`() {
        assertEquals(650_000, BlueDeduction.amount(5_000_000, 650_000, 2026))
        assertEquals(300_000, BlueDeduction.amount(300_000, 650_000, 2026))
        assertEquals(0, BlueDeduction.amount(-100_000, 650_000, 2026))
        assertFailsWith<IllegalArgumentException> { BlueDeduction.amount(1, 123, 2026) }
    }

    @Test
    fun `75万円控除は2027年分から`() {
        assertEquals(750_000, BlueDeduction.amount(5_000_000, 750_000, 2027))
        assertFailsWith<IllegalArgumentException> { BlueDeduction.amount(5_000_000, 750_000, 2026) }
    }

    @Test
    fun `繰越では事業主貸借を0に戻し元入金を差額で求める`() {
        val closing = listOf(
            ClosingBalance(1, "102", "ASSET", 3_000_000),
            ClosingBalance(2, "110", "ASSET", 350_000),
            ClosingBalance(3, "190", "ASSET", 1_000_000), // 事業主貸
            ClosingBalance(4, "202", "LIABILITY", 50_000),
            ClosingBalance(5, "290", "LIABILITY", 400_000), // 事業主借
            ClosingBalance(6, "103", "ASSET", 0),
        )
        val opening = OpeningCarryForward.fromClosing(closing)
        assertEquals(listOf(1, 2, 4), opening.map { it.accountId })
        val categories = closing.associate { it.accountId to it.category }
        assertEquals(3_300_000, OpeningCarryForward.capital(opening) { categories.getValue(it) })
    }
}

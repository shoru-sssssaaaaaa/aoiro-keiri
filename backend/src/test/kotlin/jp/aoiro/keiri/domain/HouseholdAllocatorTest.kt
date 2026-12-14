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

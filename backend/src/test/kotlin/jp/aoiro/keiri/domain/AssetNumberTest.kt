package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AssetNumberTest {
    @Test
    fun nextFollowsLargestAutoNumber() {
        assertEquals(listOf("A-0001"), AssetNumber.next(emptyList()))
        assertEquals(listOf("A-0010", "A-0011"), AssetNumber.next(listOf("A-0009", "A-0002", "PC-0500", "A-12B"), 2))
        assertEquals(listOf("A-100000000", "A-100000001"), AssetNumber.next(listOf("A-99999999"), 2))
        assertEquals(listOf("A-100000001"), AssetNumber.next(listOf("A-100000000")))
        assertEquals(listOf("A-10000"), AssetNumber.next(listOf("A-9999")))
    }

    @Test
    fun normalizes() {
        assertEquals("PC-01", AssetNumber.normalize(" ｐｃ-０１ "))
        for (v in listOf("CAM−1", "CAM‐1", "CAMー1", "ＣＡＭ－１")) assertEquals("CAM-1", AssetNumber.normalize(v))
        assertEquals("モニター1", AssetNumber.normalize("モニター1"))
        assertFailsWith<IllegalArgumentException> { AssetNumber.normalize("　") }
        assertFailsWith<IllegalArgumentException> { AssetNumber.normalize("A".repeat(31)) }
    }

    @Test
    fun splitCostKeepsTotal() {
        assertEquals(listOf(334L, 333L, 333L), AssetNumber.splitCost(1000, 3))
    }
}

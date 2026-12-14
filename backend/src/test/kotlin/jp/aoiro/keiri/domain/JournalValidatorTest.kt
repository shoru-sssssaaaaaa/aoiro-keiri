package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JournalValidatorTest {
    private fun entry(vararg lines: JournalLineInput, invoiceNo: String? = null) =
        JournalEntryInput(entryDate = "2026-04-01", partnerInvoiceNo = invoiceNo, lines = lines.toList())

    @Test
    fun `貸借が一致する仕訳は有効`() {
        val e = entry(JournalLineInput(Side.D, 1, 1100, "PURCH10"), JournalLineInput(Side.C, 2, 1100))
        assertEquals(emptyList(), JournalValidator.validate(e))
    }

    @Test
    fun `貸借不一致はエラー`() {
        val e = entry(JournalLineInput(Side.D, 1, 1000), JournalLineInput(Side.C, 2, 900))
        assertTrue(JournalValidator.validate(e).any { it.contains("一致しません") })
    }

    @Test
    fun `登録番号の形式チェック`() {
        val lines = arrayOf(JournalLineInput(Side.D, 1, 100), JournalLineInput(Side.C, 2, 100))
        assertEquals(emptyList(), JournalValidator.validate(entry(*lines, invoiceNo = "T1234567890123")))
        assertTrue(JournalValidator.validate(entry(*lines, invoiceNo = "1234567890123")).isNotEmpty())
    }
}

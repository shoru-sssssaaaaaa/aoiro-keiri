package jp.aoiro.keiri.ai

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReceiptSuggestionNormalizerTest {
    private val accounts = listOf(AccountChoice("521", "会議費"), AccountChoice("510", "消耗品費"))
    private val today = LocalDate.of(2026, 12, 14)

    @Test
    fun keepsValidValues() {
        val s = ReceiptSuggestionNormalizer.normalize(
            RawReceipt("2026-11-18", 2420, " カフェ ", "T1234567890123", 2420, null, "521", "打合せ"), accounts, today,
        )
        assertEquals("2026-11-18", s.transactionDate)
        assertEquals(2420, s.totalAmount)
        assertEquals("カフェ", s.partner)
        assertEquals("T1234567890123", s.invoiceNo)
        assertEquals("521", s.accountCode)
        assertTrue(s.notes.isEmpty())
    }

    @Test
    fun dropsInvalidValues() {
        val s = ReceiptSuggestionNormalizer.normalize(
            RawReceipt("2026-02-30", -5, "", "T12345", null, null, "999", null), accounts, today,
        )
        assertNull(s.transactionDate)
        assertNull(s.totalAmount)
        assertNull(s.partner)
        assertNull(s.invoiceNo)
        assertNull(s.accountCode)
        assertEquals(2, s.notes.size)
    }

    @Test
    fun normalizesInvoiceNumberAndRejectsFutureDates() {
        val s = ReceiptSuggestionNormalizer.normalize(
            RawReceipt("2027-01-20", 1000, null, "Ｔ１２３４-５６７８-９０１２３", 600, 400, null, null), accounts, today,
        )
        assertEquals("T1234567890123", s.invoiceNo)
        assertNull(s.transactionDate)
        assertTrue(s.notes.any { it.contains("混在") })
    }

    @Test
    fun rejectsNonReceipt() {
        assertFailsWith<IllegalArgumentException> {
            ReceiptSuggestionNormalizer.normalize(RawReceipt(is_receipt = false), accounts, today)
        }
    }
}

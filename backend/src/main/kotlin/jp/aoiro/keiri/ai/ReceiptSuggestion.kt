package jp.aoiro.keiri.ai

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** 画面に返す読み取り結果。確信が持てない項目は null */
@Serializable
data class ReceiptSuggestion(
    val transactionDate: String? = null,
    val totalAmount: Long? = null,
    val partner: String? = null,
    val invoiceNo: String? = null,
    val amount10: Long? = null,
    val amount8: Long? = null,
    val accountCode: String? = null,
    val description: String? = null,
    val notes: List<String> = emptyList(),
)

/** AI が返す生の JSON（構造化出力のスキーマと同じ形） */
@Serializable
data class RawReceipt(
    val transaction_date: String? = null,
    val total_amount: Long? = null,
    val partner: String? = null,
    val invoice_registration_number: String? = null,
    val amount_10_percent: Long? = null,
    val amount_8_percent: Long? = null,
    val account_code: String? = null,
    val description: String? = null,
    val is_receipt: Boolean = true,
)

data class AccountChoice(val code: String, val name: String)

class AiUnavailableException(message: String) : RuntimeException(message)
class AiFailedException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

interface ReceiptAnalyzer {
    val model: String
    fun analyze(bytes: ByteArray, contentType: String, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion
}

/** AI の出力は信用せず、帳簿に入れてよい形かをここで確かめる */
object ReceiptSuggestionNormalizer {
    private val INVOICE = Regex("^T\\d{13}$")
    private val ISO = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)
    private const val MAX_AMOUNT = 9_999_999_999L

    fun normalize(raw: RawReceipt, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion {
        // 利用者の写真の問題なので 400 で返す（AI の障害ではない）
        if (!raw.is_receipt) throw IllegalArgumentException("レシートや領収書として読み取れませんでした")
        val notes = mutableListOf<String>()
        val date = raw.transaction_date?.trim()?.let { s ->
            runCatching { LocalDate.parse(s, ISO) }.getOrNull()
                ?.takeIf { !it.isAfter(today.plusDays(1)) && it.year >= 2000 }
        }
        if (raw.transaction_date != null && date == null) notes += "日付を読み取れませんでした"
        fun amount(v: Long?) = v?.takeIf { it in 1..MAX_AMOUNT }
        val total = amount(raw.total_amount)
        val a10 = amount(raw.amount_10_percent)
        val a8 = amount(raw.amount_8_percent)
        val invoice = raw.invoice_registration_number
            ?.let { Normalizer.normalize(it, Normalizer.Form.NFKC).uppercase().replace(Regex("[\\s\\-‐－ー]"), "") }
            ?.takeIf { it.isNotEmpty() }
        val validInvoice = invoice?.takeIf { INVOICE.matches(it) }
        if (invoice != null && validInvoice == null) notes += "登録番号の形式が正しくないため入れていません（T+13桁）"
        if (a10 != null && a8 != null) notes += "10%と8%の品目が混在しています。分けて記帳する場合は「仕訳の入力」を使ってください"
        val account = raw.account_code?.trim()?.takeIf { code -> accounts.any { it.code == code } }
        return ReceiptSuggestion(
            transactionDate = date?.toString(),
            totalAmount = total,
            partner = raw.partner?.trim()?.take(100)?.takeIf { it.isNotEmpty() },
            invoiceNo = validInvoice,
            amount10 = a10,
            amount8 = a8,
            accountCode = account,
            description = raw.description?.trim()?.take(200)?.takeIf { it.isNotEmpty() },
            notes = notes,
        )
    }
}

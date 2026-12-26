package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeParseException

@Serializable
enum class Side { D, C }

@Serializable
data class JournalLineInput(
    val side: Side,
    val accountId: Int,
    /** 税込金額（円） */
    val amount: Long,
    val taxCode: String = "OUT",
    val memo: String? = null,
)

@Serializable
data class JournalEntryInput(
    /** yyyy-MM-dd */
    val entryDate: String,
    val description: String = "",
    val partner: String? = null,
    val partnerInvoiceNo: String? = null,
    val kind: String = "NORMAL",
    /** 買った物に資産管理番号を付ける。仕訳を作るときだけ使い、訂正では見ない */
    val equipment: EquipmentIssue? = null,
    val lines: List<JournalLineInput>,
)

/** 厳密な ISO 日付として解釈する（2026-02-30 などはエラー） */
fun parseDateOrNull(value: String): LocalDate? = try {
    LocalDate.parse(value)
} catch (_: DateTimeParseException) {
    null
}

fun parseDate(value: String, label: String = "日付"): LocalDate =
    parseDateOrNull(value) ?: throw ValidationException(listOf("${label}が正しくありません（yyyy-MM-dd）: $value"))

class ValidationException(val errors: List<String>) : RuntimeException(errors.joinToString("; "))

object JournalValidator {
    private val invoiceNoPattern = Regex("^T[0-9]{13}$")
    private val kinds = setOf("NORMAL", "OPENING", "HOUSEHOLD", "DEPRECIATION")

    fun validate(input: JournalEntryInput): List<String> {
        val errors = mutableListOf<String>()
        if (parseDateOrNull(input.entryDate) == null) errors += "日付が正しくありません（yyyy-MM-dd）: ${input.entryDate}"
        if (input.kind !in kinds) errors += "仕訳種別が不正です: ${input.kind}"
        val invoiceNo = input.partnerInvoiceNo
        if (!invoiceNo.isNullOrBlank() && !invoiceNoPattern.matches(invoiceNo)) {
            errors += "登録番号は T + 13桁の数字で入力してください"
        }
        if (input.lines.size < 2) errors += "仕訳には借方と貸方の行が必要です"
        if (input.lines.any { it.amount <= 0 }) errors += "金額は1円以上で入力してください"
        val debit = input.lines.filter { it.side == Side.D }.sumOf { it.amount }
        val credit = input.lines.filter { it.side == Side.C }.sumOf { it.amount }
        if (input.lines.none { it.side == Side.D } || input.lines.none { it.side == Side.C }) {
            errors += "借方と貸方の両方が必要です"
        } else if (debit != credit) {
            errors += "借方合計（$debit 円）と貸方合計（$credit 円）が一致しません"
        }
        return errors
    }

    fun requireValid(input: JournalEntryInput) {
        val errors = validate(input)
        if (errors.isNotEmpty()) throw ValidationException(errors)
    }
}

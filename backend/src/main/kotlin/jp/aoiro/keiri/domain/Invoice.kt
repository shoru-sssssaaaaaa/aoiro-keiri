package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

/** 請求元（自分）の情報と振込先 */
@Serializable
data class InvoiceIssuer(
    /** 正式名称（屋号でも氏名でも） */
    val name: String = "",
    /** 住所。改行で複数行にできる */
    val address: String = "",
    val phone: String = "",
    val email: String = "",
    /** 適格請求書発行事業者の登録番号（T + 13桁） */
    val registrationNo: String = "",
    val bankName: String = "",
    val branchName: String = "",
    /** 普通・当座など */
    val accountType: String = "普通",
    val accountNumber: String = "",
    val accountHolder: String = "",
    /** 振込手数料の負担（例: 振込側負担） */
    val feeBearer: String = "振込側負担",
) {
    fun normalized() = copy(
        name = name.trim(),
        address = address.trim().lines().joinToString("\n") { it.trim() },
        phone = phone.trim(),
        email = email.trim(),
        registrationNo = registrationNo.trim().uppercase(),
        bankName = bankName.trim(),
        branchName = branchName.trim(),
        accountType = accountType.trim(),
        accountNumber = accountNumber.trim(),
        accountHolder = accountHolder.trim(),
        feeBearer = feeBearer.trim(),
    )

    fun errors(): List<String> = buildList {
        if (registrationNo.isNotEmpty() && !Regex("^T[0-9]{13}$").matches(registrationNo)) add("登録番号は T と13桁の数字です")
        listOf(name to "正式名称", address to "住所", phone to "電話", email to "メール", bankName to "金融機関名",
            branchName to "支店名", accountType to "預金種別", accountNumber to "口座番号", accountHolder to "口座名義", feeBearer to "振込手数料の負担")
            .forEach { (v, label) -> if (v.length > 200) add("${label}が長すぎます（200文字まで）") }
    }
}

/** 請求明細の1行。金額は taxMode が EXCLUSIVE なら税抜、INCLUSIVE なら税込 */
@Serializable
data class InvoiceItem(val name: String, val amount: Long)

@Serializable
data class InvoiceInput(
    val invoiceNo: String,
    /** 表題の下に出す「2026年11月分」など。空なら出さない */
    val title: String = "",
    val issueDate: String,
    val clientName: String,
    /** 御中・様 */
    val clientHonorific: String = "御中",
    val periodFrom: String? = null,
    val periodTo: String? = null,
    val items: List<InvoiceItem>,
    /** EXCLUSIVE（外税）/ INCLUSIVE（内税） */
    val taxMode: String = "EXCLUSIVE",
    /** 10 / 8（軽減税率）/ 0（消費税の対象外） */
    val taxRate: Int = 10,
    /** 源泉徴収される報酬か */
    val withholding: Boolean = false,
    /** 源泉徴収税額。null なら税抜金額から自動で計算する */
    val withholdingAmount: Long? = null,
    val dueDate: String? = null,
    val notes: String = "",
    val issuer: InvoiceIssuer = InvoiceIssuer(),
) {
    fun normalized() = copy(
        invoiceNo = invoiceNo.trim(),
        title = title.trim(),
        clientName = clientName.trim(),
        clientHonorific = clientHonorific.trim(),
        periodFrom = periodFrom?.trim()?.ifEmpty { null },
        periodTo = periodTo?.trim()?.ifEmpty { null },
        items = items.map { it.copy(name = it.name.trim()) }.filter { it.name.isNotEmpty() || it.amount != 0L },
        withholdingAmount = if (withholding) withholdingAmount else null,
        dueDate = dueDate?.trim()?.ifEmpty { null },
        notes = notes.trim(),
        issuer = issuer.normalized(),
    )

    /** normalized() の後に呼ぶ */
    fun validate() {
        val errors = mutableListOf<String>()
        if (invoiceNo.isEmpty()) errors += "請求書番号を入れてください"
        if (invoiceNo.length > 50) errors += "請求書番号が長すぎます（50文字まで）"
        if (title.length > 100) errors += "表題が長すぎます（100文字まで）"
        if (parseDateOrNull(issueDate) == null) errors += "発行日が正しくありません"
        if (clientName.isEmpty()) errors += "請求先（取引先）を入れてください"
        if (clientName.length > 200) errors += "請求先が長すぎます（200文字まで）"
        if (clientHonorific.length > 10) errors += "敬称が長すぎます"
        val from = periodFrom?.let(::parseDateOrNull)
        val to = periodTo?.let(::parseDateOrNull)
        if (periodFrom != null && from == null) errors += "対象期間（開始）が正しくありません"
        if (periodTo != null && to == null) errors += "対象期間（終了）が正しくありません"
        if ((periodFrom == null) != (periodTo == null)) errors += "対象期間は開始と終了の両方を入れてください"
        if (from != null && to != null && from > to) errors += "対象期間の開始が終了より後になっています"
        if (dueDate != null && parseDateOrNull(dueDate) == null) errors += "支払期日が正しくありません"
        if (items.isEmpty()) errors += "請求項目を1行以上入れてください"
        if (items.size > 50) errors += "請求項目は50行までです"
        items.forEachIndexed { i, item ->
            if (item.name.isEmpty()) errors += "${i + 1}行目の請求項目の名前を入れてください"
            if (item.name.length > 200) errors += "${i + 1}行目の請求項目が長すぎます（200文字まで）"
            if (item.amount == 0L) errors += "${i + 1}行目の金額を入れてください"
            if (item.amount !in -MAX_AMOUNT..MAX_AMOUNT) errors += "${i + 1}行目の金額が大きすぎます"
        }
        if (taxMode !in setOf("EXCLUSIVE", "INCLUSIVE")) errors += "税区分は外税か内税です"
        if (taxRate !in setOf(10, 8, 0)) errors += "税率は 10%・8%・0% のどれかです"
        if (notes.length > 2000) errors += "備考が長すぎます（2000文字まで）"
        errors += issuer.errors()
        if (errors.isEmpty()) {
            val t = InvoiceCalculator.totals(this)
            if (t.subtotal <= 0) errors += "合計金額がプラスになるように入れてください"
            if (withholdingAmount != null && (withholdingAmount < 0 || withholdingAmount >= t.total)) {
                errors += "源泉徴収税額は税込金額より少ない額を入れてください"
            }
        }
        if (errors.isNotEmpty()) throw ValidationException(errors)
    }

    companion object {
        const val MAX_AMOUNT = 1_000_000_000_000L
    }
}

@Serializable
data class InvoiceTotals(
    /** 税抜金額 */
    val subtotal: Long,
    val tax: Long,
    /** 税込金額 */
    val total: Long,
    val withholdingTax: Long,
    /** 差引請求額（税込金額 − 源泉徴収税額） */
    val billed: Long,
)

object InvoiceCalculator {
    /**
     * 消費税は請求書1枚・税率ごとに1回だけ端数処理（1円未満切捨て）する（インボイス制度のルール）。
     * 源泉徴収は、消費税が分けて書かれていれば税抜金額にかかる。
     */
    fun totals(input: InvoiceInput): InvoiceTotals {
        val sum = input.items.sumOf { it.amount }
        val rate = input.taxRate.toLong()
        val (subtotal, tax) = if (input.taxMode == "INCLUSIVE") {
            val tax = if (sum > 0) sum * rate / (100 + rate) else 0
            sum - tax to tax
        } else {
            sum to if (sum > 0) sum * rate / 100 else 0
        }
        val total = subtotal + tax
        val withholding = when {
            !input.withholding -> 0
            input.withholdingAmount != null -> input.withholdingAmount
            else -> withholdingTaxOn(subtotal)
        }
        return InvoiceTotals(subtotal, tax, total, withholding, total - withholding)
    }

    /**
     * 報酬・料金の源泉徴収税額（所得税＋復興特別所得税）。
     * 100万円以下の部分は 10.21%、100万円を超える部分は 20.42%（1円未満切捨て）。
     */
    fun withholdingTaxOn(base: Long): Long = when {
        base <= 0 -> 0
        base <= 1_000_000 -> base * 1021 / 10_000
        else -> (base - 1_000_000) * 2042 / 10_000 + 102_100
    }

    /** 直前の請求書番号の最後の数字を1つ進める（ST-000002-A → ST-000003-A）。数字がなければ末尾に -2 */
    fun nextNumber(previous: String?): String {
        if (previous.isNullOrBlank()) return "0001"
        val m = Regex("\\d+(?!.*\\d)").find(previous) ?: return "$previous-2"
        val next = (m.value.toBigInteger() + java.math.BigInteger.ONE).toString().padStart(m.value.length, '0')
        return previous.replaceRange(m.range, next)
    }
}

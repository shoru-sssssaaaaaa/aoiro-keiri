package jp.aoiro.keiri.ai

import com.anthropic.models.beta.messages.BetaContentBlockParam
import kotlinx.serialization.Serializable
import jp.aoiro.keiri.domain.HouseholdAllocator
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode

/** アップロードされた前年の申告書類1つ */
class ReturnFile(val name: String, val contentType: String, val bytes: ByteArray)

/** 画面に返す按分ルールの提案。利用者が確認・修正してから保存する */
@Serializable
data class HouseholdRuleProposal(
    val name: String,
    val accountCode: String,
    val keyword: String? = null,
    val businessRatio: Double,
    /** 提案の根拠（例: 地代家賃の内訳 ○○ 賃借料 1,200,000円のうち必要経費 360,000円） */
    val source: String,
)

@Serializable
data class PreviousExpense(val accountCode: String?, val label: String, val amount: Long)

@Serializable
data class PreviousReturnSummary(
    val year: Int? = null,
    val proposals: List<HouseholdRuleProposal> = emptyList(),
    /** 前年の経費（参考表示用） */
    val expenses: List<PreviousExpense> = emptyList(),
    val notes: List<String> = emptyList(),
)

interface PreviousReturnAnalyzer {
    fun analyze(files: List<ReturnFile>, accounts: List<AccountChoice>): PreviousReturnSummary
}

// ---- AI が返す生の JSON（構造化出力のスキーマと同じ形） ----

@Serializable
data class RawRentItem(
    val payee: String? = null,
    val property: String? = null,
    val annual_rent: Long? = null,
    val deductible_amount: Long? = null,
)

@Serializable
data class RawAllocation(
    val name: String? = null,
    val account_code: String? = null,
    val keyword: String? = null,
    val business_ratio_percent: Double? = null,
    val evidence: String? = null,
)

@Serializable
data class RawExpense(val account_code: String? = null, val label: String? = null, val amount: Long? = null)

@Serializable
data class RawPreviousReturn(
    val is_tax_return: Boolean = true,
    val year: Int? = null,
    val rent_items: List<RawRentItem> = emptyList(),
    val allocations: List<RawAllocation> = emptyList(),
    val expenses: List<RawExpense> = emptyList(),
)

/** AI の出力は信用せず、ルールとして保存してよい形かをここで確かめる */
object PreviousReturnNormalizer {
    private const val RENT_CODE = "516"
    private const val MAX_AMOUNT = 9_999_999_999L

    fun normalize(raw: RawPreviousReturn, accounts: List<AccountChoice>): PreviousReturnSummary {
        if (!raw.is_tax_return) throw IllegalArgumentException("確定申告書・青色申告決算書として読み取れませんでした")
        val codes = accounts.map { it.code }.toSet()
        val notes = mutableListOf<String>()
        val proposals = mutableListOf<HouseholdRuleProposal>()

        // 地代家賃の内訳: 必要経費算入額 ÷ 賃借料 が事業割合。同じ支払先の行はまとめる
        data class Rent(val payee: String?, val properties: List<String>, val rent: Long, val deductible: Long)
        val rents = raw.rent_items.mapNotNull { r ->
            val rent = r.annual_rent?.takeIf { it in 1..MAX_AMOUNT } ?: return@mapNotNull null
            val deductible = r.deductible_amount?.takeIf { it in 0..rent } ?: return@mapNotNull null
            Rent(
                r.payee?.trim()?.takeIf { it.isNotEmpty() }?.take(100),
                listOfNotNull(r.property?.trim()?.takeIf { it.isNotEmpty() }?.take(100)),
                rent, deductible,
            )
        }.groupBy { it.payee?.let(HouseholdAllocator::normalize) }
            .map { (_, rows) -> Rent(rows.first().payee, rows.flatMap { it.properties }.distinct(), rows.sumOf { it.rent }, rows.sumOf { it.deductible }) }
            .filter { it.deductible < it.rent } // 全額経費なら按分は不要

        fun source(r: Rent) = "地代家賃の内訳: ${listOfNotNull(r.payee, r.properties.joinToString("・").ifEmpty { null }).joinToString(" ")} " +
            "賃借料 ${yen(r.rent)}のうち必要経費 ${yen(r.deductible)}"
        val ratios = rents.map { ratio(it.deductible, it.rent) }.distinct()
        if (ratios.size == 1) {
            // 割合が1つなら科目全体のルールにする（支払先の書き方が帳簿と違っても当てはまるように）
            val only = rents.singleOrNull()
            proposals += HouseholdRuleProposal(
                name = only?.properties?.firstOrNull() ?: only?.payee ?: "地代家賃",
                accountCode = RENT_CODE,
                keyword = null,
                businessRatio = ratios.single(),
                source = rents.joinToString(" / ") { source(it) },
            )
        } else if (rents.isNotEmpty()) {
            for (r in rents) {
                proposals += HouseholdRuleProposal(
                    name = r.properties.firstOrNull() ?: r.payee ?: "地代家賃",
                    accountCode = RENT_CODE,
                    keyword = r.payee,
                    businessRatio = ratio(r.deductible, r.rent),
                    source = source(r),
                )
            }
            notes += "地代家賃は支払先ごとに割合が違うため、支払先の名前をキーワードにしています。今年の帳簿の取引先と同じ書き方か確認してください（違うと按分されません）"
        }

        for (a in raw.allocations) {
            val percent = a.business_ratio_percent?.takeIf { it in 0.0..100.0 } ?: continue
            val code = a.account_code?.trim()?.takeIf { it in codes }
            if (code == null) {
                notes += "「${a.name ?: "不明"}」は科目が分からないため提案に入れていません"
                continue
            }
            val keyword = a.keyword?.trim()?.takeIf { it.isNotEmpty() }?.take(100)
            // 地代家賃の内訳や、ほかの記載と同じものは二重に出さない
            if (proposals.any { it.accountCode == code && it.keyword?.let(HouseholdAllocator::normalize) == keyword?.let(HouseholdAllocator::normalize) }) continue
            proposals += HouseholdRuleProposal(
                name = a.name?.trim()?.takeIf { it.isNotEmpty() }?.take(100) ?: accounts.first { it.code == code }.name,
                accountCode = code,
                keyword = keyword,
                businessRatio = BigDecimal.valueOf(percent).setScale(2, RoundingMode.HALF_UP).toDouble(),
                source = a.evidence?.trim()?.takeIf { it.isNotEmpty() }?.take(300) ?: "書類の記載から",
            )
        }

        val expenses = raw.expenses.mapNotNull { e ->
            val amount = e.amount?.takeIf { it in 1..MAX_AMOUNT } ?: return@mapNotNull null
            val code = e.account_code?.trim()?.takeIf { it in codes }
            val label = e.label?.trim()?.takeIf { it.isNotEmpty() }?.take(50)
                ?: accounts.firstOrNull { it.code == code }?.name ?: return@mapNotNull null
            PreviousExpense(code, label, amount)
        }
        if (proposals.isEmpty()) notes += "按分していた経費は見つかりませんでした。下の「かんたん設定」で設定できます"
        return PreviousReturnSummary(raw.year?.takeIf { it in 2000..2100 }, proposals, expenses, notes)
    }

    private fun ratio(part: Long, whole: Long): Double =
        BigDecimal.valueOf(part * 100).divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP).toDouble()

    private fun yen(v: Long) = "%,d円".format(v)
}

/** Claude API で前年の確定申告書類を読み取る */
class ClaudePreviousReturnAnalyzer(private val claude: ClaudeStructured) : PreviousReturnAnalyzer {
    private val json = Json { ignoreUnknownKeys = true }

    override fun analyze(files: List<ReturnFile>, accounts: List<AccountChoice>): PreviousReturnSummary {
        require(files.isNotEmpty()) { "ファイルがありません" }
        val blocks = files.flatMap { f ->
            ClaudeStructured.fileBlock(f.bytes, f.contentType)?.let { listOf(it) }
                ?: listOf(BetaContentBlockParam.ofText("ファイル「${f.name}」の内容:\n${decodeText(f.bytes)}"))
        }
        val accountList = accounts.joinToString("\n") { "${it.code}: ${it.name}" }
        val text = claude.call(
            SYSTEM_PROMPT,
            blocks + BetaContentBlockParam.ofText("経費の勘定科目は次から選んでください（コード: 名前）。\n$accountList"),
            schema(),
            "この書類の読み取り",
        )
        val raw = try {
            json.decodeFromString<RawPreviousReturn>(text)
        } catch (e: Exception) {
            throw AiFailedException("AIの応答を読み取れませんでした", e)
        }
        return PreviousReturnNormalizer.normalize(raw, accounts)
    }

    private fun schema() = ClaudeStructured.run {
        schema(
            linkedMapOf(
                "is_tax_return" to mapOf("type" to "boolean", "description" to "確定申告書・青色申告決算書・収支内訳書、またはその控えやデータなら true"),
                "year" to nullable("integer", "何年分の申告か（西暦）。令和7年分なら 2025"),
                "rent_items" to mapOf(
                    "type" to "array",
                    "description" to "青色申告決算書2ページ目「地代家賃の内訳」の各行。なければ空配列",
                    "items" to objectSchema(
                        linkedMapOf(
                            "payee" to nullable("string", "支払先の名前"),
                            "property" to nullable("string", "賃借物件（例: 自宅兼事務所、駐車場）"),
                            "annual_rent" to nullable("integer", "本年中の賃借料・権利金等（円）"),
                            "deductible_amount" to nullable("integer", "左の賃借料のうち必要経費算入額（円）"),
                        ),
                    ),
                ),
                "allocations" to mapOf(
                    "type" to "array",
                    "description" to "地代家賃の内訳以外で、事業割合（家事按分）が書類にはっきり書かれている経費。" +
                        "例: 本年中における特殊事情欄の「マンション管理費は30%を経費」、メモ・表の「通信費 50%」。推測では入れない",
                    "items" to objectSchema(
                        linkedMapOf(
                            "name" to nullable("string", "支払いの名前（例: マンション管理費、電気代、土地の地代）"),
                            "account_code" to nullable("string", "当てはまる経費の勘定科目コード（一覧から選ぶ）"),
                            "keyword" to nullable("string", "その支払いだけを見分けるための取引先名や語（例: 管理組合）。科目全体に当てはまるなら null"),
                            "business_ratio_percent" to nullable("number", "事業で使う割合（%）"),
                            "evidence" to nullable("string", "根拠になった記載をそのまま短く"),
                        ),
                    ),
                ),
                "expenses" to mapOf(
                    "type" to "array",
                    "description" to "損益計算書の経費の各行（金額が0のものは除く）",
                    "items" to objectSchema(
                        linkedMapOf(
                            "account_code" to nullable("string", "当てはまる勘定科目コード（一覧から選ぶ。なければ null）"),
                            "label" to nullable("string", "書類上の科目名"),
                            "amount" to nullable("integer", "金額（円）"),
                        ),
                    ),
                ),
            ),
        )
    }

    companion object {
        /** UTF-8 として読めなければ Shift_JIS（e-Tax や会計ソフトの CSV に多い）として読む */
        fun decodeText(bytes: ByteArray): String = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (e: java.nio.charset.CharacterCodingException) {
            String(bytes, charset("MS932"))
        }

        private const val SYSTEM_PROMPT =
            "あなたは日本の個人事業主の経理を手伝います。渡されるのは前年の確定申告書・青色申告決算書（またはその控え・データ）です。" +
                "今年の家事按分（自宅兼事務所の家賃・地代・マンション管理費・光熱費などのうち、事業で使う割合）を設定するため、" +
                "書類から按分に関わる記載と経費の金額を読み取ってください。" +
                "書類に書かれていることだけを使い、読めない・書かれていない項目は推測せず null にしてください。" +
                "金額は円の整数で、カンマや円記号は付けません。"
    }
}

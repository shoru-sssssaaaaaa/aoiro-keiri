package jp.aoiro.keiri.ai

import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import kotlinx.serialization.json.Json
import java.time.LocalDate

/** Claude API でレシート・領収書を読み取る */
class ClaudeReceiptAnalyzer(private val claude: ClaudeStructured) : ReceiptAnalyzer {
    constructor(apiKey: String, model: String = DEFAULT_MODEL, baseUrl: String? = null) : this(ClaudeStructured(apiKey, model, baseUrl))

    override val model: String get() = claude.model
    private val json = Json { ignoreUnknownKeys = true }

    override fun analyze(bytes: ByteArray, contentType: String, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion {
        val file = ClaudeStructured.fileBlock(bytes, contentType)
            ?: throw IllegalArgumentException("AIで読み取れるのは JPEG・PNG・GIF・WebP・PDF です")
        val accountList = accounts.joinToString("\n") { "${it.code}: ${it.name}" }
        val text = claude.call(
            SYSTEM_PROMPT,
            listOf(file, BetaContentBlockParam.ofText("今日は $today です。\n経費の勘定科目は次から選んでください（コード: 名前）。\n$accountList")),
            schema(),
            "この画像の読み取り",
        )
        val raw = try {
            json.decodeFromString<RawReceipt>(text)
        } catch (e: Exception) {
            throw AiFailedException("AIの応答を読み取れませんでした", e)
        }
        return ReceiptSuggestionNormalizer.normalize(raw, accounts, today)
    }

    private fun schema(): BetaJsonOutputFormat.Schema {
        fun nullable(type: String, description: String) = ClaudeStructured.nullable(type, description)
        return ClaudeStructured.schema(
            linkedMapOf(
                "is_receipt" to mapOf("type" to "boolean", "description" to "レシート・領収書・請求書の画像なら true"),
                "transaction_date" to nullable("string", "取引日 YYYY-MM-DD。和暦は西暦に直す。読めなければ null"),
                "total_amount" to nullable("integer", "支払総額（税込、円）"),
                "partner" to nullable("string", "発行した店・会社の名前"),
                "invoice_registration_number" to nullable("string", "適格請求書発行事業者の登録番号（T+13桁）。記載がなければ null"),
                "amount_10_percent" to nullable("integer", "標準税率10%対象の税込金額。記載がなければ null"),
                "amount_8_percent" to nullable("integer", "軽減税率8%対象の税込金額。記載がなければ null"),
                "account_code" to nullable("string", "最も当てはまる経費の勘定科目コード（一覧から選ぶ）"),
                "description" to nullable("string", "品名（何を買ったか）を20字程度で。品物が複数なら代表的なものに「ほか」を付ける（例: コピー用紙ほか）"),
            ),
        )
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        private const val SYSTEM_PROMPT =
            "あなたは日本の個人事業主の経理を手伝います。渡されたレシート・領収書・請求書から、帳簿に入れる項目を読み取ってください。" +
                "画像に書かれていることだけを使い、読めない・書かれていない項目は推測せず null にしてください。" +
                "金額は円の整数で、カンマや円記号は付けません。" +
                "勘定科目は品目と店の種類から、渡された一覧で最も当てはまるものを選んでください（飲食店での打合せは会議費、交通機関は旅費交通費など）。"
    }
}

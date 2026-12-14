package jp.aoiro.keiri.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaBase64PdfSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.Base64

/** Claude API でレシート・領収書を読み取る */
class ClaudeReceiptAnalyzer(
    apiKey: String,
    override val model: String = DEFAULT_MODEL,
    baseUrl: String? = null,
) : ReceiptAnalyzer {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey)
        .apply { if (baseUrl != null) baseUrl(baseUrl) }
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    override fun analyze(bytes: ByteArray, contentType: String, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion {
        val data = Base64.getEncoder().encodeToString(bytes)
        val file = when (contentType) {
            "application/pdf" -> BetaContentBlockParam.ofDocument(BetaBase64PdfSource.builder().data(data).build())
            in IMAGE_TYPES -> BetaContentBlockParam.ofImage(
                BetaBase64ImageSource.builder().data(data).mediaType(BetaBase64ImageSource.MediaType.of(contentType)).build(),
            )
            else -> throw IllegalArgumentException("AIで読み取れるのは JPEG・PNG・GIF・WebP・PDF です")
        }
        val accountList = accounts.joinToString("\n") { "${it.code}: ${it.name}" }
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            .system(SYSTEM_PROMPT)
            .addUserMessageOfContentBlockParams(
                listOf(
                    file,
                    BetaContentBlockParam.ofText(
                        "今日は $today です。\n経費の勘定科目は次から選んでください（コード: 名前）。\n$accountList",
                    ),
                ),
            )
            .outputConfig(
                BetaOutputConfig.builder()
                    .effort(BetaOutputConfig.Effort.MEDIUM)
                    .format(BetaJsonOutputFormat.builder().schema(schema()).build())
                    .build(),
            )
            // 安全分類で断られたときは別モデルで自動的にやり直す
            .fallbacksDefault()
            .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
            .build()

        val response = try {
            client.beta().messages().create(params)
        } catch (e: AnthropicServiceException) {
            throw AiFailedException("AIの呼び出しに失敗しました（${e.statusCode()}）", e)
        } catch (e: AnthropicIoException) {
            throw AiFailedException("AIに接続できませんでした", e)
        }
        when (response.stopReason().orElse(null)) {
            BetaStopReason.REFUSAL -> throw AiFailedException("AIがこの画像の読み取りを断りました")
            BetaStopReason.MAX_TOKENS -> throw AiFailedException("AIの応答が途中で切れました")
            else -> {}
        }
        val text = response.content().firstNotNullOfOrNull { it.text().orElse(null)?.text() }
            ?: throw AiFailedException("AIの応答に結果がありませんでした")
        val raw = try {
            json.decodeFromString<RawReceipt>(text)
        } catch (e: Exception) {
            throw AiFailedException("AIの応答を読み取れませんでした", e)
        }
        return ReceiptSuggestionNormalizer.normalize(raw, accounts, today)
    }

    private fun schema(): BetaJsonOutputFormat.Schema {
        fun nullable(type: String, description: String) = mapOf("type" to listOf(type, "null"), "description" to description)
        val properties = linkedMapOf(
            "is_receipt" to mapOf("type" to "boolean", "description" to "レシート・領収書・請求書の画像なら true"),
            "transaction_date" to nullable("string", "取引日 YYYY-MM-DD。和暦は西暦に直す。読めなければ null"),
            "total_amount" to nullable("integer", "支払総額（税込、円）"),
            "partner" to nullable("string", "発行した店・会社の名前"),
            "invoice_registration_number" to nullable("string", "適格請求書発行事業者の登録番号（T+13桁）。記載がなければ null"),
            "amount_10_percent" to nullable("integer", "標準税率10%対象の税込金額。記載がなければ null"),
            "amount_8_percent" to nullable("integer", "軽減税率8%対象の税込金額。記載がなければ null"),
            "account_code" to nullable("string", "最も当てはまる経費の勘定科目コード（一覧から選ぶ）"),
            "description" to nullable("string", "摘要。何を買ったかを20字程度で"),
        )
        return BetaJsonOutputFormat.Schema.builder()
            .putAdditionalProperty("type", JsonValue.from("object"))
            .putAdditionalProperty("properties", JsonValue.from(properties))
            .putAdditionalProperty("required", JsonValue.from(properties.keys.toList()))
            .putAdditionalProperty("additionalProperties", JsonValue.from(false))
            .build()
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/gif", "image/webp")
        private const val SYSTEM_PROMPT =
            "あなたは日本の個人事業主の経理を手伝います。渡されたレシート・領収書・請求書から、帳簿に入れる項目を読み取ってください。" +
                "画像に書かれていることだけを使い、読めない・書かれていない項目は推測せず null にしてください。" +
                "金額は円の整数で、カンマや円記号は付けません。" +
                "勘定科目は品目と店の種類から、渡された一覧で最も当てはまるものを選んでください（飲食店での打合せは会議費、交通機関は旅費交通費など）。"
    }
}

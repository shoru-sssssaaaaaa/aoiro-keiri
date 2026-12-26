package jp.aoiro.keiri.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaBase64PdfSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import java.util.Base64

/** Claude API に画像・PDF・テキストを渡し、JSON スキーマどおりの応答（JSON 文字列）を受け取る */
class ClaudeStructured(apiKey: String, val model: String, baseUrl: String? = null) {
    internal val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey)
        .apply { if (baseUrl != null) baseUrl(baseUrl) }
        .build()

    fun call(system: String, content: List<BetaContentBlockParam>, schema: BetaJsonOutputFormat.Schema, what: String): String {
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            .system(system)
            .addUserMessageOfContentBlockParams(content)
            .outputConfig(
                BetaOutputConfig.builder()
                    .effort(BetaOutputConfig.Effort.MEDIUM)
                    .format(BetaJsonOutputFormat.builder().schema(schema).build())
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
            BetaStopReason.REFUSAL -> throw AiFailedException("AIが${what}の読み取りを断りました")
            BetaStopReason.MAX_TOKENS -> throw AiFailedException("AIの応答が途中で切れました")
            else -> {}
        }
        return response.content().firstNotNullOfOrNull { it.text().orElse(null)?.text() }
            ?: throw AiFailedException("AIの応答に結果がありませんでした")
    }

    companion object {
        val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/gif", "image/webp")

        /** 画像・PDF をメッセージの部品にする。それ以外は null */
        fun fileBlock(bytes: ByteArray, contentType: String): BetaContentBlockParam? {
            val data = Base64.getEncoder().encodeToString(bytes)
            return when (contentType) {
                "application/pdf" -> BetaContentBlockParam.ofDocument(BetaBase64PdfSource.builder().data(data).build())
                in IMAGE_TYPES -> BetaContentBlockParam.ofImage(
                    BetaBase64ImageSource.builder().data(data).mediaType(BetaBase64ImageSource.MediaType.of(contentType)).build(),
                )
                else -> null
            }
        }

        fun nullable(type: String, description: String) = mapOf("type" to listOf(type, "null"), "description" to description)

        fun objectSchema(properties: Map<String, Any>): Map<String, Any> = mapOf(
            "type" to "object",
            "properties" to properties,
            "required" to properties.keys.toList(),
            "additionalProperties" to false,
        )

        fun schema(properties: Map<String, Any>): BetaJsonOutputFormat.Schema {
            val builder = BetaJsonOutputFormat.Schema.builder()
            objectSchema(properties).forEach { (k, v) -> builder.putAdditionalProperty(k, JsonValue.from(v)) }
            return builder.build()
        }
    }
}

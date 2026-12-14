package jp.aoiro.keiri.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 擬似サーバーで、送るリクエストの形と応答の読み取りを確かめる（実際の API は呼ばない） */
class ClaudeReceiptAnalyzerTest {
    private lateinit var server: HttpServer
    private var requestBody = ""
    private var responseBody = ""

    @BeforeTest
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requestBody = ex.requestBody.readBytes().decodeToString()
            val bytes = responseBody.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterTest
    fun stop() = server.stop(0)

    private fun analyzer() = ClaudeReceiptAnalyzer("test-key", baseUrl = "http://127.0.0.1:${server.address.port}")

    private fun message(stopReason: String, text: String) = """
        {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
         "content":[{"type":"text","text":${Json.encodeToString(String.serializer(), text)}}],
         "stop_reason":"$stopReason","stop_sequence":null,
         "usage":{"input_tokens":10,"output_tokens":10}}
    """.trimIndent()

    @Test
    fun sendsImageWithSchemaAndParsesResult() {
        responseBody = message(
            "end_turn",
            """{"is_receipt":true,"transaction_date":"2026-11-18","total_amount":2420,"partner":"カフェ・ミナト",
               "invoice_registration_number":"T1234567890123","amount_10_percent":2420,"amount_8_percent":null,
               "account_code":"521","description":"打合せ飲食"}""",
        )
        val result = analyzer().analyze(
            byteArrayOf(1, 2, 3), "image/jpeg", listOf(AccountChoice("521", "会議費")), LocalDate.of(2026, 12, 14),
        )
        assertEquals(2420, result.totalAmount)
        assertEquals("521", result.accountCode)

        val req = Json.parseToJsonElement(requestBody).jsonObject
        assertEquals("claude-opus-5-5", req.getValue("model").jsonPrimitive.content)
        assertEquals("json_schema", req.getValue("output_config").jsonObject.getValue("format").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("default", req.getValue("fallbacks").jsonPrimitive.content)
        val content = req.getValue("messages").jsonArray[0].jsonObject.getValue("content").jsonArray
        assertEquals("image", content[0].jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun refusalBecomesError() {
        responseBody = message("refusal", "")
        assertFailsWith<AiFailedException> {
            analyzer().analyze(byteArrayOf(1), "image/png", emptyList(), LocalDate.of(2026, 12, 14))
        }
    }
}

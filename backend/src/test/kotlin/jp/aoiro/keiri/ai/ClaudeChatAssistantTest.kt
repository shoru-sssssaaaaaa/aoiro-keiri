package jp.aoiro.keiri.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.time.LocalDate
import kotlin.test.*

/** 擬似サーバーで、マニュアルを読む往復と、答えの組み立てを確かめる（実際の API は呼ばない） */
class ClaudeChatAssistantTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<JsonObject>()
    private val responses = ArrayDeque<Pair<Int, String>>()

    @BeforeTest
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += Json.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).jsonObject
            val (status, body) = responses.removeFirst()
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", if (status == 200) "text/event-stream" else "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterTest
    fun stop() = server.stop(0)

    private val manual = Manual(
        listOf(
            ManualChapter("income", "売上", "前書き", listOf(ManualSection("invoice-create", "請求書を作る", "「請求書」を押します"), ManualSection("other", "ほか", "別の本文"))),
        ),
    )

    private fun ask(vararg messages: ChatMessage = arrayOf(ChatMessage(ChatRole.USER, "請求書は？")), screen: String? = null): List<ChatEvent> {
        val events = mutableListOf<ChatEvent>()
        ClaudeChatAssistant(ClaudeStructured("test-key", "claude-opus-5-5", "http://127.0.0.1:${server.address.port}"), manual)
            .answer(ChatRequest(messages.toList(), screen), LocalDate.of(2026, 12, 26)) { events += it }
        return events
    }

    private fun event(json: JsonObject) = "event: ${json.getValue("type").jsonPrimitive.content}\ndata: $json\n\n"

    /** text / tool_use / server_tool_use などの部品から、ストリームの応答を作る */
    private fun reply(stopReason: String, vararg blocks: JsonObject) {
        val sb = StringBuilder()
        sb.append(event(Json.parseToJsonElement("""{"type":"message_start","message":{"id":"m","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}}}""").jsonObject))
        blocks.forEachIndexed { i, b ->
            val isText = b["type"] == JsonPrimitive("text")
            val isTool = b["type"] == JsonPrimitive("tool_use")
            val start = JsonObject(b.filterKeys { it != "citations" } + if (isText) mapOf("text" to JsonPrimitive("")) else if (isTool) mapOf("input" to JsonObject(emptyMap())) else emptyMap())
            sb.append(event(buildJsonObject { put("type", "content_block_start"); put("index", i); put("content_block", start) }))
            fun delta(d: JsonObject) = sb.append(event(buildJsonObject { put("type", "content_block_delta"); put("index", i); put("delta", d) }))
            if (isText) {
                delta(buildJsonObject { put("type", "text_delta"); put("text", b.getValue("text")) })
                b["citations"]?.jsonArray?.forEach { c -> delta(buildJsonObject { put("type", "citations_delta"); put("citation", c) }) }
            }
            if (isTool) delta(buildJsonObject { put("type", "input_json_delta"); put("partial_json", b.getValue("input").toString()) })
            sb.append(event(buildJsonObject { put("type", "content_block_stop"); put("index", i) }))
        }
        sb.append(event(Json.parseToJsonElement("""{"type":"message_delta","delta":{"stop_reason":"$stopReason","stop_sequence":null},"usage":{"output_tokens":5}}""").jsonObject))
        sb.append(event(buildJsonObject { put("type", "message_stop") }))
        responses += 200 to sb.toString()
    }

    private fun text(s: String, vararg urls: String) = buildJsonObject {
        put("type", "text"); put("text", s)
        if (urls.isNotEmpty()) putJsonArray("citations") {
            urls.forEach { addJsonObject { put("type", "web_search_result_location"); put("url", it); put("title", "題 $it"); put("encrypted_index", "x"); put("cited_text", "引用") } }
        }
    }

    private fun read(vararg ids: String) = buildJsonObject {
        put("type", "tool_use"); put("id", "tu_1"); put("name", "read_manual")
        putJsonObject("input") { putJsonArray("ids") { ids.forEach { add(it) } } }
    }

    private fun JsonObject.messages() = getValue("messages").jsonArray.map { it.jsonObject }

    @Test
    fun readsManualThenAnswersWithLinks() {
        reply("tool_use", text("調べます"), read("invoice-create", "nothing"))
        reply("end_turn", text("[請求書を作る](#invoice-create)を見てください。[ない](#nothing)"))
        val events = ask(screen = "ホーム")

        val done = events.last() as ChatEvent.Done
        assertEquals("[請求書を作る](#invoice-create)を見てください。ない", done.text)
        assertEquals(listOf(ManualRef("invoice-create", "請求書を作る", "売上")), done.manual)
        assertTrue(done.web.isEmpty())
        // 道具を使う前の前置きは消す
        assertTrue(events.indexOf(ChatEvent.Clear) in 1 until events.lastIndex)
        assertTrue(ChatEvent.Status("マニュアルを調べています…") in events)

        val first = requests[0]
        assertEquals("claude-opus-5-5", first.getValue("model").jsonPrimitive.content)
        assertEquals("default", first.getValue("fallbacks").jsonPrimitive.content)
        assertEquals(listOf("read_manual", "web_search"), first.getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        assertContains(first.getValue("system").toString(), "invoice-create: 請求書を作る")
        // もくじだけを渡し、本文は頼まれたときに渡す
        assertFalse("「請求書」を押します" in first.getValue("system").toString())
        assertContains(first.messages().single().toString(), "いま開いている画面: ホーム")
        val result = requests[1].messages().last().getValue("content").jsonArray.single().jsonObject
        assertEquals("tu_1", result.getValue("tool_use_id").jsonPrimitive.content)
        assertContains(result.toString(), "「請求書」を押します")
        assertContains(result.toString(), "次の id はありません: nothing")
        assertFalse("別の本文" in result.toString())
    }

    @Test
    fun listsOnlySectionsThatWereRead() {
        reply("tool_use", read("other"))
        reply("end_turn", text("[ほか](#other)と[請求書](#invoice-create)"))
        val done = ask().last() as ChatEvent.Done
        assertEquals("[ほか](#other)と[請求書](#invoice-create)", done.text)
        assertEquals(listOf("other"), done.manual.map { it.id })
        // 章を読んだら、その中の節も読んだことになる
        reply("tool_use", read("income"))
        reply("end_turn", text("[請求書](#invoice-create)"))
        assertEquals(listOf("invoice-create"), (ask().last() as ChatEvent.Done).manual.map { it.id })
    }

    @Test
    fun numbersWebSourcesAcrossPausedTurn() {
        reply("pause_turn", text("一", "https://a.example/"))
        reply("end_turn", text("二", "https://b.example/", "https://a.example/"), text("三", "javascript:alert(1)"))
        val done = ask().last() as ChatEvent.Done
        assertEquals("一[※1](<https://a.example/>)二[※2](<https://b.example/>)[※1](<https://a.example/>)三", done.text)
        assertEquals(listOf("https://a.example/", "https://b.example/"), done.web.map { it.url })
        assertEquals("assistant", requests[1].messages().last().getValue("role").jsonPrimitive.content)
    }

    @Test
    fun answersWithoutWebSearchWhenDisabledInConsole() {
        responses += 400 to """{"type":"error","error":{"type":"invalid_request_error","message":"Web search is not enabled for this organization."}}"""
        reply("end_turn", text("答え"))
        assertEquals("答え", (ask().last() as ChatEvent.Done).text)
        assertEquals(1, requests[1].getValue("tools").jsonArray.size)
        assertContains(requests[1].getValue("system").toString(), "いまはインターネットで調べられない")
    }

    @Test
    fun otherErrorsAndRefusalAreReported() {
        responses += 400 to """{"type":"error","error":{"type":"invalid_request_error","message":"bad"}}"""
        assertFailsWith<AiFailedException> { ask() }
        assertEquals(1, requests.size)
        reply("refusal")
        assertFailsWith<AiFailedException> { ask() }
        reply("end_turn")
        assertFailsWith<AiFailedException> { ask() }
    }

    @Test
    fun bundledManualHasLinkTargets() {
        val m = Manual.load()
        assertNotNull(m.ref("invoice-create"))
        assertNotNull(m.ref("term-仕訳"))
        assertContains(m.read("tax")!!, "id: tax-consumption")
        assertNull(m.read("nothing"))
    }

    @Test
    fun trimsLongConversationAndChecksShape() {
        val q = ChatMessage(ChatRole.USER, "質問")
        val a = ChatMessage(ChatRole.ASSISTANT, "あ".repeat(10_000))
        val kept = ChatLimits.check(ChatRequest(listOf(q, a, q, a, q, a, q))).messages
        assertEquals(listOf(q, a, q, a, q), kept)
        // 長すぎる答えが会話にあっても、次の質問は断らない
        val long = ChatLimits.check(ChatRequest(listOf(q, a.copy(text = "あ".repeat(25_000)), q))).messages
        assertEquals(3, long.size)
        assertTrue(long[1].text.length < 20_100)
        assertFailsWith<IllegalArgumentException> { ChatLimits.check(ChatRequest(listOf(q, a))) }
        assertFailsWith<IllegalArgumentException> { ChatLimits.check(ChatRequest(listOf(q, q))) }
        assertFailsWith<IllegalArgumentException> { ChatLimits.check(ChatRequest(emptyList())) }
        assertFailsWith<IllegalArgumentException> { ChatLimits.check(ChatRequest(listOf(ChatMessage(ChatRole.USER, "あ".repeat(2001))))) }
    }
}

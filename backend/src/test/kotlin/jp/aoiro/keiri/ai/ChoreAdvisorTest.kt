package jp.aoiro.keiri.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ChoreAdvisorTest {
    @Test
    fun keepsUsableProposalsOnly() {
        val raw = RawChoreAdvice(
            listOf(
                RawChoreProposal(" 定期便に\n切り替える ", "注文がいらなくなります", listOf("申し込む", " ", "a", "b", "c", "d"), true),
                RawChoreProposal("定期便に 切り替える", "重複"),
                RawChoreProposal(null, "名前なし"),
                RawChoreProposal("効き目なし", ""),
                RawChoreProposal("2つ目", "x"), RawChoreProposal("3つ目", "x"), RawChoreProposal("4つ目", "x"),
            ),
        )
        val result = ChoreAdviceNormalizer.normalize(raw)
        assertEquals(listOf("定期便に 切り替える", "2つ目", "3つ目"), result.map { it.title })
        assertEquals(listOf("申し込む", "a", "b", "c"), result[0].steps)
        assertTrue(result[0].needsApproval)
    }

    @Test
    fun asksForMoreWhenThereIsNoProposal() {
        val e = assertFailsWith<IllegalArgumentException> { ChoreAdviceNormalizer.normalize(RawChoreAdvice(question = "何の作業か書いてください")) }
        assertEquals("何の作業か書いてください", e.message)
        assertFailsWith<AiFailedException> { ChoreAdviceNormalizer.normalize(RawChoreAdvice()) }
    }

    /** 擬似サーバーで、送る文と応答の読み取りを確かめる（実際の API は呼ばない） */
    @Test
    fun sendsTheChoreAndParsesResult() {
        var requestBody = ""
        val text = """{"proposals":[{"title":"まとめて買う","benefit":"回数が減ります","steps":["数を決める"],"needs_approval":false}],"question":null}"""
        val response = """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
            "content":[{"type":"text","text":${Json.encodeToString(String.serializer(), text)}}],
            "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":10}}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requestBody = ex.requestBody.readBytes().decodeToString()
            val bytes = response.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val advisor = ClaudeChoreAdvisor(ClaudeStructured("k", "claude-opus-5-5", "http://127.0.0.1:${server.address.port}"))
            assertEquals(listOf(ChoreProposal("まとめて買う", "回数が減ります", listOf("数を決める"))), advisor.propose("インクの注文", listOf("定期便にする")))
            assertTrue(requestBody.contains("インクの注文") && requestBody.contains("定期便にする"))
        } finally {
            server.stop(0)
        }
    }
}

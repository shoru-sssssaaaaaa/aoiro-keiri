package jp.aoiro.keiri.ai

import com.sun.net.httpserver.HttpServer
import jp.aoiro.keiri.routes.returnFileType
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PreviousReturnNormalizerTest {
    private val accounts = listOf(AccountChoice("516", "地代家賃"), AccountChoice("503", "水道光熱費"), AccountChoice("505", "通信費"))

    @Test
    fun `地代家賃の内訳から割合を計算する`() {
        val result = PreviousReturnNormalizer.normalize(
            RawPreviousReturn(
                year = 2025,
                rent_items = listOf(
                    RawRentItem("山田不動産", "自宅兼事務所", 1_200_000, 360_000),
                    RawRentItem("〇〇管理組合", "マンション管理費", 240_000, 80_000),
                    // 全額経費（貸事務所など）は按分不要なので提案しない
                    RawRentItem("貸会議室", "事務所", 100_000, 100_000),
                    // 必要経費が賃借料より多いのは読み間違い
                    RawRentItem("変", null, 100, 200),
                ),
            ),
            accounts,
        )
        assertEquals(2025, result.year)
        assertEquals(2, result.proposals.size)
        val home = result.proposals[0]
        assertEquals(30.0, home.businessRatio)
        assertEquals("山田不動産", home.keyword)
        assertEquals("516", home.accountCode)
        assertEquals("自宅兼事務所", home.name)
        assertEquals(33.33, result.proposals[1].businessRatio)
        assertTrue(home.source.contains("1,200,000円"))
    }

    @Test
    fun `割合が1つなら科目全体のルールにする`() {
        val result = PreviousReturnNormalizer.normalize(
            RawPreviousReturn(
                rent_items = listOf(
                    RawRentItem(null, "自宅", 1_200_000, 300_000),
                    RawRentItem(null, "駐車場", 120_000, 30_000),
                ),
            ),
            accounts,
        )
        val p = result.proposals.single()
        assertEquals(null, p.keyword)
        assertEquals(25.0, p.businessRatio)
    }

    @Test
    fun `同じ支払先の行はまとめる`() {
        val result = PreviousReturnNormalizer.normalize(
            RawPreviousReturn(
                rent_items = listOf(
                    RawRentItem("山田不動産", "自宅", 1_000_000, 300_000),
                    RawRentItem("山田不動産", "倉庫", 200_000, 60_000),
                    RawRentItem("管理組合", "管理費", 200_000, 100_000),
                ),
            ),
            accounts,
        )
        assertEquals(listOf("山田不動産" to 30.0, "管理組合" to 50.0), result.proposals.map { it.keyword to it.businessRatio })
        assertTrue(result.notes.any { it.contains("取引先と同じ書き方") })
    }

    @Test
    fun `一覧にない科目と範囲外の割合は入れない`() {
        val result = PreviousReturnNormalizer.normalize(
            RawPreviousReturn(
                allocations = listOf(
                    RawAllocation("電気代", "503", null, 40.0, "特殊事情: 電気代は40%"),
                    RawAllocation("謎", "999", null, 50.0, null),
                    RawAllocation("携帯", "505", "docomo", 150.0, null),
                ),
                expenses = listOf(RawExpense("503", "水道光熱費", 120_000), RawExpense(null, "", 1)),
            ),
            accounts,
        )
        assertEquals(listOf("電気代"), result.proposals.map { it.name })
        assertEquals(40.0, result.proposals[0].businessRatio)
        assertEquals(1, result.expenses.size)
        assertTrue(result.notes.any { it.contains("謎") })
    }

    @Test
    fun `申告書でなければエラー`() {
        assertFailsWith<IllegalArgumentException> {
            PreviousReturnNormalizer.normalize(RawPreviousReturn(is_tax_return = false), accounts)
        }
    }

    @Test
    fun `Shift_JIS のCSVも読める`() {
        assertEquals("地代家賃", ClaudePreviousReturnAnalyzer.decodeText("地代家賃".toByteArray(charset("MS932"))))
        assertEquals("地代家賃", ClaudePreviousReturnAnalyzer.decodeText("﻿地代家賃".toByteArray()))
    }

    @Test
    fun `ファイルの種類は拡張子からも判定する`() {
        assertEquals("text/plain", returnFileType("a.csv", "application/octet-stream"))
        assertEquals("text/plain", returnFileType("r07.xtx", ""))
        assertEquals("application/pdf", returnFileType("kessan.PDF", "application/octet-stream"))
        assertEquals("image/jpeg", returnFileType("p1.JPG", ""))
        assertEquals("application/zip", returnFileType("a.zip", "application/zip"))
    }
}

/** 擬似サーバーで、送るリクエストの形を確かめる（実際の API は呼ばない） */
class ClaudePreviousReturnAnalyzerTest {
    @Test
    fun sendsAllFilesAndParsesResult() {
        var requestBody = ""
        val text = """{"is_tax_return":true,"year":2025,
            "rent_items":[{"payee":"大家","property":"自宅","annual_rent":1000000,"deductible_amount":250000}],
            "allocations":[],"expenses":[]}"""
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
            val analyzer = ClaudePreviousReturnAnalyzer(ClaudeStructured("k", "claude-opus-5-5", "http://127.0.0.1:${server.address.port}"))
            val result = analyzer.analyze(
                listOf(
                    ReturnFile("p1.pdf", "application/pdf", byteArrayOf(1)),
                    ReturnFile("p2.png", "image/png", byteArrayOf(2)),
                    ReturnFile("memo.csv", "text/plain", "管理費,30%".toByteArray()),
                ),
                listOf(AccountChoice("516", "地代家賃")),
            )
            assertEquals(25.0, result.proposals.single().businessRatio)
            val content = Json.parseToJsonElement(requestBody).jsonObject.getValue("messages").jsonArray[0].jsonObject.getValue("content").jsonArray
            assertEquals(listOf("document", "image", "text", "text"), content.map { it.jsonObject.getValue("type").jsonPrimitive.content })
            assertTrue(content[2].jsonObject.getValue("text").jsonPrimitive.content.contains("管理費,30%"))
            val schema = Json.parseToJsonElement(requestBody).jsonObject.getValue("output_config").jsonObject.getValue("format").jsonObject.getValue("schema").jsonObject
            assertEquals("array", schema.getValue("properties").jsonObject.getValue("rent_items").jsonObject.getValue("type").jsonPrimitive.content)
        } finally {
            server.stop(0)
        }
    }
}

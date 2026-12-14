package jp.aoiro.keiri.integration

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import jp.aoiro.keiri.AppConfig
import jp.aoiro.keiri.Services
import jp.aoiro.keiri.ai.AccountChoice
import jp.aoiro.keiri.ai.RawReceipt
import jp.aoiro.keiri.ai.ReceiptAnalyzer
import jp.aoiro.keiri.ai.ReceiptSuggestion
import jp.aoiro.keiri.ai.ReceiptSuggestionNormalizer
import io.ktor.client.request.forms.*
import java.time.LocalDate
import jp.aoiro.keiri.db.Database
import jp.aoiro.keiri.db.LocalFileStorage
import jp.aoiro.keiri.module
import kotlinx.serialization.json.*
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import java.nio.file.Files
import java.util.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * PostgreSQL を使った API の通しテスト。
 * TEST_DB_URL（既定: jdbc:postgresql://localhost:5432/keiri_test）のデータベースを毎回作り直す。
 */
class ApiIntegrationTest {
    private val url = System.getenv("TEST_DB_URL") ?: "jdbc:postgresql://localhost:5432/keiri_test"
    private val user = System.getenv("TEST_DB_USER") ?: "keiri"
    private val password = System.getenv("TEST_DB_PASSWORD") ?: "keiri"
    private val auth = "Basic " + Base64.getEncoder().encodeToString("u:p".toByteArray())

    @BeforeTest
    fun resetDatabase() {
        Flyway.configure().dataSource(url, user, password).cleanDisabled(false).load().clean()
    }

    private fun app(analyzer: ReceiptAnalyzer? = null, block: suspend ApplicationTestBuilder.() -> Unit) {
        val db = Database.connect(url, user, password)
        try {
            testApplication {
                application { module(Services(db, LocalFileStorage(Files.createTempDirectory("receipts")), analyzer), AppConfig("u", "p")) }
                block()
            }
        } finally {
            (db.dataSource as HikariDataSource).close()
        }
    }

    private suspend fun ApplicationTestBuilder.get(path: String): JsonElement {
        val res = client.get(path) { header(HttpHeaders.Authorization, auth) }
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
        return Json.parseToJsonElement(res.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, body: String, expected: HttpStatusCode): JsonElement? {
        val res = client.request(path) {
            this.method = method
            header(HttpHeaders.Authorization, auth)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(expected, res.status, res.bodyAsText())
        return res.bodyAsText().takeIf { it.isNotBlank() }?.let(Json::parseToJsonElement)
    }

    private val JsonElement.obj get() = jsonObject
    private fun JsonElement.long(key: String) = jsonObject.getValue(key).jsonPrimitive.long

    /** 認証がないと 401 */
    @Test
    fun requiresAuthentication() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/accounts").status)
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
    }

    /** 1年分の記帳から決算書まで、貸借が一致し繰越も正しい */
    @Test
    fun fullYearToBlueReturnBalances() = app {
        val accounts = get("/api/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val sales = accounts.getValue("401")
        val rent = accounts.getValue("516")
        val owner = accounts.getValue("290")
        val equipment = accounts.getValue("110")
        // 税区分は損益側の行にだけ付ける
        fun entry(date: String, d: Int, c: Int, amount: Long, debitTax: String = "OUT", creditTax: String = "OUT") =
            """{"entryDate":"$date","lines":[{"side":"D","accountId":$d,"amount":$amount,"taxCode":"$debitTax"},{"side":"C","accountId":$c,"amount":$amount,"taxCode":"$creditTax"}]}"""

        send(HttpMethod.Put, "/api/opening/2026", """{"balances":[{"accountId":$bank,"amount":1000000}]}""", HttpStatusCode.OK)
        send(HttpMethod.Post, "/api/journal-entries", entry("2026-03-31", bank, sales, 5_500_000, creditTax = "SALES10"), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/journal-entries", entry("2026-04-01", rent, owner, 1_200_000, debitTax = "PURCH10"), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/journal-entries", entry("2026-07-01", equipment, bank, 400_000), HttpStatusCode.Created)
        // 貸借不一致は 400
        send(HttpMethod.Post, "/api/journal-entries",
            """{"entryDate":"2026-04-01","lines":[{"side":"D","accountId":$rent,"amount":100},{"side":"C","accountId":$owner,"amount":90}]}""",
            HttpStatusCode.BadRequest)

        send(HttpMethod.Post, "/api/fixed-assets",
            """{"name":"PC","accountId":$equipment,"acquiredOn":"2026-07-01","serviceStart":"2026-07-01","cost":400000,"usefulLife":4,"businessRatio":80}""",
            HttpStatusCode.Created)
        send(HttpMethod.Put, "/api/accounts/$rent/business-ratio", """{"businessRatio":30}""", HttpStatusCode.NoContent)
        send(HttpMethod.Post, "/api/closing/2026/depreciation", "", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/closing/2026/household", "", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/closing/2026/household", "", HttpStatusCode.Conflict)

        val statement = get("/api/reports/blue-return?year=2026&deduction=650000")
        // 経費: 家賃 360,000（30%）+ 減価償却 40,000（50,000 × 80%）
        assertEquals(400_000, statement.long("totalExpenses"))
        assertEquals(5_100_000, statement.long("incomeBeforeBlueDeduction"))
        assertEquals(650_000, statement.long("blueDeduction"))
        val bs = statement.obj.getValue("balanceSheet")
        assertEquals(bs.long("totalAssetsOpening"), bs.long("totalLiabilitiesAndCapitalOpening"))
        assertEquals(bs.long("totalAssetsClosing"), bs.long("totalLiabilitiesAndCapitalClosing"))

        val tax = get("/api/reports/consumption-tax?year=2026&method=SPECIAL_20")
        assertEquals(100_000, tax.long("totalPayable"))

        // 翌年への繰越: 元入金 = 1,000,000 + 所得 5,100,000 + 事業主借 1,200,000 − 事業主貸（家賃 840,000 + 償却 10,000）
        val carry = get("/api/opening/2027/carry-forward")
        val saved = send(HttpMethod.Put, "/api/opening/2027", """{"balances":$carry}""", HttpStatusCode.OK)!!
        val capitalLine = saved.obj.getValue("lines").jsonArray.first { it.obj.getValue("accountId").jsonPrimitive.int == accounts.getValue("301") }
        assertEquals(6_450_000, capitalLine.long("amount"))
    }

    /** 明細の取込は二重に登録しない */
    @Test
    fun importSkipsDuplicates() = app {
        val accounts = get("/api/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val rows = """{"rows":[{"entryDate":"2026-12-01","description":"文具","amount":980,"direction":"OUT",
            "sourceAccountId":${accounts.getValue("202")},"counterAccountId":${accounts.getValue("510")},"taxCode":"PURCH10","importKey":"a|1"}]}"""
        assertEquals(1, send(HttpMethod.Post, "/api/import/entries", rows, HttpStatusCode.OK)!!.long("created"))
        val again = send(HttpMethod.Post, "/api/import/entries", rows, HttpStatusCode.OK)!!
        assertEquals(0, again.long("created"))
        assertEquals(1, again.long("skipped"))
    }

    /** AI 読み取り: キー未設定なら 503、設定時は経費科目の一覧を渡して結果を返す */
    @Test
    fun aiReceiptSuggestion() {
        app {
            assertEquals(false, get("/api/ai/status").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            val res = client.submitFormWithBinaryData("/api/ai/receipt-suggestion", formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=r.jpg")
                })
            }) { header(HttpHeaders.Authorization, auth) }
            assertEquals(HttpStatusCode.ServiceUnavailable, res.status)
        }
        var seen: List<AccountChoice> = emptyList()
        val fake = object : ReceiptAnalyzer {
            override val model = "fake"
            override fun analyze(bytes: ByteArray, contentType: String, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion {
                seen = accounts
                return ReceiptSuggestionNormalizer.normalize(
                    RawReceipt(transaction_date = "2026-11-18", total_amount = 2420, partner = "カフェ", account_code = "521"),
                    accounts, today,
                )
            }
        }
        app(fake) {
            assertEquals(true, get("/api/ai/status").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            val res = client.submitFormWithBinaryData("/api/ai/receipt-suggestion", formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=r.jpg")
                })
            }) { header(HttpHeaders.Authorization, auth) }
            assertEquals(HttpStatusCode.OK, res.status)
            val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
            assertEquals(2420, body.getValue("totalAmount").jsonPrimitive.long)
            assertEquals("521", body.getValue("accountCode").jsonPrimitive.content)
            // 減価償却費と収益科目は候補に入れない
            assertEquals(false, seen.any { it.code == "511" || it.code == "401" })
        }
    }
}

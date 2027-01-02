package jp.aoiro.keiri.integration

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import jp.aoiro.keiri.AppConfig
import jp.aoiro.keiri.Services
import jp.aoiro.keiri.ai.*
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
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.cookies.*
import jp.aoiro.keiri.routes.CSRF_HEADER
import jp.aoiro.keiri.routes.CSRF_VALUE
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PostgreSQL を使った API の通しテスト。
 * TEST_DB_URL（既定: jdbc:postgresql://localhost:5432/keiri_test）のデータベースを毎回作り直す。
 */
class ApiIntegrationTest {
    private val url = System.getenv("TEST_DB_URL") ?: "jdbc:postgresql://localhost:5432/keiri_test"
    private val user = System.getenv("TEST_DB_USER") ?: "keiri"
    private val password = System.getenv("TEST_DB_PASSWORD") ?: "keiri"
    /** ログイン済みのクライアント（最初のシステム管理者 admin）。各テストの app { } の中で使う */
    private lateinit var http: HttpClient

    @BeforeTest
    fun resetDatabase() {
        Flyway.configure().dataSource(url, user, password).cleanDisabled(false).load().clean()
    }

    private fun app(
        analyzer: ReceiptAnalyzer? = null,
        returnAnalyzer: PreviousReturnAnalyzer? = null,
        chat: ChatAssistant? = null,
        advisor: ChoreAdvisor? = null,
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) {
        val db = Database.connect(url, user, password)
        try {
            testApplication {
                application { module(Services(db, LocalFileStorage(Files.createTempDirectory("receipts")), analyzer, returnAnalyzer, chat, advisor), AppConfig("admin", "admin-password")) }
                http = login("admin", "admin-password")
                block()
            }
        } finally {
            (db.dataSource as HikariDataSource).close()
        }
    }

    /** Cookie を保持し、画面と同じ CSRF 用ヘッダーを付けるクライアント */
    private fun ApplicationTestBuilder.newClient(): HttpClient = createClient {
        install(HttpCookies)
        defaultRequest { header(CSRF_HEADER, CSRF_VALUE) }
    }

    private suspend fun ApplicationTestBuilder.login(loginId: String, password: String, expected: HttpStatusCode = HttpStatusCode.OK): HttpClient {
        val c = newClient()
        val res = c.post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"loginId":"$loginId","password":"$password"}""")
        }
        assertEquals(expected, res.status, res.bodyAsText())
        return c
    }

    private suspend fun get(path: String, c: HttpClient = http): JsonElement {
        val res = c.get(path)
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
        return Json.parseToJsonElement(res.bodyAsText())
    }

    private suspend fun send(method: HttpMethod, path: String, body: String, expected: HttpStatusCode, c: HttpClient = http): JsonElement? {
        val res = c.request(path) {
            this.method = method
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(expected, res.status, res.bodyAsText())
        return res.bodyAsText().takeIf { it.isNotBlank() }?.let(Json::parseToJsonElement)
    }

    private suspend fun status(path: String, c: HttpClient = http): HttpStatusCode = c.get(path).status

    private val JsonElement.obj get() = jsonObject
    private fun JsonElement.long(key: String) = jsonObject.getValue(key).jsonPrimitive.long

    /** AIチャットは1行1イベントで返り、途中の失敗もイベントで伝わる */
    @Test
    fun chatStreamsEvents() {
        val body = """{"messages":[{"role":"user","text":"請求書は？"}],"screen":"ホーム"}"""
        val path = "/api/companies/1/ai/chat"
        suspend fun lines() = http.post(path) { contentType(ContentType.Application.Json); setBody(body) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }.bodyAsText().trim().lines().map { Json.parseToJsonElement(it).jsonObject }
        fun JsonObject.type() = getValue("type").jsonPrimitive.content
        val answers = object : ChatAssistant {
            override fun answer(request: ChatRequest, today: LocalDate, emit: (ChatEvent) -> Unit) {
                assertEquals("ホーム", request.screen)
                emit(ChatEvent.Delta("答"))
                emit(ChatEvent.Done("答え", emptyList(), emptyList()))
            }
        }
        app(chat = answers) {
            assertEquals(listOf("delta", "done"), lines().map { it.type() })
            assertEquals(true, get("/api/companies/1/ai/status").obj.getValue("chat").jsonPrimitive.boolean)
            send(HttpMethod.Post, path, """{"messages":[]}""", HttpStatusCode.BadRequest)
            assertEquals(HttpStatusCode.Unauthorized, newClient().post(path) { contentType(ContentType.Application.Json); setBody(body) }.status)
        }
        val fails = object : ChatAssistant {
            override fun answer(request: ChatRequest, today: LocalDate, emit: (ChatEvent) -> Unit): Unit = throw AiFailedException("失敗しました")
        }
        app(chat = fails) {
            val e = lines().single()
            assertEquals("error", e.type())
            assertEquals("失敗しました", e.getValue("message").jsonPrimitive.content)
        }
        app { send(HttpMethod.Post, path, body, HttpStatusCode.ServiceUnavailable) }
    }

    /** 認証がないと 401 */
    @Test
    fun requiresAuthentication() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/companies/1/accounts").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/me").status)
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        login("admin", "wrong", HttpStatusCode.Unauthorized)
        login("nobody", "admin-password", HttpStatusCode.Unauthorized)
        // 最初のシステム管理者は既存の会社（id 1）の会社管理者になっている
        val me = get("/api/me").obj
        assertEquals(true, me.getValue("user").obj.getValue("superAdmin").jsonPrimitive.boolean)
        assertEquals("ADMIN", me.getValue("companies").jsonArray.single().obj.getValue("role").jsonPrimitive.content)
        // 画面からのヘッダーがない書き込みは拒否（CSRF 対策）
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/auth/logout").status)
        // ログアウト後は使えない
        send(HttpMethod.Post, "/api/auth/logout", "", HttpStatusCode.NoContent)
        assertEquals(HttpStatusCode.Unauthorized, status("/api/me"))
    }

    /** 会社ごとに帳簿が分かれ、権限（システム管理者・会社管理者・経理担当）ごとにできることが違う */
    @Test
    fun companiesAndRoles() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val supplies = accounts.getValue("510")
        fun entry(memo: String) =
            """{"entryDate":"2026-05-01","description":"$memo","lines":[{"side":"D","accountId":$supplies,"amount":1000,"taxCode":"PURCH10"},{"side":"C","accountId":$bank,"amount":1000}]}"""
        val first = send(HttpMethod.Post, "/api/companies/1/journal-entries", entry("会社1の取引"), HttpStatusCode.Created)!!.long("id")

        // システム管理者が会社を登録し、会社管理者を新しく作って割り当てる
        val company2 = send(HttpMethod.Post, "/api/admin/companies", """{"name":"副業"}""", HttpStatusCode.Created)!!.obj.getValue("id").jsonPrimitive.int
        val c2 = "/api/companies/$company2"
        send(HttpMethod.Post, "$c2/members", """{"loginId":"Boss2","role":"ADMIN","displayName":"管理 太郎","password":"boss-password-1"}""", HttpStatusCode.Created)
        // 名前・パスワードなしで、いないユーザーは追加できない
        send(HttpMethod.Post, "$c2/members", """{"loginId":"ghost","role":"ACCOUNTANT"}""", HttpStatusCode.BadRequest)

        // 会社管理者: 自分の会社だけが見え、経理担当を追加できる
        val boss = login("boss2", "boss-password-1")
        val bossMe = get("/api/me", boss).obj.getValue("companies").jsonArray
        assertEquals(listOf(company2), bossMe.map { it.obj.getValue("id").jsonPrimitive.int })
        assertEquals(HttpStatusCode.Forbidden, status("/api/companies/1/journal-entries?year=2026", boss))
        assertEquals(HttpStatusCode.Forbidden, status("/api/admin/users", boss))
        send(HttpMethod.Post, "$c2/members", """{"loginId":"keiri2","role":"ACCOUNTANT","displayName":"経理 花子","password":"keiri-password-1"}""", HttpStatusCode.Created, boss)
        send(HttpMethod.Put, "$c2/settings", """{"name":"副業（デザイン）","consumptionTaxMethod":"SPECIAL_30"}""", HttpStatusCode.OK, boss)
        // 最後の会社管理者は外せない
        val bossId = get("/api/me", boss).obj.getValue("user").obj.getValue("id").jsonPrimitive.int
        send(HttpMethod.Delete, "$c2/members/$bossId", "", HttpStatusCode.Conflict, boss)
        send(HttpMethod.Put, "$c2/members/$bossId", """{"role":"ACCOUNTANT"}""", HttpStatusCode.Conflict, boss)

        // 経理担当: 記帳はできるが、メンバー管理・会社の設定変更はできない
        val keiri = login("keiri2", "keiri-password-1")
        val second = send(HttpMethod.Post, "$c2/journal-entries", entry("会社2の取引"), HttpStatusCode.Created, keiri)!!.long("id")
        send(HttpMethod.Post, "$c2/closing/2026/household", "", HttpStatusCode.BadRequest, keiri)
        assertEquals(HttpStatusCode.Forbidden, status("$c2/members", keiri))
        send(HttpMethod.Put, "$c2/settings", """{"name":"乗っ取り"}""", HttpStatusCode.Forbidden, keiri)
        send(HttpMethod.Post, "$c2/members", """{"loginId":"admin","role":"ADMIN"}""", HttpStatusCode.Forbidden, keiri)
        assertEquals("副業（デザイン）", get("$c2/settings", keiri).obj.getValue("name").jsonPrimitive.content)

        // 帳簿は会社ごとに分かれる。他の会社の仕訳は ID を指定しても見えない
        assertEquals(listOf(second), get("$c2/journal-entries?year=2026", keiri).jsonArray.map { it.long("id") })
        assertEquals(listOf(first), get("/api/companies/1/journal-entries?year=2026").jsonArray.map { it.long("id") })
        assertEquals(HttpStatusCode.NotFound, status("$c2/journal-entries/$first", keiri))
        assertEquals(true, get("$c2/journal-entries/$first/history", keiri).jsonArray.isEmpty())
        send(HttpMethod.Delete, "$c2/journal-entries/$first?version=1", "", HttpStatusCode.Conflict, keiri)
        assertEquals(1_000, get("$c2/reports/profit-and-loss?year=2026", keiri).long("totalExpenses"))
        // 消費税の計算方法は会社ごと
        assertEquals("SPECIAL_30", get("$c2/reports/consumption-tax?year=2026", keiri).obj.getValue("method").jsonPrimitive.content)

        // 証憑も会社ごと。他の会社の仕訳にはひも付けられない
        val upload = keiri.submitFormWithBinaryData("$c2/receipts", formData {
            append("file", byteArrayOf(1, 2, 3), Headers.build {
                append(HttpHeaders.ContentType, "image/jpeg")
                append(HttpHeaders.ContentDisposition, "filename=r.jpg")
            })
        })
        assertEquals(HttpStatusCode.Created, upload.status, upload.bodyAsText())
        val receiptId = Json.parseToJsonElement(upload.bodyAsText()).long("id")
        send(HttpMethod.Put, "$c2/receipts/$receiptId/entry", """{"entryId":$first}""", HttpStatusCode.NotFound, keiri)
        send(HttpMethod.Put, "$c2/receipts/$receiptId/entry", """{"entryId":$second}""", HttpStatusCode.NoContent, keiri)
        assertEquals(HttpStatusCode.NotFound, status("/api/companies/1/receipts/$receiptId/file"))
        assertEquals(true, get("/api/companies/1/receipts").jsonArray.isEmpty())

        // 会社管理者は、ほかの会社の人（自分と同じ会社にいない人）を加えられない
        send(HttpMethod.Post, "$c2/members", """{"loginId":"admin","role":"ACCOUNTANT"}""", HttpStatusCode.BadRequest, boss)
        // システム管理者は、経理担当として加えられていても会社管理者として扱う
        val adminId = get("/api/me").obj.getValue("user").obj.getValue("id").jsonPrimitive.int
        send(HttpMethod.Post, "$c2/members", """{"loginId":"admin","role":"ACCOUNTANT"}""", HttpStatusCode.Created)
        assertEquals(3, get("$c2/members").jsonArray.size)
        assertEquals("ADMIN", get("/api/me").obj.getValue("companies").jsonArray.first { it.obj.getValue("id").jsonPrimitive.int == company2 }.obj.getValue("role").jsonPrimitive.content)
        send(HttpMethod.Delete, "$c2/members/$adminId", "", HttpStatusCode.NoContent, boss)
        // 唯一の会社管理者は無効にできない
        send(HttpMethod.Put, "/api/admin/users/$bossId", """{"active":false}""", HttpStatusCode.Conflict)
        // 無効にしたユーザーはすぐに使えなくなる
        val keiriId = get("/api/admin/users").jsonArray.first { it.obj.getValue("loginId").jsonPrimitive.content == "keiri2" }.obj.getValue("id").jsonPrimitive.int
        send(HttpMethod.Put, "/api/admin/users/$keiriId", """{"active":false}""", HttpStatusCode.OK)
        assertEquals(HttpStatusCode.Unauthorized, status("/api/me", keiri))
        login("keiri2", "keiri-password-1", HttpStatusCode.Unauthorized)
        // 最後のシステム管理者は外せない
        val myId = get("/api/me").obj.getValue("user").obj.getValue("id").jsonPrimitive.int
        send(HttpMethod.Put, "/api/admin/users/$myId", """{"superAdmin":false}""", HttpStatusCode.Conflict)

        // パスワード変更: 今のパスワードが必要。変えると他の端末はログアウト
        val bossOther = login("boss2", "boss-password-1")
        send(HttpMethod.Put, "/api/me/password", """{"currentPassword":"x","newPassword":"new-password-123"}""", HttpStatusCode.BadRequest, boss)
        send(HttpMethod.Put, "/api/me/password", """{"currentPassword":"boss-password-1","newPassword":"short"}""", HttpStatusCode.BadRequest, boss)
        send(HttpMethod.Put, "/api/me/password", """{"currentPassword":"boss-password-1","newPassword":"new-password-123"}""", HttpStatusCode.NoContent, boss)
        assertEquals(HttpStatusCode.OK, status("/api/me", boss))
        assertEquals(HttpStatusCode.Unauthorized, status("/api/me", bossOther))
        login("boss2", "new-password-123")
    }

    /** 1年分の記帳から決算書まで、貸借が一致し繰越も正しい */
    @Test
    fun fullYearToBlueReturnBalances() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val sales = accounts.getValue("401")
        val rent = accounts.getValue("516")
        val owner = accounts.getValue("290")
        val equipment = accounts.getValue("110")
        // 税区分は損益側の行にだけ付ける
        fun entry(date: String, d: Int, c: Int, amount: Long, debitTax: String = "OUT", creditTax: String = "OUT") =
            """{"entryDate":"$date","lines":[{"side":"D","accountId":$d,"amount":$amount,"taxCode":"$debitTax"},{"side":"C","accountId":$c,"amount":$amount,"taxCode":"$creditTax"}]}"""

        send(HttpMethod.Put, "/api/companies/1/opening/2026", """{"balances":[{"accountId":$bank,"amount":1000000}]}""", HttpStatusCode.OK)
        send(HttpMethod.Post, "/api/companies/1/journal-entries", entry("2026-03-31", bank, sales, 5_500_000, creditTax = "SALES10"), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/journal-entries", entry("2026-04-01", rent, owner, 1_200_000, debitTax = "PURCH10"), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/journal-entries", entry("2026-07-01", equipment, bank, 400_000), HttpStatusCode.Created)
        // 貸借不一致は 400
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-04-01","lines":[{"side":"D","accountId":$rent,"amount":100},{"side":"C","accountId":$owner,"amount":90}]}""",
            HttpStatusCode.BadRequest)

        send(HttpMethod.Post, "/api/companies/1/fixed-assets",
            """{"name":"PC","accountId":$equipment,"acquiredOn":"2026-07-01","serviceStart":"2026-07-01","cost":400000,"usefulLife":4,"businessRatio":80}""",
            HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"自宅兼事務所の家賃","accountId":$rent,"businessRatio":30,"basis":"AREA","basisBusiness":15,"basisTotal":50}""", HttpStatusCode.Created)
        // 同じ科目全体のルールは2つ作れない
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"重複","accountId":$rent,"businessRatio":50}""", HttpStatusCode.Conflict)
        // 経費以外の科目には作れない
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"預金","accountId":$bank,"businessRatio":50}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Post, "/api/companies/1/closing/2026/depreciation", "", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/closing/2026/household", "", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/closing/2026/household", "", HttpStatusCode.Conflict)

        val statement = get("/api/companies/1/reports/blue-return?year=2026&deduction=650000")
        // 経費: 家賃 360,000（30%）+ 減価償却 40,000（50,000 × 80%）
        assertEquals(400_000, statement.long("totalExpenses"))
        assertEquals(5_100_000, statement.long("incomeBeforeBlueDeduction"))
        assertEquals(650_000, statement.long("blueDeduction"))
        val bs = statement.obj.getValue("balanceSheet")
        assertEquals(bs.long("totalAssetsOpening"), bs.long("totalLiabilitiesAndCapitalOpening"))
        assertEquals(bs.long("totalAssetsClosing"), bs.long("totalLiabilitiesAndCapitalClosing"))

        val tax = get("/api/companies/1/reports/consumption-tax?year=2026&method=SPECIAL_20")
        assertEquals(100_000, tax.long("totalPayable"))

        // 翌年への繰越: 元入金 = 1,000,000 + 所得 5,100,000 + 事業主借 1,200,000 − 事業主貸（家賃 840,000 + 償却 10,000）
        val carry = get("/api/companies/1/opening/2027/carry-forward")
        val saved = send(HttpMethod.Put, "/api/companies/1/opening/2027", """{"balances":$carry}""", HttpStatusCode.OK)!!
        val capitalLine = saved.obj.getValue("lines").jsonArray.first { it.obj.getValue("accountId").jsonPrimitive.int == accounts.getValue("301") }
        assertEquals(6_450_000, capitalLine.long("amount"))
    }

    /** 毎月の支払いの登録もれ: 記帳した月・なしにした月・抜けた月が分かる */
    @Test
    fun monthlyPayments() = app {
        val base = "/api/companies/1/monthly-payments"
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val (net, owner, sales) = listOf("505", "290", "401").map(accounts::getValue)
        suspend fun pay(date: String, partner: String, amount: Long = 6600) = send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"$date","partner":"$partner","partnerInvoiceNo":"T1234567890123","lines":[{"side":"D","accountId":$net,"amount":$amount,"taxCode":"PURCH10"},{"side":"C","accountId":$owner,"amount":$amount}]}""",
            HttpStatusCode.Created)!!.long("id")
        for (m in listOf("08", "09", "10")) pay("2026-$m-15", "そらモバイル")
        val december = pay("2026-12-15", "そらモバイル")

        val suggestion = get("$base?year=2026").obj.getValue("suggestions").jsonArray.single().obj
        assertEquals("そらモバイル", suggestion.getValue("keyword").jsonPrimitive.content)
        assertEquals("2026-08", suggestion.getValue("startMonth").jsonPrimitive.content)

        fun input(name: String, keyword: String?, start: String = "2026-08", account: Int = net) =
            """{"name":"$name","accountId":$account,"keyword":${keyword?.let { "\"$it\"" }},"dueDay":15,"startMonth":"$start"}"""
        val id = send(HttpMethod.Post, base, input("スマホ代", "そらモバイル"), HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Post, base, input("重複", "そらモバイル"), HttpStatusCode.Conflict)
        // 全角・半角がちがうだけのキーワードも同じとみなす
        send(HttpMethod.Post, base, input("重複", "そらﾓﾊﾞｲﾙ"), HttpStatusCode.Conflict)
        send(HttpMethod.Post, base, input("売上", null, account = sales), HttpStatusCode.BadRequest)
        send(HttpMethod.Post, base, input("月がおかしい", "x", start = "2026-13"), HttpStatusCode.BadRequest)

        suspend fun payment(year: Int = 2026) = get("$base?year=$year").obj.getValue("payments").jsonArray.single().obj
        suspend fun paidMonths() = payment().getValue("months").jsonArray.filter { it.obj.getValue("entries").jsonArray.isNotEmpty() }.map { it.obj.getValue("month").jsonPrimitive.content }
        assertEquals(listOf("2026-08", "2026-09", "2026-10", "2026-12"), paidMonths())
        assertEquals(true, get("$base?year=2026").obj.getValue("suggestions").jsonArray.isEmpty())
        val last = payment().getValue("last").obj
        assertEquals(6600, last.long("fixedAmount"))
        assertEquals("290", last.getValue("paymentCode").jsonPrimitive.content)
        assertEquals("PURCH10", last.getValue("taxCode").jsonPrimitive.content)
        // 前の年の記帳は、翌年の表には出ない
        assertEquals(true, payment(2027).getValue("months").jsonArray.all { it.obj.getValue("entries").jsonArray.isEmpty() })

        suspend fun skipped() = payment().getValue("months").jsonArray.filter { it.obj.getValue("skipped").jsonPrimitive.boolean }.map { it.obj.getValue("month").jsonPrimitive.content }
        repeat(2) { send(HttpMethod.Put, "$base/$id/skips/2026-11", "", HttpStatusCode.NoContent) }
        assertEquals(listOf("2026-11"), skipped())
        send(HttpMethod.Delete, "$base/$id/skips/2026-11", "", HttpStatusCode.NoContent)
        assertEquals(emptyList(), skipped())

        // 取引を消すと、また抜けになる
        send(HttpMethod.Delete, "/api/companies/1/journal-entries/$december?version=1", "", HttpStatusCode.NoContent)
        assertEquals(listOf("2026-08", "2026-09", "2026-10"), paidMonths())

        // 会社ごとに分かれる
        val other = send(HttpMethod.Post, "/api/admin/companies", """{"name":"副業"}""", HttpStatusCode.Created)!!.long("id")
        assertEquals(true, get("/api/companies/$other/monthly-payments?year=2026").obj.getValue("payments").jsonArray.isEmpty())
        send(HttpMethod.Put, "/api/companies/$other/monthly-payments/$id", input("乗っ取り", null), HttpStatusCode.NotFound)
        send(HttpMethod.Put, "/api/companies/$other/monthly-payments/$id/skips/2026-11", "", HttpStatusCode.NotFound)
        send(HttpMethod.Delete, "/api/companies/$other/monthly-payments/$id", "", HttpStatusCode.NotFound)

        send(HttpMethod.Put, "$base/$id", input("スマホ", "そらモバイル", start = "2026-09"), HttpStatusCode.NoContent)
        assertEquals(listOf("2026-09", "2026-10"), paidMonths())
        send(HttpMethod.Put, "$base/$id/skips/2026-11", "", HttpStatusCode.NoContent)
        send(HttpMethod.Delete, "$base/$id", "", HttpStatusCode.NoContent)
        assertEquals(true, get("$base?year=2026").obj.getValue("payments").jsonArray.isEmpty())
    }

    /** 少額特例の上限は取得日で決まる（2026年3月までは30万円未満、4月からは40万円未満） */
    @Test
    fun smallAmountAssetLimitFollowsAcquisitionDate() = app {
        val equipment = get("/api/companies/1/accounts").jsonArray.first { it.obj.getValue("code").jsonPrimitive.content == "110" }.long("id")
        suspend fun register(acquiredOn: String, serviceStart: String, cost: Long, expected: HttpStatusCode) =
            send(HttpMethod.Post, "/api/companies/1/fixed-assets",
                """{"name":"PC","accountId":$equipment,"acquiredOn":"$acquiredOn","serviceStart":"$serviceStart","cost":$cost,"usefulLife":4,"method":"SMALL_AMOUNT"}""",
                expected)

        register("2026-04-01", "2026-04-01", 399_999, HttpStatusCode.Created)
        register("2026-04-01", "2026-04-01", 400_000, HttpStatusCode.BadRequest)
        register("2026-03-31", "2026-03-31", 299_999, HttpStatusCode.Created)
        // 使い始めが4月でも、3月に取得した物は30万円未満まで
        register("2026-03-31", "2026-04-01", 300_000, HttpStatusCode.BadRequest)
    }

    /** 税金の見込み: まだ作っていない家事按分を見込み、前の年の入力を仮に使い、何も保存しない */
    @Test
    fun taxOutlook() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val rent = accounts.getValue("516")
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-05-31","lines":[{"side":"D","accountId":$bank,"amount":3000000},{"side":"C","accountId":${accounts.getValue("401")},"amount":3000000,"taxCode":"SALES10"}]}""", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-05-31","lines":[{"side":"D","accountId":$rent,"amount":1000000,"taxCode":"NONTAX"},{"side":"C","accountId":$bank,"amount":1000000}]}""", HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"家賃","accountId":$rent,"businessRatio":30,"basis":"OTHER"}""", HttpStatusCode.Created)
        send(HttpMethod.Put, "/api/companies/1/income-tax/2025/inputs",
            """{"salaries":[{"payer":"株式会社ほんぎょう","revenue":8000000,"withheld":500000,"socialInsurance":1100000}],"donations":[{"name":"〇〇市","amount":50000}]}""", HttpStatusCode.OK)

        val path = "/api/companies/1/tax-outlook/2026"
        val r = send(HttpMethod.Post, path, """{"scenario":{"expenses":100000,"donations":30000}}""", HttpStatusCode.OK)!!.obj
        assertEquals(700_000, r.long("pendingHousehold"))
        assertEquals(300_000, r.getValue("base").long("expenses"))
        assertEquals(400_000, r.getValue("simulated").long("expenses"))
        assertEquals(2025, r.long("provisionalFrom"))
        assertEquals(0, r.long("hometownDonated"))
        assertEquals(8_000_000, r.getValue("base").obj.getValue("incomeTax").long("salaryRevenue"))
        assertEquals(2, r.getValue("effects").jsonArray.size)
        assertTrue(r.long("taxFromBusiness") > 0)

        // 按分の仕訳を作っても、見込みの経費は同じ
        send(HttpMethod.Post, "/api/companies/1/closing/2026/household", "", HttpStatusCode.Created)
        val after = send(HttpMethod.Post, path, "{}", HttpStatusCode.OK)!!.obj
        assertEquals(0, after.long("pendingHousehold"))
        assertEquals(300_000, after.getValue("base").long("expenses"))
        assertEquals(r.getValue("base").long("total"), after.getValue("base").long("total"))

        // 仕訳を作ったあとに増えた家賃の私用分も見込む
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-12-05","lines":[{"side":"D","accountId":$rent,"amount":100000,"taxCode":"NONTAX"},{"side":"C","accountId":$bank,"amount":100000}]}""", HttpStatusCode.Created)
        val late = send(HttpMethod.Post, path, "{}", HttpStatusCode.OK)!!.obj
        assertEquals(70_000, late.long("pendingHousehold"))
        assertEquals(330_000, late.getValue("base").long("expenses"))

        // 仮の数字は保存されない。寄附だけ入れた年はまだ仮のまま、給与などを入れたらそちらを使う
        assertEquals(0, get("/api/companies/1/income-tax/2026").obj.getValue("inputs").obj.getValue("salaries").jsonArray.size)
        send(HttpMethod.Put, "/api/companies/1/income-tax/2026/inputs", """{"donations":[{"name":"△△市","amount":30000}]}""", HttpStatusCode.OK)
        val donated = send(HttpMethod.Post, path, "{}", HttpStatusCode.OK)!!.obj
        assertEquals(2025, donated.long("provisionalFrom"))
        assertEquals(30_000, donated.long("hometownDonated"))
        send(HttpMethod.Put, "/api/companies/1/income-tax/2026/inputs", """{"socialInsurance":[{"kind":"国民年金","amount":210000}]}""", HttpStatusCode.OK)
        val own = send(HttpMethod.Post, path, "{}", HttpStatusCode.OK)!!.obj
        assertEquals(JsonNull, own.getValue("provisionalFrom"))
        assertEquals(0, own.getValue("base").obj.getValue("incomeTax").long("salaryRevenue"))

        send(HttpMethod.Post, path, """{"scenario":{"expenses":-1}}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Post, "/api/companies/1/tax-outlook/2024", "{}", HttpStatusCode.BadRequest)
    }

    /** 源泉徴収のある売上から確定申告（所得税）を計算し、e-Tax 用ファイルを書き出す */
    @Test
    fun incomeTaxReturnAndXtx() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val sales = accounts.getValue("401")
        val withholding = accounts.getValue("192")
        // 1,000,000円の報酬から 102,100円を源泉徴収されて入金
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-05-31","partner":"株式会社サンプル","lines":[
                {"side":"D","accountId":$bank,"amount":897900,"taxCode":"OUT"},
                {"side":"D","accountId":$withholding,"amount":102100,"taxCode":"OUT"},
                {"side":"C","accountId":$sales,"amount":1000000,"taxCode":"SALES10"}]}""",
            HttpStatusCode.Created)

        // 源泉所得税・事業主貸は期首残高に入れられない
        send(HttpMethod.Put, "/api/companies/1/opening/2026", """{"balances":[{"accountId":$withholding,"amount":1}]}""", HttpStatusCode.BadRequest)

        send(HttpMethod.Put, "/api/companies/1/income-tax/2026/inputs",
            """{"socialInsurance":[{"kind":"国民年金","amount":210000}],"lifeInsurance":{"newGeneral":80000}}""", HttpStatusCode.OK)
        // 55万円は令和9年分からは選べない
        send(HttpMethod.Put, "/api/companies/1/income-tax/2027/inputs", """{"blueDeductionMaximum":550000}""", HttpStatusCode.BadRequest)

        val ret = get("/api/companies/1/income-tax/2026").obj
        val row = ret.getValue("withholding").jsonArray.single().obj
        assertEquals("株式会社サンプル", row.getValue("payer").jsonPrimitive.content)
        assertEquals(1_000_000, row.long("revenue"))
        assertEquals(102_100, row.long("withheld"))
        val result = ret.getValue("result")
        // 所得 1,000,000 − 65万 = 350,000。所得控除（社保 210,000 + 生保 40,000 + 基礎 1,040,000）の方が多く税額 0 → 源泉が全額戻る
        assertEquals(350_000, result.long("businessIncome"))
        assertEquals(0, result.long("taxableIncome"))
        assertEquals(102_100, result.long("refund"))
        val checks = ret.getValue("checks").jsonArray.map { it.obj.getValue("title").jsonPrimitive.content }
        assertTrue(checks.contains("申告者の情報が足りません"))
        assertTrue(checks.contains("還付金の振込先が入っていません"))

        // 申告者の情報が足りないうちは書き出せない
        send(HttpMethod.Post, "/api/companies/1/income-tax/2026/xtx", "{}", HttpStatusCode.BadRequest)
        // 入力の誤りは 400
        send(HttpMethod.Put, "/api/companies/1/tax-filer", """{"name":"青色 太郎","nameKana":"あおいろ"}""", HttpStatusCode.BadRequest)
        val filer = send(HttpMethod.Put, "/api/companies/1/tax-filer",
            """{"name":"青色 太郎","nameKana":"アオイロ タロウ","birthDate":"1985-04-01","phone":"03-1234-5678","zipCode":"150-0002",
                "address":"東京都渋谷区渋谷1-1-1","taxOfficeCode":"01141","taxOfficeName":"渋谷","etaxUserId":"1234-5678-9012-3456",
                "refundAccount":{"bankName":"みずほ銀行","branchName":"渋谷支店","accountNumber":"1234567"}}""",
            HttpStatusCode.OK)!!.obj
        assertEquals("1500002", filer.getValue("zipCode").jsonPrimitive.content)
        assertEquals("みずほ", filer.getValue("refundAccount").obj.getValue("bankName").jsonPrimitive.content)
        assertEquals("1234567890123456", get("/api/companies/1/tax-filer").obj.getValue("etaxUserId").jsonPrimitive.content)

        send(HttpMethod.Post, "/api/companies/1/income-tax/2026/xtx", """{"myNumber":"1234"}""", HttpStatusCode.BadRequest)
        val res = http.post("/api/companies/1/income-tax/2026/xtx") {
            contentType(ContentType.Application.Json)
            setBody("""{"myNumber":"1234 5678 9012"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
        assertTrue(res.headers[HttpHeaders.ContentDisposition]!!.contains("shotoku_2026.xtx"))
        val xml = res.bodyAsText()
        assertTrue(xml.contains("<ABD00060>102100</ABD00060>"))
        assertTrue(xml.contains("<ABB00760>102100</ABB00760>"))
        assertTrue(xml.contains("<gen:kojinbango>123456789012</gen:kojinbango>"))

        // 副業モード: 給与・家族・支払者の所在地を入れると合算して計算し、第二表にも書き出す
        send(HttpMethod.Put, "/api/companies/1/income-tax/2026/inputs",
            """{"salaries":[{"payer":" 本業株式会社 ","payerLocation":"東京都港区1-1","revenue":5000000,"withheld":150000,"socialInsurance":700000}],
                "dependents":[{"name":"青色 一郎","relation":"子","birthDate":"2008-05-01"}],
                "payerLocations":{"株式会社サンプル":"1234567890123"}}""", HttpStatusCode.OK)
        send(HttpMethod.Put, "/api/companies/1/income-tax/2026/inputs", """{"dependents":[{"name":"","relation":"子","birthDate":""}]}""", HttpStatusCode.BadRequest)
        val side = get("/api/companies/1/income-tax/2026").obj
        assertEquals("本業株式会社", side.getValue("inputs").obj.getValue("salaries").jsonArray.single().obj.getValue("payer").jsonPrimitive.content)
        val sr = side.getValue("result")
        assertEquals(3_560_000, sr.long("salaryIncome"))
        assertEquals(3_910_000, sr.long("totalIncome"))
        assertEquals(380_000, sr.long("dependentDeduction"))
        assertEquals(252_100, sr.long("withholdingTax"))
        val sideXml = http.post("/api/companies/1/income-tax/2026/xtx") {
            contentType(ContentType.Application.Json)
            setBody("""{"familyNumbers":{"dependent-0":"2222 3333 4444"}}""")
        }.bodyAsText()
        assertTrue(sideXml.contains("<ABB00080>5000000</ABB00080>"), sideXml.take(300))
        assertTrue(sideXml.contains("<ABD00030>1234567890123</ABD00030>"))
        assertTrue(sideXml.contains("<ABY00170><gen:kojinbango>222233334444</gen:kojinbango></ABY00170>"))

        // ふるさと納税サイトの証明書（XML）を読み込むと寄附金控除に入り、e-Tax 用ファイルに署名ごと添付される
        val certXml = jp.aoiro.keiri.etax.DonationCertificateTest.signedTeg830()
        val upload = kotlinx.serialization.json.buildJsonObject {
            put("fileName", kotlinx.serialization.json.JsonPrimitive("C:\\Users\\me\\certificate.xml"))
            put("xml", kotlinx.serialization.json.JsonPrimitive(certXml))
        }.toString()
        val cert = send(HttpMethod.Post, "/api/companies/1/income-tax/2026/donation-certificates", upload, HttpStatusCode.Created)!!.obj
        assertEquals("certificate.xml", cert.getValue("fileName").jsonPrimitive.content)
        assertEquals(50_000, cert.long("total"))
        send(HttpMethod.Post, "/api/companies/1/income-tax/2026/donation-certificates", upload, HttpStatusCode.Conflict)
        send(HttpMethod.Post, "/api/companies/1/income-tax/2025/donation-certificates", upload, HttpStatusCode.BadRequest)
        val tampered = upload.replace("<WML00070>30000</WML00070>", "<WML00070>300000</WML00070>").replace("TEG83020270110093000123001", "TEG83020270110093000123009")
        send(HttpMethod.Post, "/api/companies/1/income-tax/2026/donation-certificates", tampered, HttpStatusCode.BadRequest)
        val unsigned = upload.replace(Regex("<dsig:Signature.*</dsig:Signature>"), "").replace("TEG83020270110093000123001", "TEG83020270110093000123008")
        send(HttpMethod.Post, "/api/companies/1/income-tax/2026/donation-certificates", unsigned, HttpStatusCode.BadRequest)
        // 同じ寄附が入った別の証明書を読み込むと、二重計上の警告が出る
        val dup = send(HttpMethod.Post, "/api/companies/1/income-tax/2026/donation-certificates",
            buildJsonObject { put("fileName", JsonPrimitive("city.xml")); put("xml", JsonPrimitive(jp.aoiro.keiri.etax.DonationCertificateTest.signedTeg830(id = "TEG83020270110093000123007"))) }.toString(), HttpStatusCode.Created)!!.obj
        assertTrue(get("/api/companies/1/income-tax/2026").obj.getValue("checks").jsonArray.any { it.jsonObject.getValue("title").jsonPrimitive.content.contains("同じ寄附が複数の証明書") })
        send(HttpMethod.Delete, "/api/companies/1/income-tax/2026/donation-certificates/${dup.long("id")}", "", HttpStatusCode.NoContent)
        val withCert = get("/api/companies/1/income-tax/2026").obj
        assertEquals(48_000, withCert.getValue("result").long("donationDeduction"))
        assertEquals(50_000, withCert.long("hometownDonations"))
        val certXtx = http.post("/api/companies/1/income-tax/2026/xtx") { contentType(ContentType.Application.Json); setBody("{}") }.bodyAsText()
        assertTrue(certXtx.contains("<TENPU id=\"TENPU\"><TEG830"), certXtx.takeLast(300))
        val certId = cert.long("id")
        assertTrue(http.get("/api/companies/1/income-tax/2026/donation-certificates/$certId/xml").bodyAsText().contains("TEG830"))
        send(HttpMethod.Delete, "/api/companies/1/income-tax/2026/donation-certificates/$certId", "", HttpStatusCode.NoContent)
        assertEquals(0, get("/api/companies/1/income-tax/2026").obj.getValue("result").long("donationDeduction"))

        // 源泉所得税は翌年に繰り越さない（事業主貸と同じく元入金に入る）
        val carry = get("/api/companies/1/opening/2027/carry-forward").jsonArray
        assertTrue(carry.none { it.obj.getValue("accountId").jsonPrimitive.int == withholding })
    }

    /** 消費税の申告書（2割特例）を計算し、e-Tax 用ファイルを書き出す */
    @Test
    fun consumptionTaxReturnAndXtx() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        send(HttpMethod.Post, "/api/companies/1/journal-entries",
            """{"entryDate":"2026-06-30","lines":[{"side":"D","accountId":${accounts.getValue("102")},"amount":5500000,"taxCode":"OUT"},
                {"side":"C","accountId":${accounts.getValue("401")},"amount":5500000,"taxCode":"SALES10"}]}""",
            HttpStatusCode.Created)
        send(HttpMethod.Put, "/api/companies/1/consumption-tax-return/2026/inputs", """{"basePeriodSales":-1}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Put, "/api/companies/1/consumption-tax-return/2026/inputs", """{"basePeriodSales":4800000}""", HttpStatusCode.OK)

        val ret = get("/api/companies/1/consumption-tax-return/2026").obj
        assertEquals("SPECIAL_20", ret.getValue("method").jsonPrimitive.content)
        assertEquals(true, ret.getValue("xtxSupported").jsonPrimitive.boolean)
        val figures = ret.getValue("figures")
        assertEquals(78_000, figures.long("netTax"))
        assertEquals(100_000, figures.long("total"))
        // 申告者の情報がないうちは書き出せない
        send(HttpMethod.Post, "/api/companies/1/consumption-tax-return/2026/xtx", "{}", HttpStatusCode.BadRequest)
        send(HttpMethod.Put, "/api/companies/1/tax-filer",
            """{"name":"青色 太郎","nameKana":"アオイロ タロウ","birthDate":"1985-04-01","address":"東京都渋谷区渋谷1-1-1",
                "taxOfficeCode":"01141","taxOfficeName":"渋谷","etaxUserId":"1234567890123456"}""", HttpStatusCode.OK)
        val res = http.post("/api/companies/1/consumption-tax-return/2026/xtx") {
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
        assertTrue(res.headers[HttpHeaders.ContentDisposition]!!.contains("shohi_2026.xtx"))
        assertTrue(res.bodyAsText().contains("<AAJ00120>78000</AAJ00120>"))
        // 2割特例は令和8年分まで
        val next = get("/api/companies/1/consumption-tax-return/2027").obj
        assertTrue(next.getValue("checks").jsonArray.any { it.obj.getValue("title").jsonPrimitive.content == "2割特例は令和8年分までです" })
    }

    /** 明細の取込は二重に登録しない */
    @Test
    fun importSkipsDuplicates() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val rows = """{"rows":[{"entryDate":"2026-12-01","description":"文具","amount":980,"direction":"OUT",
            "sourceAccountId":${accounts.getValue("202")},"counterAccountId":${accounts.getValue("510")},"taxCode":"PURCH10","importKey":"a|1"}]}"""
        assertEquals(1, send(HttpMethod.Post, "/api/companies/1/import/entries", rows, HttpStatusCode.OK)!!.long("created"))
        val again = send(HttpMethod.Post, "/api/companies/1/import/entries", rows, HttpStatusCode.OK)!!
        assertEquals(0, again.long("created"))
        assertEquals(1, again.long("skipped"))
    }

    /** AI 読み取り: キー未設定なら 503、設定時は経費科目の一覧を渡して結果を返す */
    @Test
    fun aiReceiptSuggestion() {
        app {
            assertEquals(false, get("/api/companies/1/ai/status").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            val res = http.submitFormWithBinaryData("/api/companies/1/ai/receipt-suggestion", formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=r.jpg")
                })
            })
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
            assertEquals(true, get("/api/companies/1/ai/status").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            val res = http.submitFormWithBinaryData("/api/companies/1/ai/receipt-suggestion", formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=r.jpg")
                })
            })
            assertEquals(HttpStatusCode.OK, res.status)
            val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
            assertEquals(2420, body.getValue("totalAmount").jsonPrimitive.long)
            assertEquals("521", body.getValue("accountCode").jsonPrimitive.content)
            // 減価償却費と収益科目は候補に入れない
            assertEquals(false, seen.any { it.code == "511" || it.code == "401" })
        }
    }

    /** 撮るだけ受信箱: 送ったレシートを裏で読み取り、OK で仕訳と証憑のひも付けを一度に行う */
    @Test
    fun receiptInbox() {
        val inbox = "/api/companies/1/inbox"
        suspend fun upload(bytes: ByteArray, aiImage: ByteArray? = null): JsonObject {
            val res = http.submitFormWithBinaryData(inbox, formData {
                append("file", bytes, Headers.build {
                    append(HttpHeaders.ContentType, "image/heic")
                    append(HttpHeaders.ContentDisposition, "filename=IMG_0001.heic")
                })
                if (aiImage != null) append("aiImage", aiImage, Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=receipt.jpg")
                })
            })
            assertEquals(HttpStatusCode.Created, res.status, res.bodyAsText())
            return Json.parseToJsonElement(res.bodyAsText()).jsonObject
        }
        suspend fun idsOf(path: String) = get(path).jsonArray.map { it.jsonObject.long("id") }
        suspend fun waitFor(id: Long, vararg statuses: String): JsonObject {
            repeat(100) {
                val item = get(inbox).jsonArray.map { it.jsonObject }.firstOrNull { it.long("id") == id }
                if (item != null && item.getValue("status").jsonPrimitive.content in statuses) return item
                kotlinx.coroutines.delay(50)
            }
            error("受信箱 $id が ${statuses.toList()} になりません")
        }

        // AI なし: 届いたらすぐ確認待ち。やり直しは使えない
        app {
            val item = upload(byteArrayOf(9, 9, 9))
            assertEquals("READY", item.getValue("status").jsonPrimitive.content)
            assertEquals(JsonNull, item.getValue("suggestion"))
            send(HttpMethod.Post, "$inbox/${item.long("id")}/retry", "", HttpStatusCode.ServiceUnavailable)
            send(HttpMethod.Post, "$inbox/${item.long("id")}/dismiss", "", HttpStatusCode.OK)
        }

        val analyzed = mutableListOf<Pair<List<Byte>, String>>()
        val fake = object : ReceiptAnalyzer {
            override val model = "fake"
            override fun analyze(bytes: ByteArray, contentType: String, accounts: List<AccountChoice>, today: LocalDate): ReceiptSuggestion {
                synchronized(analyzed) { analyzed += bytes.toList() to contentType }
                val raw = if (bytes[0] == 0.toByte()) RawReceipt(is_receipt = false)
                else RawReceipt(transaction_date = "2026-11-18", total_amount = 1100, partner = "文具店", account_code = "510", description = "ペン")
                return ReceiptSuggestionNormalizer.normalize(raw, accounts, today)
            }
        }
        app(fake) {
            val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
            // 原本（HEIC）は証憑として保存し、AI には縮小した JPEG を読ませる
            val id = upload(byteArrayOf(1, 2, 3), aiImage = byteArrayOf(5, 6)).long("id")
            val ready = waitFor(id, "READY")
            assertEquals(listOf(5.toByte(), 6.toByte()) to "image/jpeg", synchronized(analyzed) { analyzed.single() })
            val sg = ready.getValue("suggestion").jsonObject
            assertEquals(1100, sg.getValue("totalAmount").jsonPrimitive.long)
            assertEquals("510", sg.getValue("accountCode").jsonPrimitive.content)

            val entry = """{"entry":{"entryDate":"2026-11-18","description":"ペン","partner":"文具店","kind":"OPENING","lines":[
                {"side":"D","accountId":${accounts.getValue("510")},"amount":1100,"taxCode":"PURCH10"},
                {"side":"C","accountId":${accounts.getValue("290")},"amount":1100}]}}"""
            val posted = send(HttpMethod.Post, "$inbox/$id/post", entry, HttpStatusCode.OK)!!.jsonObject
            assertEquals("DONE", posted.getValue("item").jsonObject.getValue("status").jsonPrimitive.content)
            val entryObj = posted.getValue("entry").jsonObject
            // 受信箱からは通常の取引としてだけ登録できる
            assertEquals("NORMAL", entryObj.getValue("kind").jsonPrimitive.content)
            val receiptId = ready.long("receiptId")
            assertEquals(listOf(receiptId), entryObj.getValue("receiptIds").jsonArray.map { it.jsonPrimitive.long })
            // 証憑にも取引日・金額・取引先が入り、検索できる
            val receipt = get("/api/companies/1/receipts?partner=文具").jsonArray.single().jsonObject
            assertEquals("2026-11-18", receipt.getValue("transactionDate").jsonPrimitive.content)
            assertEquals(1100, receipt.long("amount"))
            assertEquals(true, get(inbox).jsonArray.isEmpty())
            send(HttpMethod.Post, "$inbox/$id/post", entry, HttpStatusCode.Conflict)
            send(HttpMethod.Post, "$inbox/$id/dismiss", "", HttpStatusCode.Conflict)

            // 取り消すと仕訳は削除され、受信箱に戻る
            send(HttpMethod.Post, "$inbox/$id/undo", """{"version":${entryObj.long("version")}}""", HttpStatusCode.OK)
            assertEquals("READY", get(inbox).jsonArray.single().jsonObject.getValue("status").jsonPrimitive.content)
            assertEquals(JsonNull, get("/api/companies/1/receipts/$receiptId").jsonObject.getValue("entryId"))
            assertEquals(0, get("/api/companies/1/reports/profit-and-loss?year=2026").long("totalExpenses"))

            // AI が読めない形式（HEIC の原本だけ）は、手入力できるように「失敗」にする
            val heic = upload(byteArrayOf(8))
            assertEquals("この形式はAIで読み取れません。内容を手で入力してください", waitFor(heic.long("id"), "FAILED").getValue("error").jsonPrimitive.content)
            send(HttpMethod.Post, "$inbox/${heic.long("id")}/dismiss", "", HttpStatusCode.OK)

            // レシートでない写真は「失敗」になり、手入力するか「経費にしない」を選べる
            val bad = upload(byteArrayOf(7), aiImage = byteArrayOf(0, 1))
            val failed = waitFor(bad.long("id"), "FAILED")
            assertEquals("レシートや領収書として読み取れませんでした", failed.getValue("error").jsonPrimitive.content)
            send(HttpMethod.Post, "$inbox/${bad.long("id")}/retry", "", HttpStatusCode.OK)
            waitFor(bad.long("id"), "FAILED")
            send(HttpMethod.Post, "$inbox/${bad.long("id")}/dismiss", "", HttpStatusCode.OK)
            assertEquals(listOf(id), get(inbox).jsonArray.map { it.jsonObject.long("id") })
            // 証憑は消えずに残る（電子帳簿保存法）
            assertEquals(4, get("/api/companies/1/receipts").jsonArray.size)
            // 登録済みの証憑は、ほかの取引へ付け替えられない。取り消すと「OK」で作った仕訳だけが消える
            val again = send(HttpMethod.Post, "$inbox/$id/post", entry, HttpStatusCode.OK)!!.jsonObject.getValue("entry").jsonObject
            val other = send(HttpMethod.Post, "/api/companies/1/journal-entries", entry.substringAfter("{\"entry\":").dropLast(1), HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Put, "/api/companies/1/receipts/$receiptId/entry", """{"entryId":$other}""", HttpStatusCode.Conflict)
            send(HttpMethod.Post, "$inbox/$id/undo", """{"version":${again.long("version")}}""", HttpStatusCode.OK)
            assertEquals(false, get("/api/companies/1/journal-entries/$other").jsonObject.getValue("deleted").jsonPrimitive.boolean)
            assertEquals(true, get("/api/companies/1/journal-entries/${again.long("id")}").jsonObject.getValue("deleted").jsonPrimitive.boolean)
            assertEquals(JsonNull, get("/api/companies/1/receipts/$receiptId").jsonObject.getValue("entryId"))

            // 種類が octet-stream で届いた HEIC も、拡張子から判定して保存する
            val octet = http.submitFormWithBinaryData(inbox, formData {
                append("file", byteArrayOf(4, 4), Headers.build {
                    append(HttpHeaders.ContentType, "application/octet-stream")
                    append(HttpHeaders.ContentDisposition, "filename=IMG_0002.HEIC")
                })
            })
            assertEquals(HttpStatusCode.Created, octet.status, octet.bodyAsText())
            assertEquals("image/heic", Json.parseToJsonElement(octet.bodyAsText()).jsonObject.getValue("contentType").jsonPrimitive.content)

            // 写真だけ先に送り、あとで取引にひも付ける: ひも付け待ちの一覧に出て、ひも付けると受信箱から消え、証憑に取引の内容が入る
            val later = upload(byteArrayOf(3, 3), aiImage = byteArrayOf(1)).long("receiptId")
            suspend fun unlinked() = idsOf("/api/companies/1/receipts?unlinked=true")
            assertEquals(true, later in unlinked())
            // 「経費にしない」にしたものは出ない
            assertEquals(false, failed.long("receiptId") in unlinked())
            val manual = send(HttpMethod.Post, "/api/companies/1/journal-entries", """{"entryDate":"2026-12-01","description":"インク","partner":"家電店","lines":[
                {"side":"D","accountId":${accounts.getValue("510")},"amount":3300,"taxCode":"PURCH10"},
                {"side":"C","accountId":${accounts.getValue("290")},"amount":3300}]}""", HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Put, "/api/companies/1/receipts/$later/entry", """{"entryId":$manual}""", HttpStatusCode.NoContent)
            val linked = get("/api/companies/1/receipts/$later").jsonObject
            assertEquals("2026-12-01", linked.getValue("transactionDate").jsonPrimitive.content)
            assertEquals(3300, linked.long("amount"))
            assertEquals("家電店", linked.getValue("partner").jsonPrimitive.content)
            assertEquals(false, later in unlinked())
            assertEquals(false, get(inbox).jsonArray.any { it.jsonObject.long("receiptId") == later })
            // 削除した仕訳にはひも付けられない。仕訳を削除すると、その写真はまたひも付け待ちに出る
            send(HttpMethod.Delete, "/api/companies/1/journal-entries/$manual?version=1", "", HttpStatusCode.NoContent)
            assertEquals(true, later in unlinked())
            send(HttpMethod.Put, "/api/companies/1/receipts/$later/entry", """{"entryId":$manual}""", HttpStatusCode.NotFound)
            // 削除された取引の内容は、新しい取引にひも付けると書き直される
            val redo = send(HttpMethod.Post, "/api/companies/1/journal-entries", """{"entryDate":"2026-12-05","partner":"量販店","lines":[
                {"side":"D","accountId":${accounts.getValue("510")},"amount":5000,"taxCode":"PURCH10"},
                {"side":"C","accountId":${accounts.getValue("290")},"amount":5000}]}""", HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Put, "/api/companies/1/receipts/$later/entry", """{"entryId":$redo}""", HttpStatusCode.NoContent)
            val relinked = get("/api/companies/1/receipts/$later").jsonObject
            assertEquals("2026-12-05", relinked.getValue("transactionDate").jsonPrimitive.content)
            assertEquals(5000, relinked.long("amount"))
            assertEquals(false, relinked.getValue("linkable").jsonPrimitive.boolean)
            // 生きている取引の証憑は、ほかの取引へ黙って付け替えない
            send(HttpMethod.Put, "/api/companies/1/receipts/$later/entry", """{"entryId":$other}""", HttpStatusCode.Conflict)
            // 間違えたひも付けは外せる。取引の内容は空に戻り、受信箱とひも付け待ちに戻って、別の取引に付け直せる
            send(HttpMethod.Delete, "/api/companies/1/receipts/$later/entry", "", HttpStatusCode.BadRequest)
            send(HttpMethod.Delete, "/api/companies/1/receipts/$later/entry?entryId=$other", "", HttpStatusCode.Conflict)
            send(HttpMethod.Delete, "/api/companies/1/receipts/$later/entry?entryId=$redo", "", HttpStatusCode.NoContent)
            val detached = get("/api/companies/1/receipts/$later").jsonObject
            for (k in listOf("entryId", "transactionDate", "amount", "partner")) assertEquals(JsonNull, detached.getValue(k), k)
            assertEquals(true, later in unlinked())
            assertEquals(true, get(inbox).jsonArray.any { it.jsonObject.long("receiptId") == later })
            send(HttpMethod.Put, "/api/companies/1/receipts/$later/entry", """{"entryId":$other}""", HttpStatusCode.NoContent)
            assertEquals(1100, get("/api/companies/1/receipts/$later").jsonObject.long("amount"))
            send(HttpMethod.Delete, "/api/companies/1/receipts/999999/entry?entryId=$other", "", HttpStatusCode.NotFound)
            // 「OK」で作った取引が残っているうちは、外しても受信箱には戻さない（二重登録を防ぐ）
            val ok = send(HttpMethod.Post, "$inbox/$id/post", entry, HttpStatusCode.OK)!!.jsonObject.getValue("entry").jsonObject
            send(HttpMethod.Delete, "/api/companies/1/receipts/$receiptId/entry?entryId=${ok.long("id")}", "", HttpStatusCode.NoContent)
            assertEquals(false, get(inbox).jsonArray.any { it.jsonObject.long("receiptId") == receiptId })
            assertEquals(true, receiptId in unlinked())
            send(HttpMethod.Post, "$inbox/$id/undo", """{"version":${ok.long("version")}}""", HttpStatusCode.OK)
            // 「経費にしない」にした写真は、ひも付けても受信箱の状態を変えない（一覧には出ないが API からは付けられる）
            send(HttpMethod.Put, "/api/companies/1/receipts/${failed.long("receiptId")}/entry", """{"entryId":$manual}""", HttpStatusCode.NotFound)

            // 別の会社からは見えない
            val company2 = send(HttpMethod.Post, "/api/admin/companies", """{"name":"副業"}""", HttpStatusCode.Created)!!.obj.getValue("id").jsonPrimitive.int
            assertEquals(true, get("/api/companies/$company2/inbox").jsonArray.isEmpty())
            send(HttpMethod.Post, "/api/companies/$company2/inbox/$id/post", entry, HttpStatusCode.NotFound)
        }
    }

    /** 按分ルール: 同じ科目でもキーワードで割合を分けられ、仕訳の貸方にルール名が残る */
    @Test
    fun householdRulesByKeyword() = app {
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj.getValue("code").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.int }
        val bank = accounts.getValue("102")
        val rent = accounts.getValue("516")
        fun pay(date: String, partner: String, amount: Long) =
            """{"entryDate":"$date","partner":"$partner","lines":[{"side":"D","accountId":$rent,"amount":$amount,"taxCode":"NONTAX"},{"side":"C","accountId":$bank,"amount":$amount}]}"""
        send(HttpMethod.Post, "/api/companies/1/journal-entries", pay("2026-01-31", "大家さん", 1_000_000), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/journal-entries", pay("2026-01-31", "グランド管理組合", 200_000), HttpStatusCode.Created)
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"家賃","accountId":$rent,"businessRatio":30}""", HttpStatusCode.Created)
        val fee = send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"マンション管理費","accountId":$rent,"keyword":"管理組合","businessRatio":50}""", HttpStatusCode.Created)!!
        send(HttpMethod.Post, "/api/companies/1/household/rules", """{"name":"重複","accountId":$rent,"keyword":"管理組合","businessRatio":10}""", HttpStatusCode.Conflict)

        val preview = get("/api/companies/1/closing/2026/household").jsonArray.associate { it.obj.getValue("ruleName").jsonPrimitive.content to it.long("privatePortion") }
        assertEquals(700_000, preview.getValue("家賃"))
        assertEquals(100_000, preview.getValue("マンション管理費"))

        // 割合を変えるとプレビューに反映される
        val feeId = fee.obj.getValue("id").jsonPrimitive.int
        send(HttpMethod.Put, "/api/companies/1/household/rules/$feeId", """{"name":"マンション管理費","accountId":$rent,"keyword":"管理組合","businessRatio":25}""", HttpStatusCode.OK)
        val entry = send(HttpMethod.Post, "/api/companies/1/closing/2026/household", "", HttpStatusCode.Created)!!
        val credits = entry.obj.getValue("lines").jsonArray.filter { it.obj.getValue("side").jsonPrimitive.content == "C" }
        assertEquals(listOf(700_000L, 150_000L), credits.map { it.long("amount") }.sortedDescending())
        assertEquals(true, credits.any { it.obj.getValue("memo").jsonPrimitive.content.contains("マンション管理費") })

        // 決算書の地代家賃の内訳は、支払先ごとにルールの割合で必要経費が出る
        val rentRows = get("/api/companies/1/reports/blue-return?year=2026&deduction=650000").obj.getValue("rent").jsonArray
            .associate { it.obj.getValue("partner").jsonPrimitive.content to it.long("deductible") }
        assertEquals(300_000, rentRows.getValue("大家さん"))
        assertEquals(50_000, rentRows.getValue("グランド管理組合"))

        send(HttpMethod.Delete, "/api/companies/1/household/rules/$feeId", "", HttpStatusCode.NoContent)
        assertEquals(1, get("/api/companies/1/household/rules").jsonArray.size)
    }

    /** 前年の申告書類の読み取り: 複数ファイルを受け取り、提案を返す（保存はしない） */
    @Test
    fun previousReturnSuggestion() {
        var received: List<ReturnFile> = emptyList()
        val fake = object : PreviousReturnAnalyzer {
            override fun analyze(files: List<ReturnFile>, accounts: List<AccountChoice>): PreviousReturnSummary {
                received = files
                return PreviousReturnNormalizer.normalize(
                    RawPreviousReturn(year = 2025, rent_items = listOf(RawRentItem("大家", "自宅兼事務所", 1_200_000, 360_000))),
                    accounts,
                )
            }
        }
        app(returnAnalyzer = fake) {
            val res = http.submitFormWithBinaryData("/api/companies/1/ai/previous-return", formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "application/pdf")
                    append(HttpHeaders.ContentDisposition, "filename=kessan.pdf")
                })
                append("file", "科目,金額\n地代家賃,360000".toByteArray(), Headers.build {
                    append(HttpHeaders.ContentType, "application/octet-stream")
                    append(HttpHeaders.ContentDisposition, "filename=memo.csv")
                })
            })
            assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
            assertEquals(listOf("application/pdf", "text/plain"), received.map { it.contentType })
            val body = Json.parseToJsonElement(res.bodyAsText()).jsonObject
            val proposal = body.getValue("proposals").jsonArray.single().jsonObject
            assertEquals(30.0, proposal.getValue("businessRatio").jsonPrimitive.double)
            assertEquals("516", proposal.getValue("accountCode").jsonPrimitive.content)

            val bad = http.submitFormWithBinaryData("/api/companies/1/ai/previous-return", formData {
                append("file", byteArrayOf(1), Headers.build {
                    append(HttpHeaders.ContentType, "application/zip")
                    append(HttpHeaders.ContentDisposition, "filename=a.zip")
                })
            })
            assertEquals(HttpStatusCode.BadRequest, bad.status)
        }
    }

    /** 請求書: 保存 → PDF（証憑）→ 売上として記帳 → 入金。PDF は作り直しても古いものが残る */
    /** 資産管理番号: 仕訳と一緒に自動で付き、重ならず、取り消すと消え、会社ごとに分かれる */
    @Test
    fun equipmentNumbers() = app {
        val base = "/api/companies/1"
        val accounts = get("$base/accounts").jsonArray
        fun id(code: String) = accounts.first { it.obj.getValue("code").jsonPrimitive.content == code }.long("id")
        fun entry(name: String, amount: Long, equipment: String?) = """{"entryDate":"2026-12-20","description":"$name",${equipment?.let { "\"equipment\":$it," } ?: ""}
            "lines":[{"side":"D","accountId":${id("510")},"amount":$amount},{"side":"C","accountId":${id("290")},"amount":$amount}]}"""
        fun JsonElement.str(key: String) = obj.getValue(key).jsonPrimitive.contentOrNull
        suspend fun numbers(query: String = "") = get("$base/equipment$query").jsonArray.map { it.str("assetNo") }
        suspend fun post(name: String, amount: Long, equipment: String?, expected: HttpStatusCode = HttpStatusCode.Created) =
            send(HttpMethod.Post, "$base/journal-entries", entry(name, amount, equipment), expected)!!

        // 付けると決めたものにだけ番号が付く
        post("コピー用紙", 500, null)
        assertEquals(emptyList(), numbers())
        val hub = post("USBハブ", 2_480, "{}")
        val first = get("$base/equipment?entryId=${hub.long("id")}").jsonArray.single()
        assertEquals(listOf("A-0001", "USBハブ", "2026-12-20", "2480"), listOf("assetNo", "name", "acquiredOn", "cost").map { first.str(it) })

        // 3脚買ったら3つ。金額は1つあたりに分ける
        val chairs = post("いす", 10_000, """{"quantity":3}""")
        val rows = get("$base/equipment?entryId=${chairs.long("id")}").jsonArray
        assertEquals(listOf("A-0002", "A-0003", "A-0004"), rows.map { it.str("assetNo") })
        assertEquals(listOf(3334L, 3333L, 3333L), rows.map { it.long("cost") })

        // 自分で決めた番号。重なるときは仕訳ごと登録しない
        post("カメラ", 50_000, """{"assetNo":" ｃａｍ-1 "}""")
        val before = get("$base/journal-entries?year=2026").jsonArray.size
        post("カメラ", 50_000, """{"assetNo":"CAM-1"}""", HttpStatusCode.Conflict)
        post("カメラ", 50_000, """{"assetNo":"CAM-2","quantity":2}""", HttpStatusCode.BadRequest)
        post("カメラ", 50_000, """{"quantity":0}""", HttpStatusCode.BadRequest)
        assertEquals(before, get("$base/journal-entries?year=2026").jsonArray.size)
        assertEquals("A-0005", get("$base/equipment/next-number").str("assetNo"))

        // 登録済みの仕訳にあとから付ける。2回目は金額を二重に数えない
        val paper = get("$base/journal-entries?year=2026").jsonArray.first { it.str("description") == "コピー用紙" }.long("id")
        assertEquals(500, send(HttpMethod.Post, "$base/journal-entries/$paper/equipment", "{}", HttpStatusCode.Created)!!.jsonArray.single().long("cost"))
        assertEquals(null, send(HttpMethod.Post, "$base/journal-entries/$paper/equipment", "{}", HttpStatusCode.Created)!!.jsonArray.single().str("cost"))

        // 取り消しでは番号も消え、ふつうの削除では現物があるので残る
        send(HttpMethod.Delete, "$base/journal-entries/${chairs.long("id")}?version=1&withEquipment=true", "", HttpStatusCode.NoContent)
        assertEquals(emptyList(), numbers("?entryId=${chairs.long("id")}"))
        send(HttpMethod.Delete, "$base/journal-entries/${hub.long("id")}?version=1", "", HttpStatusCode.NoContent)
        assertEquals("true", get("$base/equipment?entryId=${hub.long("id")}").jsonArray.single().str("entryDeleted"))
        send(HttpMethod.Post, "$base/journal-entries/${hub.long("id")}/equipment", "{}", HttpStatusCode.BadRequest)

        // 取引のない備品の登録、変更、棚卸し、廃棄。廃棄した番号は使い回さない
        val desk = send(HttpMethod.Post, "$base/equipment", """{"name":"机","location":"事務所"}""", HttpStatusCode.Created)!!
        assertEquals("A-0007", desk.str("assetNo"))
        val path = "$base/equipment/${desk.long("id")}"
        send(HttpMethod.Put, path, """{"assetNo":"cam-1","name":"机","version":1}""", HttpStatusCode.Conflict)
        send(HttpMethod.Put, path, """{"assetNo":"A-0007","name":" ","version":1}""", HttpStatusCode.BadRequest)
        assertEquals("2026-12-26", send(HttpMethod.Put, "$path/check", """{"date":"2026-12-26"}""", HttpStatusCode.OK)!!.str("lastCheckedOn"))
        val disposed = send(HttpMethod.Put, path, """{"assetNo":"A-0007","name":"机","disposedOn":"2026-12-26","version":1}""", HttpStatusCode.OK)!!
        assertEquals(listOf("2026-12-26", "2026-12-26"), listOf(disposed.str("disposedOn"), disposed.str("lastCheckedOn")))
        assertEquals("A-0008", get("$base/equipment/next-number").str("assetNo"))

        // 古い画面からの保存で、先の変更を消さない
        send(HttpMethod.Put, path, """{"assetNo":"A-0007","name":"机","memo":"古い画面","version":1}""", HttpStatusCode.Conflict)

        // 仕訳の訂正に合わせて変わる。備品管理で直した品名は残す
        val lamp = post("ライト", 1_001, """{"quantity":2}""").long("id")
        val renamed = get("$base/equipment?entryId=$lamp").jsonArray[1]
        send(HttpMethod.Put, "$base/equipment/${renamed.long("id")}", """{"assetNo":"${renamed.str("assetNo")}","name":"予備のライト","acquiredOn":"2026-12-20","cost":500,"version":1}""", HttpStatusCode.OK)
        send(HttpMethod.Put, "$base/journal-entries/$lamp", """{"version":1,"entry":${entry("LEDライト", 3_000, null).replace("2026-12-20", "2026-12-21")}}""", HttpStatusCode.OK)
        assertEquals(listOf("LEDライト 2026-12-21 1500", "予備のライト 2026-12-21 1500"),
            get("$base/equipment?entryId=$lamp").jsonArray.map { "${it.str("name")} ${it.str("acquiredOn")} ${it.long("cost")}" })

        // 事業主貸の分は物の代金に入れず、経費の行が2つあれば金額を決めない
        suspend fun costOf(first: String, second: String): String? {
            val e = send(HttpMethod.Post, "$base/journal-entries", """{"entryDate":"2026-12-20","description":"棚","equipment":{},"lines":[{"side":"D","accountId":${id(first)},"amount":1000},
                {"side":"D","accountId":${id(second)},"amount":500},{"side":"C","accountId":${id("102")},"amount":1500}]}""", HttpStatusCode.Created)!!
            return get("$base/equipment?entryId=${e.long("id")}").jsonArray.single().str("cost")
        }
        assertEquals("1000", costOf("110", "190"))
        assertEquals(null, costOf("510", "502"))

        // 別の会社からは見えず、番号も別に数える
        val other = "/api/companies/${send(HttpMethod.Post, "/api/admin/companies", """{"name":"別の会社"}""", HttpStatusCode.Created)!!.long("id")}"
        assertEquals("A-0001", get("$other/equipment/next-number").str("assetNo"))
        send(HttpMethod.Put, "$other/equipment/${desk.long("id")}", """{"assetNo":"A-0001","name":"机"}""", HttpStatusCode.NotFound)
        send(HttpMethod.Put, "$other/equipment/${desk.long("id")}/check", """{"date":null}""", HttpStatusCode.NotFound)
        assertEquals(HttpStatusCode.NotFound, http.delete("$other/equipment/${desk.long("id")}").status)
        send(HttpMethod.Delete, path, "", HttpStatusCode.NoContent)
    }

    @Test
    fun invoiceToPdfAndIncome() = app {
        val base = "/api/companies/1/invoices"
        fun body(no: String, amount: Long, withholding: Boolean = false, version: Int? = null) = """
            {"invoice":{"invoiceNo":"$no","title":"2026年11月分","issueDate":"2026-11-30","clientName":"テスト株式会社",
             "periodFrom":"2026-11-01","periodTo":"2026-11-30","items":[{"name":"開発業務","amount":$amount}],
             "withholding":$withholding,"dueDate":"2026-12-31",
             "issuer":{"name":"入力された名前は使わない"}}
             ${version?.let { ",\"version\":$it" } ?: ""}}
        """.trimIndent()

        assertEquals("0001", get("$base/next-number").obj["invoiceNo"]!!.jsonPrimitive.content)
        // 発行元が未設定なら PDF は作れない
        val noIssuer = send(HttpMethod.Post, base, body("NO-ISSUER", 1_000), HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Post, "$base/$noIssuer/issue", "", HttpStatusCode.BadRequest)
        assertEquals(HttpStatusCode.NoContent, http.delete("$base/$noIssuer").status)
        assertEquals(false, get("/api/companies/1/invoice-issuer").obj["saved"]!!.jsonPrimitive.boolean)
        // 請求書の発行元は会社の設定で決める（会社管理者だけが変更できる）
        send(HttpMethod.Put, "/api/companies/1/invoice-issuer", """{"name":"青色太郎","phone":"090-0000-0000","registrationNo":"t1234567890123","bankName":"サンプル銀行"}""", HttpStatusCode.OK)
        send(HttpMethod.Put, "/api/companies/1/invoice-issuer", """{"registrationNo":"T123"}""", HttpStatusCode.BadRequest)
        val created = send(HttpMethod.Post, base, body("ST-000002-A", 300_000, withholding = true), HttpStatusCode.Created)!!
        val id = created.long("id")
        assertEquals(299_370, created.obj["totals"]!!.long("billed"))
        assertEquals(false, created.obj["issued"]!!.jsonPrimitive.boolean)
        assertEquals("ST-000003-A", get("$base/next-number").obj["invoiceNo"]!!.jsonPrimitive.content)
        // 請求元は入力ではなく会社の設定が入る
        assertEquals("青色太郎", created.obj["input"]!!.obj["issuer"]!!.obj["name"]!!.jsonPrimitive.content)
        assertEquals("T1234567890123", get("/api/companies/1/invoice-issuer").obj["issuer"]!!.obj["registrationNo"]!!.jsonPrimitive.content)
        // 番号の重複は不可
        send(HttpMethod.Post, base, body("ST-000002-A", 1), HttpStatusCode.Conflict)

        // 確認用の PDF は保存しない
        val preview = http.post("$base/preview") {
            contentType(ContentType.Application.Json)
            setBody(Json.parseToJsonElement(body("X", 100)).obj["invoice"].toString())
        }
        assertEquals(HttpStatusCode.OK, preview.status)
        assertTrue(preview.readRawBytes().decodeToString(0, 5) == "%PDF-")
        assertTrue(get("/api/companies/1/receipts").jsonArray.isEmpty())

        val issued = send(HttpMethod.Post, "$base/$id/issue", "", HttpStatusCode.OK)!!
        val receiptId = issued.long("receiptId")
        assertEquals(true, issued.obj["issued"]!!.jsonPrimitive.boolean)
        // 同じ内容なら作り直さない
        assertEquals(receiptId, send(HttpMethod.Post, "$base/$id/issue", "", HttpStatusCode.OK)!!.long("receiptId"))
        val receipt = get("/api/companies/1/receipts/$receiptId").obj
        assertEquals("テスト株式会社_請求書_2026年11月分.pdf", receipt["originalFilename"]!!.jsonPrimitive.content)
        assertEquals(330_000, receipt["amount"]!!.jsonPrimitive.long)
        assertEquals("application/pdf", http.get("/api/companies/1/receipts/$receiptId/file").contentType()?.withoutParameters().toString())
        // 発行元を変えても、PDF を作った請求書は作ったときの発行元のまま。新しい請求書には反映される
        send(HttpMethod.Put, "/api/companies/1/invoice-issuer", """{"name":"青色太郎","phone":"03-0000-0000","registrationNo":"T1234567890123","bankName":"サンプル銀行"}""", HttpStatusCode.OK)
        val kept = send(HttpMethod.Post, "$base/$id/issue", "", HttpStatusCode.OK)!!
        assertEquals(1, kept.obj["receiptCount"]!!.jsonPrimitive.int)
        assertEquals("090-0000-0000", kept.obj["input"]!!.obj["issuer"]!!.obj["phone"]!!.jsonPrimitive.content)

        // 売上として記帳（後日入金＝売掛金、源泉徴収あり）
        val booked = send(HttpMethod.Post, "$base/$id/book", """{"entryDate":"2026-11-30","payment":"RECEIVABLE"}""", HttpStatusCode.OK)!!
        val entryId = booked.obj["entry"]!!.long("id")
        assertEquals(330_000, booked.obj["entry"]!!.long("amount"))
        val entry = get("/api/companies/1/journal-entries/$entryId").obj
        assertEquals("2026年11月分 開発業務", entry["description"]!!.jsonPrimitive.content)
        assertEquals(listOf(receiptId), entry["receiptIds"]!!.jsonArray.map { it.jsonPrimitive.long })
        val amounts = entry["lines"]!!.jsonArray.map { it.obj["accountName"]!!.jsonPrimitive.content to it.long("amount") }
        assertEquals(listOf("売掛金" to 299_370L, "源泉所得税" to 30_630L, "売上高" to 330_000L), amounts)
        assertEquals("SALES10", entry["lines"]!!.jsonArray.last().obj["taxCode"]!!.jsonPrimitive.content)
        send(HttpMethod.Post, "$base/$id/book", """{"entryDate":"2026-11-30"}""", HttpStatusCode.Conflict)

        // 内容を直して作り直すと、新しい PDF も同じ仕訳にひも付き、古い PDF も残る
        val updated = send(HttpMethod.Put, "$base/$id", body("ST-000002-A", 300_000, withholding = true, version = 1), HttpStatusCode.OK)!!
        assertEquals(false, updated.obj["issued"]!!.jsonPrimitive.boolean)
        send(HttpMethod.Put, "$base/$id", body("ST-000002-A", 300_000, version = 1), HttpStatusCode.Conflict)
        val reissued = send(HttpMethod.Post, "$base/$id/issue", "", HttpStatusCode.OK)!!
        assertEquals(2, reissued.obj["receiptCount"]!!.jsonPrimitive.int)
        assertEquals("090-0000-0000", reissued.obj["input"]!!.obj["issuer"]!!.obj["phone"]!!.jsonPrimitive.content)
        assertEquals(2, get("/api/companies/1/journal-entries/$entryId").obj["receiptIds"]!!.jsonArray.size)

        // 入金（普通預金 / 売掛金）
        val paid = send(HttpMethod.Post, "$base/$id/payment", """{"entryDate":"2026-12-25","account":"BANK"}""", HttpStatusCode.OK)!!
        assertEquals(299_370, paid.obj["paidEntry"]!!.long("amount"))
        send(HttpMethod.Post, "$base/$id/payment", """{"entryDate":"2026-12-25"}""", HttpStatusCode.Conflict)
        // 入金を記録したら、ひも付けを外せない（入金を二重に記録しないため）
        send(HttpMethod.Delete, "$base/$id/entry", "", HttpStatusCode.Conflict)
        assertEquals(paid.obj["paidEntry"]!!.long("id"), get("$base/$id").obj["paidEntry"]!!.long("id"))

        // 別の請求書を、登録済みの売上にひも付ける
        val secondInvoice = send(HttpMethod.Post, base, body("ST-000003-A", 100_000), HttpStatusCode.Created)!!
        assertEquals("03-0000-0000", secondInvoice.obj["input"]!!.obj["issuer"]!!.obj["phone"]!!.jsonPrimitive.content)
        val second = secondInvoice.long("id")
        val accounts = get("/api/companies/1/accounts").jsonArray.associate { it.obj["code"]!!.jsonPrimitive.content to it.long("id") }
        val sale = send(HttpMethod.Post, "/api/companies/1/journal-entries", """
            {"entryDate":"2026-12-10","description":"12月分","partner":"テスト株式会社","lines":[
             {"side":"D","accountId":${accounts["102"]},"amount":110000},
             {"side":"C","accountId":${accounts["401"]},"amount":110000,"taxCode":"SALES10"}]}
        """.trimIndent(), HttpStatusCode.Created)!!.long("id")
        // 売上でない仕訳・ほかの請求書の仕訳は選べない
        send(HttpMethod.Put, "$base/$second/entry", """{"entryId":${paid.obj["paidEntry"]!!.long("id")}}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Put, "$base/$second/entry", """{"entryId":$entryId}""", HttpStatusCode.Conflict)
        val linked = send(HttpMethod.Put, "$base/$second/entry", """{"entryId":$sale}""", HttpStatusCode.OK)!!
        assertEquals(110_000, linked.obj["entry"]!!.long("amount"))
        val secondReceipt = send(HttpMethod.Post, "$base/$second/issue", "", HttpStatusCode.OK)!!.long("receiptId")
        assertEquals(sale, get("/api/companies/1/receipts/$secondReceipt").long("entryId"))
        // 請求書の証憑は、証憑側からは外せない（請求書の画面で外す）
        send(HttpMethod.Delete, "/api/companies/1/receipts/$secondReceipt/entry?entryId=$sale", "", HttpStatusCode.Conflict)
        // 売掛金でない売上には入金の記録は不要
        send(HttpMethod.Post, "$base/$second/payment", """{"entryDate":"2026-12-25"}""", HttpStatusCode.Conflict)
        val unlinked = send(HttpMethod.Delete, "$base/$second/entry", "", HttpStatusCode.OK)!!
        assertEquals(JsonNull, unlinked.obj["entry"])
        assertEquals(JsonNull, get("/api/companies/1/receipts/$secondReceipt").obj["entryId"])

        // 個人の口座への入金は事業主貸（売掛金の消し込みと、入金済みでの記帳の両方）
        suspend fun linesOf(entry: Long) =
            get("/api/companies/1/journal-entries/$entry").obj["lines"]!!.jsonArray.map { it.obj["accountName"]!!.jsonPrimitive.content to it.long("amount") }
        send(HttpMethod.Post, "$base/$second/book", """{"entryDate":"2026-12-10"}""", HttpStatusCode.OK)
        send(HttpMethod.Post, "$base/$second/payment", """{"entryDate":"2026-12-25","account":"UNKNOWN"}""", HttpStatusCode.BadRequest)
        val personal = send(HttpMethod.Post, "$base/$second/payment", """{"entryDate":"2026-12-25","account":"PERSONAL"}""", HttpStatusCode.OK)!!
        assertEquals(listOf("事業主貸" to 110_000L, "売掛金" to 110_000L), linesOf(personal.obj["paidEntry"]!!.long("id")))
        val third = send(HttpMethod.Post, base, body("ST-000005-A", 100_000, withholding = true), HttpStatusCode.Created)!!.long("id")
        val paidNow = send(HttpMethod.Post, "$base/$third/book", """{"entryDate":"2026-12-25","payment":"PERSONAL"}""", HttpStatusCode.OK)!!
        assertEquals(0, paidNow.obj["entry"]!!.long("receivable"))
        assertEquals(listOf("事業主貸" to 99_790L, "源泉所得税" to 10_210L, "売上高" to 110_000L), linesOf(paidNow.obj["entry"]!!.long("id")))
        // 入金日を送ると、売上は請求した日、入金は入金日の2つの仕訳になる（年をまたいでも売上の年は変わらない）
        val fourth = send(HttpMethod.Post, base, body("ST-000006-A", 100_000, withholding = true), HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Post, "$base/$fourth/book", """{"entryDate":"2026-12-31","payment":"PERSONAL","paidOn":"x"}""", HttpStatusCode.BadRequest)
        assertEquals(JsonNull, get("$base/$fourth").obj["entry"])
        val split = send(HttpMethod.Post, "$base/$fourth/book", """{"entryDate":"2026-12-31","payment":"PERSONAL","paidOn":"2027-01-20"}""", HttpStatusCode.OK)!!
        assertEquals("2026-12-31", split.obj["entry"]!!.obj["entryDate"]!!.jsonPrimitive.content)
        assertEquals(listOf("売掛金" to 99_790L, "源泉所得税" to 10_210L, "売上高" to 110_000L), linesOf(split.obj["entry"]!!.long("id")))
        assertEquals("2027-01-20", split.obj["paidEntry"]!!.obj["entryDate"]!!.jsonPrimitive.content)
        assertEquals(listOf("事業主貸" to 99_790L, "売掛金" to 99_790L), linesOf(split.obj["paidEntry"]!!.long("id")))

        // PDF を作っていない請求書は削除できる
        val draft = send(HttpMethod.Post, base, body("ST-000004-A", 1_000), HttpStatusCode.Created)!!.long("id")
        assertEquals(HttpStatusCode.NoContent, http.delete("$base/$draft").status)
        assertEquals(4, get(base).jsonArray.size)
        // ほかの会社からは見えない
        send(HttpMethod.Post, "/api/admin/companies", """{"name":"別の事業"}""", HttpStatusCode.Created)
        assertTrue(get("/api/companies/2/invoices").jsonArray.isEmpty())
        assertEquals(HttpStatusCode.NotFound, status("/api/companies/2/invoices/$id"))
    }

    /** 証憑と請求書の削除: 一覧から消え、「削除済み」で見られ、元に戻せる */
    @Test
    fun deleteAndRestore() = app {
        val c = "/api/companies/1"
        suspend fun ids(path: String) = get("$c/$path").jsonArray.map { it.long("id") }
        suspend fun entry(id: Long) = get("$c/journal-entries/$id").obj
        suspend fun receiptsOf(id: Long) = entry(id).getValue("receiptIds").jsonArray.map { it.jsonPrimitive.long }
        suspend fun delete(path: String, expected: HttpStatusCode = HttpStatusCode.NoContent) = send(HttpMethod.Delete, "$c/$path", "", expected)
        suspend fun restore(path: String, expected: HttpStatusCode) = send(HttpMethod.Post, "$c/$path/restore", "", expected)
        fun deleted(e: JsonObject) = e.getValue("deleted").jsonPrimitive.boolean

        // 受信箱のレシート: 受信箱からも消え、戻すと受信箱にも戻る
        suspend fun inbox(name: String) = http.post("$c/inbox") {
            setBody(io.ktor.client.request.forms.MultiPartFormDataContent(io.ktor.client.request.forms.formData {
                append("file", byteArrayOf(1, 2, 3), Headers.build {
                    append(HttpHeaders.ContentType, "image/png")
                    append(HttpHeaders.ContentDisposition, "filename=\"$name\"")
                })
            }))
        }.let { assertEquals(HttpStatusCode.Created, it.status); Json.parseToJsonElement(it.bodyAsText()) }
        val item = inbox("a.png")
        val r = item.long("receiptId")
        delete("receipts/$r")
        delete("receipts/$r", HttpStatusCode.NotFound)
        assertEquals(emptyList(), ids("receipts"))
        assertEquals(emptyList(), ids("receipts?unlinked=true"))
        assertEquals(emptyList(), ids("inbox"))
        assertEquals(0, get("$c/weekly-report").obj.getValue("receiptsWaiting").jsonPrimitive.int)
        send(HttpMethod.Post, "$c/inbox/${item.long("id")}/dismiss", "", HttpStatusCode.NotFound)
        val trashed = get("$c/receipts?deleted=true").jsonArray.single().obj
        assertEquals(r, trashed.getValue("id").jsonPrimitive.long)
        assertTrue(trashed.getValue("deletedAt") != JsonNull && trashed.getValue("deletedBy") != JsonNull)
        assertEquals(false, trashed.getValue("linkable").jsonPrimitive.boolean)
        assertEquals(HttpStatusCode.OK, status("$c/receipts/$r/file"))
        restore("receipts/$r", HttpStatusCode.NoContent)
        restore("receipts/$r", HttpStatusCode.NotFound)
        assertEquals(listOf(r), ids("receipts"))
        assertEquals(listOf(item.long("id")), ids("inbox"))

        // 取引にひも付いた証憑: 取引は残り、戻すと同じ取引に付く
        val accounts = get("$c/accounts").jsonArray.associate { it.obj["code"]!!.jsonPrimitive.content to it.long("id") }
        val sale = send(HttpMethod.Post, "$c/journal-entries", """
            {"entryDate":"2026-12-10","description":"売上","lines":[{"side":"D","accountId":${accounts["102"]},"amount":1100},
             {"side":"C","accountId":${accounts["401"]},"amount":1100,"taxCode":"SALES10"}]}""", HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Put, "$c/receipts/$r/entry", """{"entryId":$sale}""", HttpStatusCode.NoContent)
        delete("receipts/$r")
        assertEquals(false, deleted(entry(sale)))
        assertEquals(emptyList(), receiptsOf(sale))
        send(HttpMethod.Put, "$c/receipts/$r/entry", """{"entryId":$sale}""", HttpStatusCode.NotFound)
        send(HttpMethod.Delete, "$c/receipts/$r/entry?entryId=$sale", "", HttpStatusCode.NotFound)
        restore("receipts/$r", HttpStatusCode.NoContent)
        assertEquals(listOf(r), receiptsOf(sale))
        delete("receipts/$r")

        // 請求書: PDF も一緒に消え、番号を使い直せる
        fun body(no: String, version: Int? = null) =
            """{"version":$version,"invoice":{"invoiceNo":"$no","issueDate":"2026-12-31","clientName":"A社","items":[{"name":"開発","amount":1000}]}}"""
        send(HttpMethod.Put, "$c/invoice-issuer", """{"name":"テスト事業"}""", HttpStatusCode.OK)
        val a = send(HttpMethod.Post, "$c/invoices", body("0001"), HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Put, "$c/invoices/$a/entry", """{"entryId":$sale}""", HttpStatusCode.OK)
        val first = send(HttpMethod.Post, "$c/invoices/$a/issue", "", HttpStatusCode.OK)!!
        val old = first.long("receiptId")
        delete("receipts/$old", HttpStatusCode.Conflict) // 最新の PDF は請求書ごと
        send(HttpMethod.Put, "$c/invoices/$a", body("0001", first.long("version").toInt()), HttpStatusCode.OK)
        val pdf = send(HttpMethod.Post, "$c/invoices/$a/issue", "", HttpStatusCode.OK)!!.long("receiptId")
        delete("receipts/$old") // 古い PDF は1つだけ消せる
        delete("invoices/$a", HttpStatusCode.Conflict) // 画面が知らない売上の記帳があれば消さない
        delete("invoices/$a?entryIds=$sale")
        delete("invoices/$a?entryIds=$sale", HttpStatusCode.NotFound)
        assertEquals(false, deleted(entry(sale)))
        assertEquals(emptyList(), receiptsOf(sale))
        assertEquals(emptyList(), ids("invoices"))
        val gone = get("$c/invoices?deleted=true").jsonArray.single()
        assertEquals(pdf, gone.long("receiptId"))
        restore("receipts/$pdf", HttpStatusCode.Conflict)
        restore("receipts/$old", HttpStatusCode.Conflict)
        send(HttpMethod.Post, "$c/invoices/$a/issue", "", HttpStatusCode.NotFound)
        send(HttpMethod.Put, "$c/invoices/$a", body("0001", gone.long("version").toInt()), HttpStatusCode.NotFound)
        assertEquals("0001", get("$c/invoices/next-number").obj.getValue("invoiceNo").jsonPrimitive.content)

        // 同じ番号・同じ売上で作り直したあとは、番号が重なるので戻せない。番号が空けば、売上のひも付けなしで戻る
        val b = send(HttpMethod.Post, "$c/invoices", body("0001"), HttpStatusCode.Created)!!
        send(HttpMethod.Put, "$c/invoices/${b.long("id")}/entry", """{"entryId":$sale}""", HttpStatusCode.OK)
        restore("invoices/$a", HttpStatusCode.Conflict)
        send(HttpMethod.Put, "$c/invoices/${b.long("id")}", body("0002", 1), HttpStatusCode.OK)
        val back = restore("invoices/$a", HttpStatusCode.OK)!!.obj
        assertEquals(JsonNull, back["entry"])
        assertEquals(JsonNull, back["deletedAt"])
        assertEquals(pdf, back.getValue("receiptId").jsonPrimitive.long)
        assertEquals(1, back.getValue("receiptCount").jsonPrimitive.int) // 先に1つだけ消した PDF は戻らない
        assertEquals(listOf(pdf), ids("receipts"))

        // 売上と入金の仕訳も一緒に削除する
        val booked = send(HttpMethod.Post, "$c/invoices/$a/book", """{"entryDate":"2026-12-31","payment":"PERSONAL","paidOn":"2027-01-20"}""", HttpStatusCode.OK)!!.obj
        val entries = listOf("entry", "paidEntry").map { booked.getValue(it).long("id") }
        delete("invoices/$a?withEntries=true&entryIds=${entries[0]}", HttpStatusCode.Conflict)
        // 請求書だけ消して同じ売上にひも付け直すと、記録済みの入金も引き継ぐ
        delete("invoices/$a?entryIds=${entries.joinToString(",")}")
        val remade = send(HttpMethod.Post, "$c/invoices", body("0001"), HttpStatusCode.Created)!!.long("id")
        val relinked = send(HttpMethod.Put, "$c/invoices/$remade/entry", """{"entryId":${entries[0]}}""", HttpStatusCode.OK)!!.obj
        assertEquals(entries[1], relinked.getValue("paidEntry").long("id"))
        send(HttpMethod.Post, "$c/invoices/$remade/payment", """{"entryDate":"2027-01-20"}""", HttpStatusCode.Conflict)
        // 引き継いだ入金は、ひも付けを外しても、元の請求書を戻しても残る
        assertEquals(JsonNull, send(HttpMethod.Delete, "$c/invoices/$remade/entry", "", HttpStatusCode.OK)!!.obj["paidEntry"])
        send(HttpMethod.Put, "$c/invoices/$remade/entry", """{"entryId":${entries[0]}}""", HttpStatusCode.OK)
        delete("invoices/$remade?withEntries=true&entryIds=${entries.joinToString(",")}")
        assertEquals(listOf(true, true), entries.map { deleted(entry(it)) })
        assertEquals(false, deleted(entry(sale)))
        // 送った請求書の番号は、削除しても次の番号としてすすめない
        delete("invoices/${b.long("id")}?entryIds=$sale")
        assertEquals("0001", get("$c/invoices/next-number").obj.getValue("invoiceNo").jsonPrimitive.content)
        val sent = send(HttpMethod.Post, "$c/invoices", body("0005"), HttpStatusCode.Created)!!
        send(HttpMethod.Put, "$c/invoices/${sent.long("id")}/sent", """{"version":1}""", HttpStatusCode.OK)
        delete("invoices/${sent.long("id")}")
        assertEquals("0006", get("$c/invoices/next-number").obj.getValue("invoiceNo").jsonPrimitive.content)

        assertEquals("0006", get("$c/invoices/next-number?prefer=0005").obj.getValue("invoiceNo").jsonPrimitive.content)
        assertEquals("2026-12", get("$c/invoices/next-number?prefer=2026-12").obj.getValue("invoiceNo").jsonPrimitive.content)

        // すすめたい番号が、続きの番号としても使われているときは、その次へ進む
        val numbers = listOf("2026-12", "2026-11").map { send(HttpMethod.Post, "$c/invoices", body(it), HttpStatusCode.Created)!!.long("id") }
        assertEquals("2026-13", get("$c/invoices/next-number?prefer=2026-12").obj.getValue("invoiceNo").jsonPrimitive.content)
        numbers.forEach { delete("invoices/$it") }

        // 作り直した請求書で記録した入金は、それを消して元の請求書を戻したときに引き継ぐ
        val first1 = send(HttpMethod.Post, "$c/invoices", body("A-1"), HttpStatusCode.Created)!!.long("id")
        val sale1 = send(HttpMethod.Post, "$c/invoices/$first1/book", """{"entryDate":"2026-12-31"}""", HttpStatusCode.OK)!!.obj.getValue("entry").long("id")
        delete("invoices/$first1?entryIds=$sale1")
        val again = send(HttpMethod.Post, "$c/invoices", body("A-2"), HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Put, "$c/invoices/$again/entry", """{"entryId":$sale1}""", HttpStatusCode.OK)
        val payment = send(HttpMethod.Post, "$c/invoices/$again/payment", """{"entryDate":"2027-01-20"}""", HttpStatusCode.OK)!!.obj.getValue("paidEntry").long("id")
        send(HttpMethod.Delete, "$c/invoices/$again/entry", "", HttpStatusCode.Conflict) // 自分で記録した入金は、先に消す
        delete("invoices/$again?entryIds=$sale1,$payment")
        assertEquals(payment, restore("invoices/$first1", HttpStatusCode.OK)!!.obj.getValue("paidEntry").long("id"))

        // ほかの会社からは消せない
        val other = send(HttpMethod.Post, "/api/admin/companies", """{"name":"別の会社"}""", HttpStatusCode.Created)!!.long("id")
        send(HttpMethod.Delete, "/api/companies/$other/receipts/$r", "", HttpStatusCode.NotFound)
        send(HttpMethod.Post, "/api/companies/$other/receipts/$r/restore", "", HttpStatusCode.NotFound)
        send(HttpMethod.Post, "/api/companies/$other/invoices/$a/restore", "", HttpStatusCode.NotFound)
    }

    /** 今週のしごと: 買う物・期限のある用事 */
    @Test
    fun errands() = app {
        val base = "/api/companies/1/errands"
        suspend fun titles() = get(base).jsonArray.map { it.obj.getValue("title").jsonPrimitive.content }
        val ink = send(HttpMethod.Post, base, """{"kind":"BUY","title":" インク ","url":"https://example.com/ink"}""", HttpStatusCode.Created)!!
        assertEquals("インク", ink.obj.getValue("title").jsonPrimitive.content)
        val tax = send(HttpMethod.Post, base, """{"kind":"DEADLINE","title":"保険の更新","dueOn":"2027-01-20"}""", HttpStatusCode.Created)!!
        assertEquals(listOf("保険の更新", "インク"), titles())
        send(HttpMethod.Post, base, """{"kind":"BUY","title":"  "}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Post, base, """{"kind":"BUY","title":"x","url":"javascript:alert(1)"}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Post, base, """{"kind":"DEADLINE","title":"期限なし"}""", HttpStatusCode.BadRequest)
        send(HttpMethod.Post, base, """{"kind":"OTHER","title":"x"}""", HttpStatusCode.BadRequest)

        send(HttpMethod.Post, "$base/${ink.long("id")}/done", """{"receiptId":999}""", HttpStatusCode.NotFound)
        send(HttpMethod.Post, "$base/${ink.long("id")}/done", "{}", HttpStatusCode.OK)
        send(HttpMethod.Post, "$base/${ink.long("id")}/done", "{}", HttpStatusCode.Conflict)
        assertEquals(HttpStatusCode.Conflict, http.delete("$base/${ink.long("id")}").status)
        assertEquals(listOf("保険の更新"), titles())
        send(HttpMethod.Post, "$base/${ink.long("id")}/reopen", "", HttpStatusCode.OK)
        assertEquals(HttpStatusCode.NoContent, http.delete("$base/${tax.long("id")}").status)
        assertEquals(listOf("インク"), titles())

        // ほかの会社の用事は見えず、触れない
        val other = send(HttpMethod.Post, "/api/admin/companies", """{"name":"別の会社"}""", HttpStatusCode.Created)!!.long("id")
        assertEquals(0, get("/api/companies/$other/errands").jsonArray.size)
        send(HttpMethod.Post, "/api/companies/$other/errands/${ink.long("id")}/done", "{}", HttpStatusCode.NotFound)
    }

    /** 今週のしごと: 前の月の請求書から翌月分の下書きを1枚だけ作る */
    @Test
    fun nextMonthInvoiceDraft() = app {
        val base = "/api/companies/1/invoices"
        fun body(no: String) = """{"invoice":{"invoiceNo":"$no","issueDate":"2026-11-30","clientName":"テスト株式会社","items":[{"name":"開発業務","amount":1000}]}}"""
        suspend fun nextCreated(id: Long) = get("$base/$id").obj.getValue("nextCreated").jsonPrimitive.boolean
        val id = send(HttpMethod.Post, base, body("0001"), HttpStatusCode.Created)!!.long("id")
        assertEquals(false, nextCreated(id))
        // 番号の重なりなどで作れなかったときは、作ったことにしない
        send(HttpMethod.Post, "$base/$id/next", body("0001"), HttpStatusCode.Conflict)
        assertEquals(false, nextCreated(id))
        val next = send(HttpMethod.Post, "$base/$id/next", body("0002"), HttpStatusCode.Created)!!.long("id")
        assertEquals(true, nextCreated(id))
        send(HttpMethod.Post, "$base/$id/next", body("0003"), HttpStatusCode.Conflict)
        // 下書きを消したら、もう一度作れる
        assertEquals(HttpStatusCode.NoContent, http.delete("$base/$next").status)
        assertEquals(false, nextCreated(id))
        val skipped = send(HttpMethod.Put, "$base/$id/next-skip", """{"month":"2026-12"}""", HttpStatusCode.OK)!!
        assertEquals("2026-12", skipped.obj.getValue("nextSkippedMonth").jsonPrimitive.content)
        send(HttpMethod.Put, "$base/$id/next-skip", """{"month":"2026-13"}""", HttpStatusCode.BadRequest)
        // 作らない月があっても、その次の月の分は作れる
        assertEquals(JsonNull, send(HttpMethod.Put, "$base/$id/next-skip", """{"month":null}""", HttpStatusCode.OK)!!.obj.getValue("nextSkippedMonth"))
        send(HttpMethod.Post, "$base/$id/next", body("0004"), HttpStatusCode.Created)
    }

    /** 面倒を減らす: 書く → AI の案 → 選ぶ → 切り替え終わり */
    @Test
    fun chores() {
        var answer: () -> List<ChoreProposal> = { throw AiFailedException("AIに接続できませんでした") }
        var asked: List<String>? = null
        val fake = object : ChoreAdvisor {
            override fun propose(chore: String, seen: List<String>): List<ChoreProposal> {
                asked = seen
                return answer()
            }
        }
        app(advisor = fake) {
            val base = "/api/companies/1/chores"
            send(HttpMethod.Post, base, """{"body":"  "}""", HttpStatusCode.BadRequest)
            val id = send(HttpMethod.Post, base, """{"body":" インクの注文 "}""", HttpStatusCode.Created)!!.long("id")
            suspend fun current() = get(base).jsonArray.single().obj
            suspend fun propose(): JsonObject {
                send(HttpMethod.Post, "$base/$id/propose", "", HttpStatusCode.Accepted)
                repeat(100) {
                    if (!current().getValue("thinking").jsonPrimitive.boolean) return current()
                    Thread.sleep(20)
                }
                error("案が出ません")
            }
            // AI が失敗しても、書いた文は残る
            assertEquals("AIに接続できませんでした", propose().getValue("error").jsonPrimitive.content)
            assertEquals(JsonNull, current().getValue("proposals"))
            answer = { throw IllegalArgumentException("何の注文か書いてください") }
            assertEquals("何の注文か書いてください", propose().getValue("error").jsonPrimitive.content)
            send(HttpMethod.Post, "$base/$id/done", "", HttpStatusCode.Conflict)

            answer = { listOf(ChoreProposal("定期便にする", "注文がいらなくなります", listOf("申し込む"), true), ChoreProposal("まとめて買う", "回数が減ります")) }
            assertEquals(JsonNull, propose().getValue("error"))
            // 考えている間は、二重に聞いたり書き直したりできない
            val gate = java.util.concurrent.CountDownLatch(1)
            answer = { gate.await(); listOf(ChoreProposal("棚に予備を置く", "切れなくなります"), ChoreProposal("まとめて買う", "重複")) }
            send(HttpMethod.Post, "$base/$id/propose", "", HttpStatusCode.Accepted)
            send(HttpMethod.Post, "$base/$id/propose", "", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/$id", """{"body":"x"}""", HttpStatusCode.Conflict)
            gate.countDown()
            while (current().getValue("thinking").jsonPrimitive.boolean) Thread.sleep(20)
            // 前の案を伝え、前の案も残す
            assertEquals(listOf("定期便にする", "まとめて買う"), asked)
            assertEquals(listOf("棚に予備を置く", "まとめて買う", "定期便にする"), current().getValue("proposals").jsonArray.map { it.obj.getValue("title").jsonPrimitive.content })
            send(HttpMethod.Put, "$base/$id/choice", """{"title":"前の案"}""", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/$id/choice", """{"title":"まとめて買う"}""", HttpStatusCode.OK)
            assertEquals(1, current().getValue("chosen").jsonPrimitive.int)
            // ほかの人が選んだ方法を、古い画面から上書きしない
            send(HttpMethod.Put, "$base/$id/choice", """{"title":"定期便にする"}""", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/$id", """{"body":"x"}""", HttpStatusCode.Conflict)
            // 選んだ後は案を出し直さない
            send(HttpMethod.Post, "$base/$id/propose", "", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/$id/choice", """{"title":null}""", HttpStatusCode.OK)
            assertEquals(JsonNull, current().getValue("chosen"))
            send(HttpMethod.Put, "$base/$id/choice", """{"title":"定期便にする"}""", HttpStatusCode.OK)
            send(HttpMethod.Post, "$base/$id/done", "", HttpStatusCode.OK)
            send(HttpMethod.Put, "$base/$id/choice", """{"title":null}""", HttpStatusCode.Conflict)
            send(HttpMethod.Post, "$base/$id/reopen", "", HttpStatusCode.OK)

            val other = send(HttpMethod.Post, "/api/admin/companies", """{"name":"別の会社"}""", HttpStatusCode.Created)!!.long("id")
            assertEquals(0, get("/api/companies/$other/chores").jsonArray.size)
            send(HttpMethod.Post, "/api/companies/$other/chores/$id/propose", "", HttpStatusCode.NotFound)
            send(HttpMethod.Put, "$base/$id/choice", """{"title":null}""", HttpStatusCode.OK)
            val rewritten = send(HttpMethod.Put, "$base/$id", """{"body":" 紙の注文 "}""", HttpStatusCode.OK)!!.obj
            assertEquals("紙の注文", rewritten.getValue("body").jsonPrimitive.content)
            assertEquals(JsonNull, rewritten.getValue("proposals"))
            assertEquals(HttpStatusCode.NoContent, http.delete("$base/$id").status)

            val reward = "/api/companies/1/monthly-reward"
            assertEquals(JsonNull, get(reward).obj.getValue("amount"))
            send(HttpMethod.Put, reward, """{"amount":0}""", HttpStatusCode.BadRequest)
            send(HttpMethod.Put, reward, """{"amount":12000}""", HttpStatusCode.OK)
            assertEquals(12000, get(reward).obj.getValue("amount").jsonPrimitive.int)
            assertEquals(JsonNull, get("/api/companies/$other/monthly-reward").obj.getValue("amount"))
        }
        app { // AI がないとき
            val id = send(HttpMethod.Post, "/api/companies/1/chores", """{"body":"x"}""", HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Post, "/api/companies/1/chores/$id/propose", "", HttpStatusCode.ServiceUnavailable)
        }
    }

    /** 今週の報告: 結果と、会社管理者が決めること */
    @Test
    fun weeklyReport() {
        val advisor = object : ChoreAdvisor {
            override fun propose(chore: String, seen: List<String>) =
                listOf(ChoreProposal("定期便にする", "x", needsApproval = true), ChoreProposal("まとめて買う", "x"))
        }
        app(advisor = advisor) {
            val base = "/api/companies/1"
            val admin = http
            send(HttpMethod.Post, "$base/members", """{"loginId":"tantou","role":"ACCOUNTANT","displayName":"担当","password":"tantou-pass-1"}""", HttpStatusCode.Created)
            val staff = login("tantou", "tantou-pass-1")
            val today = LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))

            // 買い物と期限
            http = staff
            val ink = send(HttpMethod.Post, "$base/errands", """{"kind":"BUY","title":"インク"}""", HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Post, "$base/errands", """{"kind":"BUY","title":"封筒"}""", HttpStatusCode.Created)
            val domain = send(HttpMethod.Post, "$base/errands", """{"kind":"DEADLINE","title":"ドメイン","dueOn":"${today.plusDays(30)}"}""", HttpStatusCode.Created)!!.long("id")
            send(HttpMethod.Post, "$base/errands", """{"kind":"DEADLINE","title":"先の用事","dueOn":"${today.plusDays(31)}"}""", HttpStatusCode.Created)
            send(HttpMethod.Post, "$base/errands/$ink/done", "{}", HttpStatusCode.OK)
            suspend fun report() = get("$base/weekly-report").obj
            suspend fun titles(key: String) = report().getValue(key).jsonArray.map { if (it is JsonObject) it.getValue("title").jsonPrimitive.content else it.jsonPrimitive.content }
            assertEquals(listOf("インク"), titles("bought"))
            assertEquals(listOf("封筒"), titles("toBuy"))
            // 知らせた後も、頼んだ人が済ませるまで報告に残る
            send(HttpMethod.Post, "$base/errands/$domain/done", "{}", HttpStatusCode.OK)
            assertEquals(listOf("ドメイン"), titles("deadlines"))
            send(HttpMethod.Post, "$base/errands/$ink/settle", "", HttpStatusCode.BadRequest)
            send(HttpMethod.Post, "$base/errands/$domain/settle", "", HttpStatusCode.OK)
            assertEquals(emptyList(), titles("deadlines"))
            send(HttpMethod.Post, "$base/errands/$domain/unsettle", "", HttpStatusCode.OK)
            assertEquals(listOf("ドメイン"), titles("deadlines"))

            // 請求書: 会社管理者が OK するまで「送った」にできない
            fun body(amount: Int, version: Int? = null) = """{"version":$version,"invoice":{"invoiceNo":"1","issueDate":"2026-12-31","clientName":"A社","items":[{"name":"開発","amount":$amount}]}}"""
            val inv = send(HttpMethod.Post, "$base/invoices", body(1000), HttpStatusCode.Created)!!.long("id")
            suspend fun flag(key: String) = get("$base/invoices/$inv").obj.getValue(key).jsonPrimitive.boolean
            suspend fun version() = get("$base/invoices/$inv").long("version")
            val v1 = version()
            send(HttpMethod.Put, "$base/invoices/$inv/send-approval", """{"version":$v1}""", HttpStatusCode.Forbidden)
            send(HttpMethod.Put, "$base/invoices/$inv/sent", """{"version":$v1}""", HttpStatusCode.Conflict)
            http = admin
            send(HttpMethod.Put, "$base/invoices/$inv/send-approval", """{"version":$v1}""", HttpStatusCode.OK)
            // 内容を直したら、もう一度聞く
            send(HttpMethod.Put, "$base/invoices/$inv", body(2000, v1.toInt()), HttpStatusCode.OK)
            assertEquals(false, flag("sendApproved"))
            send(HttpMethod.Put, "$base/invoices/$inv/send-approval", """{"version":$v1}""", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/invoices/$inv/send-approval", """{"version":${version()}}""", HttpStatusCode.OK)
            // PDF を作るときに発行元が入っても、答えは残る
            send(HttpMethod.Put, "$base/invoice-issuer", """{"name":"テスト事業"}""", HttpStatusCode.OK)
            val before = version()
            send(HttpMethod.Post, "$base/invoices/$inv/issue", "", HttpStatusCode.OK)
            assertEquals(before + 1, version())
            assertEquals(true, flag("sendApproved"))
            http = staff
            send(HttpMethod.Put, "$base/invoices/$inv/sent", """{"version":${version()}}""", HttpStatusCode.OK)
            assertEquals(true, flag("sent"))
            send(HttpMethod.Put, "$base/invoices/$inv/sent", """{"version":${version()},"value":false}""", HttpStatusCode.OK)
            assertEquals(false, flag("sent"))

            // 送ったと記録した後に PDF を作っても、もう一度聞かない
            http = admin
            val inv2 = send(HttpMethod.Post, "$base/invoices", body(1000).replace("\"1\"", "\"2\""), HttpStatusCode.Created)!!.obj
            send(HttpMethod.Put, "$base/invoice-issuer", """{"name":"新しい名前"}""", HttpStatusCode.OK)
            send(HttpMethod.Put, "$base/invoices/${inv2.long("id")}/sent", """{"version":${inv2.long("version")}}""", HttpStatusCode.OK)
            assertEquals(true, send(HttpMethod.Post, "$base/invoices/${inv2.long("id")}/issue", "", HttpStatusCode.OK)!!.obj.getValue("sent").jsonPrimitive.boolean)
            // 知らせる前の用事を済ませて取り消したら、担当の人の一覧にも戻る
            val far = get("$base/errands").jsonArray.first { it.obj.getValue("title").jsonPrimitive.content == "先の用事" }.long("id")
            send(HttpMethod.Post, "$base/errands/$far/settle", "", HttpStatusCode.OK)
            assertEquals(false, get("$base/errands").jsonArray.any { it.long("id") == far })
            send(HttpMethod.Post, "$base/errands/$far/unsettle", "", HttpStatusCode.OK)
            assertEquals(true, get("$base/errands").jsonArray.any { it.long("id") == far })
            http = staff

            // 面倒を減らす: OK がいる方法は、返事が来るまで切り替え終わりにできない
            val chore = send(HttpMethod.Post, "$base/chores", """{"body":"x"}""", HttpStatusCode.Created)!!.long("id")
            suspend fun current() = get("$base/chores").jsonArray.single().obj
            send(HttpMethod.Post, "$base/chores/$chore/propose", "", HttpStatusCode.Accepted)
            while (current().getValue("thinking").jsonPrimitive.boolean) Thread.sleep(20)
            val choose = """{"title":"定期便にする"}"""
            send(HttpMethod.Put, "$base/chores/$chore/choice", choose, HttpStatusCode.OK)
            send(HttpMethod.Post, "$base/chores/$chore/done", "", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/chores/$chore/answer", """{"title":"定期便にする","ok":true}""", HttpStatusCode.Forbidden)
            http = admin
            send(HttpMethod.Put, "$base/chores/$chore/answer", """{"title":"まとめて買う","ok":true}""", HttpStatusCode.Conflict)
            send(HttpMethod.Put, "$base/chores/$chore/answer", """{"title":"定期便にする","ok":false}""", HttpStatusCode.OK)
            assertEquals(JsonNull, current().getValue("chosen"))
            http = staff
            send(HttpMethod.Put, "$base/chores/$chore/choice", choose, HttpStatusCode.OK)
            assertEquals(false, current().getValue("approved").jsonPrimitive.boolean)
            http = admin
            send(HttpMethod.Put, "$base/chores/$chore/answer", """{"title":"定期便にする","ok":true}""", HttpStatusCode.OK)
            http = staff
            // 同じ方法をもう一度押しても、もらった OK は消えない
            send(HttpMethod.Put, "$base/chores/$chore/choice", choose, HttpStatusCode.OK)
            send(HttpMethod.Post, "$base/chores/$chore/done", "", HttpStatusCode.OK)
        }
    }
}

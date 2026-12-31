package jp.aoiro.keiri

import jp.aoiro.keiri.ai.AccountChoice
import jp.aoiro.keiri.ai.AiFailedException
import jp.aoiro.keiri.ai.InboxWorker
import jp.aoiro.keiri.ai.AiUnavailableException
import jp.aoiro.keiri.ai.ChatAssistant
import jp.aoiro.keiri.ai.ChoreAdvisor
import jp.aoiro.keiri.ai.ClaudeChatAssistant
import jp.aoiro.keiri.ai.ClaudeChoreAdvisor
import jp.aoiro.keiri.ai.ClaudePreviousReturnAnalyzer
import jp.aoiro.keiri.ai.ClaudeReceiptAnalyzer
import jp.aoiro.keiri.ai.ClaudeStructured
import jp.aoiro.keiri.ai.PreviousReturnAnalyzer
import jp.aoiro.keiri.ai.ReceiptAnalyzer

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import jp.aoiro.keiri.db.*
import jp.aoiro.keiri.auth.*
import jp.aoiro.keiri.routes.*
import jp.aoiro.keiri.domain.ValidationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.postgresql.util.PSQLException
import java.nio.file.Path
import java.time.format.DateTimeParseException

@Serializable
data class ErrorResponse(val errors: List<String>)

class Services(
    private val db: Database,
    private val storage: FileStorage,
    val receiptAnalyzer: ReceiptAnalyzer? = null,
    val previousReturnAnalyzer: PreviousReturnAnalyzer? = null,
    val chatAssistant: ChatAssistant? = null,
    val choreAdvisor: ChoreAdvisor? = null,
) {
    val accounts = AccountRepository(db)
    val users = UserRepository(db)
    val companies = CompanyRepository(db, users)

    /** AI に選ばせる経費の科目（事業主貸などは除く） */
    fun expenseChoices(): List<AccountChoice> = accounts.list()
        .filter { it.active && it.category == "EXPENSE" && it.code != "511" }
        .map { AccountChoice(it.code, it.name) }

    /** 受信箱のレシートを裏で読み取る。AI が無効なら null（受信箱は手入力で使える） */
    val inboxWorker: InboxWorker? = receiptAnalyzer?.let { InboxWorker(db, storage, it, ::expenseChoices) }

    /** 1つの会社の帳簿だけを扱うリポジトリ群。すべての読み書きに company_id の条件が付く */
    fun forCompany(companyId: Int) = CompanyServices(db, storage, companyId)

    /** AI が無効なときに、読み取り待ち・読み取り中のまま残った受信箱を確認待ちにする */
    fun releaseInboxWithoutAi() {
        db.tx { update("update receipt_inbox set status = 'READY', updated_at = now() where status in ('PENDING', 'ANALYZING')") }
    }

    /** 最初の起動時（ユーザーが1人もいないとき）に、APP_USERNAME / APP_PASSWORD でシステム管理者を作る */
    fun bootstrap(config: AppConfig, log: org.slf4j.Logger) {
        if (users.count() > 0) return
        val loginId = config.username?.takeIf { it.isNotBlank() }
        val password = config.password?.takeIf { it.isNotEmpty() }
        if (loginId == null || password == null) {
            log.warn("ユーザーがいません。APP_USERNAME と APP_PASSWORD を設定して起動すると、システム管理者が作られます")
            return
        }
        try {
            users.createBootstrapAdmin(loginId, password)
        } catch (e: IllegalArgumentException) {
            log.error("システム管理者を作れませんでした: ${e.message}（.env を直して再起動してください）")
            return
        }
        log.info("システム管理者「{}」を作成し、既存の会社の会社管理者にしました", normalizeLoginId(loginId))
    }
}

class CompanyServices(db: Database, storage: FileStorage, val companyId: Int) {
    val equipment = EquipmentRepository(db, companyId)
    val journals = JournalRepository(db, equipment, companyId)
    val receipts = ReceiptRepository(db, storage, companyId)
    val reports = ReportRepository(db, companyId)
    val fixedAssets = FixedAssetRepository(db, companyId)
    val imports = ImportRepository(db, journals, companyId)
    val household = HouseholdRepository(db, journals, companyId)
    val statements = StatementRepository(db, reports, fixedAssets, journals, household, companyId)
    val inbox = InboxRepository(db, receipts, journals, equipment, companyId)
    val taxReturns = TaxReturnRepository(db, statements, reports, fixedAssets, household, companyId)
    val invoices = InvoiceRepository(db, receipts, journals, companyId)
    val monthlyPayments = MonthlyPaymentRepository(db, companyId)
    val errands = ErrandRepository(db, companyId)
    val chores = ChoreRepository(db, companyId)
    val weeklyReport = WeeklyReportRepository(db, errands, companyId)
}

/**
 * username / password は最初のシステム管理者を作るときだけ使う（ユーザーが1人もいないとき）。
 * secureCookie は HTTPS で公開するとき true にする。
 */
data class AppConfig(val username: String? = null, val password: String? = null, val secureCookie: Boolean = false)

fun main() {
    val env = System.getenv()
    val db = Database.connect(
        url = env["DB_URL"] ?: "jdbc:postgresql://localhost:5432/keiri",
        user = env["DB_USER"] ?: "keiri",
        password = env["DB_PASSWORD"] ?: "keiri",
    )
    val storage = LocalFileStorage(Path.of(env["RECEIPT_DIR"] ?: "./data/receipts"))
    val config = AppConfig(
        username = env["APP_USERNAME"],
        password = env["APP_PASSWORD"],
        secureCookie = env["COOKIE_SECURE"] == "true",
    )
    // ANTHROPIC_API_KEY があるときだけ、レシートのAI読み取りと「AIに質問」「面倒を減らす」の案を有効にする
    val claude = env["ANTHROPIC_API_KEY"]?.takeIf { it.isNotBlank() }?.let {
        ClaudeStructured(
            apiKey = it,
            model = env["AI_MODEL"]?.takeIf { m -> m.isNotBlank() } ?: ClaudeReceiptAnalyzer.DEFAULT_MODEL,
            baseUrl = env["ANTHROPIC_BASE_URL"]?.takeIf { u -> u.isNotBlank() },
        )
    }
    embeddedServer(Netty, port = env["PORT"]?.toInt() ?: 8080, host = "0.0.0.0") {
        module(
            Services(
                db, storage, claude?.let(::ClaudeReceiptAnalyzer), claude?.let(::ClaudePreviousReturnAnalyzer),
                claude?.let { ClaudeChatAssistant(it) }, claude?.let(::ClaudeChoreAdvisor),
            ),
            config,
        )
    }.start(wait = true)
}

fun Application.module(services: Services, config: AppConfig) {
    install(CallLogging)
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true }) }
    install(StatusPages) {
        exception<ValidationException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.errors)) }
        exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf(e.message ?: "入力が不正です"))) }
        exception<BadRequestException> { call, e ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf("リクエストの形式が正しくありません: ${e.rootCause().message}")))
        }
        exception<DateTimeParseException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf("日付が正しくありません: ${e.parsedString}"))) }
        exception<NumberFormatException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf("数値が正しくありません"))) }
        exception<PSQLException> { call, e ->
            when (e.sqlState) {
                // 外部キー違反: 存在しない科目・税区分・仕訳の指定
                "23503" -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf("存在しない科目・税区分・仕訳が指定されています")))
                // 一意制約違反（同じ明細の同時取込など）
                "23505" -> call.respond(HttpStatusCode.Conflict, ErrorResponse(listOf("同じデータが既に登録されています（明細の二重取込など）")))
                // CHECK 制約違反
                "23514" -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(listOf("入力値が制約に違反しています")))
                else -> {
                    call.application.environment.log.error("Database error", e)
                    call.respond(HttpStatusCode.InternalServerError, ErrorResponse(listOf("サーバーエラーが発生しました")))
                }
            }
        }
        exception<AiUnavailableException> { call, e -> call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(listOf(e.message!!))) }
        exception<AiFailedException> { call, e ->
            call.application.environment.log.warn("AI analysis failed: ${e.message}", e.cause)
            call.respond(HttpStatusCode.BadGateway, ErrorResponse(listOf(e.message!!)))
        }
        exception<ConflictException> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorResponse(listOf(e.message!!))) }
        exception<NotFoundException> { call, e -> call.respond(HttpStatusCode.NotFound, ErrorResponse(listOf(e.message!!))) }
        exception<UnauthorizedException> { call, e -> call.respond(HttpStatusCode.Unauthorized, ErrorResponse(listOf(e.message!!))) }
        exception<ForbiddenException> { call, e -> call.respond(HttpStatusCode.Forbidden, ErrorResponse(listOf(e.message!!))) }
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Unhandled error", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(listOf("サーバーエラーが発生しました")))
        }
    }
    // 他のサイトからの書き込み（CSRF）を防ぐ。Cookie の SameSite=Strict に加え、画面からの呼び出しにだけ付くヘッダーを確認する
    install(CsrfHeaderCheck)
    services.bootstrap(config, environment.log)
    val worker = services.inboxWorker
    if (worker != null) {
        worker.start()
        monitor.subscribe(ApplicationStopped) { worker.close() }
    } else {
        // AI を止めたときは、読み取り待ちのものを手入力できるようにする
        services.releaseInboxWithoutAi()
    }
    routing {
        get("/health") { call.respondText("ok") }
        route("/api") {
            authRoutes(services, config)
            requireLogin(services.users) {
                meRoutes(services)
                route("/admin") { superAdminOnly { adminRoutes(services) } }
                companyScope(services) {
                    apiRoutes(services)
                    companyAdminRoutes(services)
                }
            }
        }
    }
}

private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()

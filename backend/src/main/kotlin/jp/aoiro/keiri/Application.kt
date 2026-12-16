package jp.aoiro.keiri

import jp.aoiro.keiri.ai.AiFailedException
import jp.aoiro.keiri.ai.AiUnavailableException
import jp.aoiro.keiri.ai.ClaudePreviousReturnAnalyzer
import jp.aoiro.keiri.ai.ClaudeReceiptAnalyzer
import jp.aoiro.keiri.ai.ClaudeStructured
import jp.aoiro.keiri.ai.PreviousReturnAnalyzer
import jp.aoiro.keiri.ai.ReceiptAnalyzer

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import jp.aoiro.keiri.db.*
import jp.aoiro.keiri.domain.ValidationException
import jp.aoiro.keiri.routes.apiRoutes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.postgresql.util.PSQLException
import java.nio.file.Path
import java.time.format.DateTimeParseException
import java.security.MessageDigest

@Serializable
data class ErrorResponse(val errors: List<String>)

class Services(
    db: Database,
    storage: FileStorage,
    val receiptAnalyzer: ReceiptAnalyzer? = null,
    val previousReturnAnalyzer: PreviousReturnAnalyzer? = null,
) {
    val accounts = AccountRepository(db)
    val journals = JournalRepository(db)
    val receipts = ReceiptRepository(db, storage)
    val reports = ReportRepository(db)
    val fixedAssets = FixedAssetRepository(db)
    val imports = ImportRepository(db, journals)
    val household = HouseholdRepository(db, journals)
    val statements = StatementRepository(db, reports, fixedAssets, journals, household)
}

data class AppConfig(val username: String, val password: String)

fun main() {
    val env = System.getenv()
    val db = Database.connect(
        url = env["DB_URL"] ?: "jdbc:postgresql://localhost:5432/keiri",
        user = env["DB_USER"] ?: "keiri",
        password = env["DB_PASSWORD"] ?: "keiri",
    )
    val storage = LocalFileStorage(Path.of(env["RECEIPT_DIR"] ?: "./data/receipts"))
    val config = AppConfig(
        username = env["APP_USERNAME"] ?: error("APP_USERNAME を設定してください"),
        password = env["APP_PASSWORD"] ?: error("APP_PASSWORD を設定してください"),
    )
    // ANTHROPIC_API_KEY があるときだけ、レシートのAI読み取りを有効にする
    val claude = env["ANTHROPIC_API_KEY"]?.takeIf { it.isNotBlank() }?.let {
        ClaudeStructured(
            apiKey = it,
            model = env["AI_MODEL"]?.takeIf { m -> m.isNotBlank() } ?: ClaudeReceiptAnalyzer.DEFAULT_MODEL,
            baseUrl = env["ANTHROPIC_BASE_URL"]?.takeIf { u -> u.isNotBlank() },
        )
    }
    embeddedServer(Netty, port = env["PORT"]?.toInt() ?: 8080, host = "0.0.0.0") {
        module(Services(db, storage, claude?.let(::ClaudeReceiptAnalyzer), claude?.let(::ClaudePreviousReturnAnalyzer)), config)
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
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Unhandled error", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(listOf("サーバーエラーが発生しました")))
        }
    }
    // 1人で使う前提なので Basic 認証。外部公開時は HTTPS 必須
    install(Authentication) {
        basic("app") {
            realm = "aoiro-keiri"
            validate { cred ->
                if (constantTimeEquals(cred.name, config.username) && constantTimeEquals(cred.password, config.password)) {
                    UserIdPrincipal(cred.name)
                } else null
            }
        }
    }
    routing {
        get("/health") { call.respondText("ok") }
        authenticate("app") {
            route("/api") { apiRoutes(services) }
        }
    }
}

private fun constantTimeEquals(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()

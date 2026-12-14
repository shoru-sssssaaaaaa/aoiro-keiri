package jp.aoiro.keiri.routes

import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import jp.aoiro.keiri.Services
import jp.aoiro.keiri.ai.AccountChoice
import jp.aoiro.keiri.ai.AiUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import jp.aoiro.keiri.db.*
import jp.aoiro.keiri.domain.ConsumptionTaxMethod
import jp.aoiro.keiri.domain.JournalEntryInput
import jp.aoiro.keiri.domain.OpeningBalance
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
data class UpdateEntryRequest(val version: Int, val entry: JournalEntryInput)

@Serializable
data class BusinessRatioRequest(val businessRatio: Double?)

@Serializable
data class AttachRequest(val entryId: Long)

@Serializable
data class AiStatus(val enabled: Boolean, val model: String? = null)

@Serializable
data class OpeningRequest(val balances: List<OpeningBalance>)

@Serializable
data class ImportRequest(val rows: List<ImportRow>)

@Serializable
data class KeysRequest(val keys: List<String>)

private const val MAX_RECEIPT_BYTES = 20L * 1024 * 1024
private const val MAX_AI_BYTES = 20L * 1024 * 1024
// Claude API の画像1枚あたりの上限
private const val MAX_AI_IMAGE_BYTES = 5 * 1024 * 1024

fun Route.apiRoutes(s: Services) {
    get("/accounts") { call.respond(s.accounts.list()) }
    put("/accounts/{id}/business-ratio") {
        val req = call.receive<BusinessRatioRequest>()
        s.accounts.setBusinessRatio(call.intParam("id"), req.businessRatio)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/tax-categories") { call.respond(s.accounts.taxCategories()) }

    route("/journal-entries") {
        get {
            val year = call.request.queryParameters["year"]?.toInt() ?: LocalDate.now().year
            val includeDeleted = call.request.queryParameters["includeDeleted"] == "true"
            call.respond(s.journals.list(year, includeDeleted))
        }
        post { call.respond(HttpStatusCode.Created, s.journals.create(call.receive())) }
        get("/{id}") { call.respond(s.journals.get(call.longParam("id")) ?: throw NotFoundException("仕訳がありません")) }
        put("/{id}") {
            val req = call.receive<UpdateEntryRequest>()
            call.respond(s.journals.update(call.longParam("id"), req.entry, req.version))
        }
        delete("/{id}") {
            val version = call.request.queryParameters["version"]?.toInt() ?: throw IllegalArgumentException("version が必要です")
            s.journals.delete(call.longParam("id"), version)
            call.respond(HttpStatusCode.NoContent)
        }
        get("/{id}/history") { call.respond(s.journals.history(call.longParam("id"))) }
    }

    route("/ai") {
        get("/status") { call.respond(AiStatus(s.receiptAnalyzer != null, s.receiptAnalyzer?.model)) }
        // multipart: file。読み取り結果を返すだけで、証憑の保存や仕訳の登録はしない
        post("/receipt-suggestion") {
            val analyzer = s.receiptAnalyzer ?: throw AiUnavailableException("AI読み取りは無効です（ANTHROPIC_API_KEY が未設定）")
            var contentType = ""
            var bytes: ByteArray? = null
            call.receiveMultipart(formFieldLimit = MAX_AI_BYTES).forEachPart { part ->
                if (part is PartData.FileItem) {
                    contentType = part.contentType?.withoutParameters()?.toString() ?: ""
                    bytes = part.provider().toByteArray()
                }
                part.dispose()
            }
            val data = bytes ?: throw IllegalArgumentException("ファイルがありません")
            // 上限は Base64 にした後の大きさで判定する
            if (contentType != "application/pdf" && (data.size + 2L) / 3 * 4 > MAX_AI_IMAGE_BYTES) {
                throw IllegalArgumentException("画像が大きすぎます（約3.7MBまで）")
            }
            val accounts = s.accounts.list()
                .filter { it.active && it.category == "EXPENSE" && it.code != "511" }
                .map { AccountChoice(it.code, it.name) }
            val suggestion = withContext(Dispatchers.IO) {
                analyzer.analyze(data, contentType, accounts, LocalDate.now(ZoneId.of("Asia/Tokyo")))
            }
            call.respond(suggestion)
        }
    }
    route("/receipts") {
        get {
            val q = call.request.queryParameters
            call.respond(
                s.receipts.search(
                    ReceiptSearch(
                        dateFrom = q["dateFrom"]?.let(LocalDate::parse),
                        dateTo = q["dateTo"]?.let(LocalDate::parse),
                        amountMin = q["amountMin"]?.toLong(),
                        amountMax = q["amountMax"]?.toLong(),
                        partner = q["partner"],
                    ),
                ),
            )
        }
        // multipart: file, entryId?, transactionDate?, amount?, partner?
        post {
            var fileName = "receipt"
            var contentType = ""
            var bytes: ByteArray? = null
            val fields = mutableMapOf<String, String>()
            call.receiveMultipart(formFieldLimit = MAX_RECEIPT_BYTES).forEachPart { part ->
                when (part) {
                    is PartData.FileItem -> {
                        fileName = part.originalFileName ?: fileName
                        contentType = part.contentType?.withoutParameters()?.toString() ?: ""
                        bytes = part.provider().toByteArray()
                    }
                    is PartData.FormItem -> fields[part.name ?: ""] = part.value
                    else -> {}
                }
                part.dispose()
            }
            val data = bytes ?: throw IllegalArgumentException("ファイルがありません")
            val receipt = s.receipts.upload(
                filename = fileName,
                contentType = contentType,
                bytes = data,
                entryId = fields["entryId"]?.takeIf { it.isNotBlank() }?.toLong(),
                transactionDate = fields["transactionDate"]?.takeIf { it.isNotBlank() }?.let(LocalDate::parse),
                amount = fields["amount"]?.takeIf { it.isNotBlank() }?.toLong(),
                partner = fields["partner"],
            )
            call.respond(HttpStatusCode.Created, receipt)
        }
        get("/{id}") { call.respond(s.receipts.get(call.longParam("id")) ?: throw NotFoundException("証憑がありません")) }
        get("/{id}/file") {
            val (receipt, bytes) = s.receipts.file(call.longParam("id")) ?: throw NotFoundException("証憑がありません")
            call.respondBytes(bytes, ContentType.parse(receipt.contentType))
        }
        put("/{id}/entry") {
            s.receipts.attach(call.longParam("id"), call.receive<AttachRequest>().entryId)
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/fixed-assets") {
        get { call.respond(s.fixedAssets.list()) }
        post { call.respond(HttpStatusCode.Created, s.fixedAssets.create(call.receive())) }
        get("/depreciation") { call.respond(s.fixedAssets.depreciation(call.year())) }
    }

    route("/reports") {
        get("/trial-balance") { call.respond(s.reports.trialBalance(call.year())) }
        get("/profit-and-loss") { call.respond(s.reports.profitAndLoss(call.year())) }
        get("/consumption-tax") {
            val method = call.request.queryParameters["method"]
                ?: s.reports.setting("consumption_tax_method") ?: "SPECIAL_20"
            call.respond(s.reports.consumptionTax(call.year(), ConsumptionTaxMethod.valueOf(method)))
        }
    }

    get("/reports/blue-return") {
        val maximum = call.request.queryParameters["deduction"]?.toLong() ?: 650_000
        call.respond(s.statements.blueReturn(call.year(), maximum))
    }

    route("/opening/{year}") {
        get { call.respond(s.statements.openingBalances(call.intParam("year"))) }
        get("/carry-forward") { call.respond(s.statements.carryForward(call.intParam("year"))) }
        put {
            val entry = s.statements.saveOpening(call.intParam("year"), call.receive<OpeningRequest>().balances)
            if (entry == null) call.respond(HttpStatusCode.NoContent) else call.respond(entry)
        }
    }

    route("/import") {
        get("/rules") { call.respond(s.imports.rules()) }
        post("/rules") { call.respond(s.imports.saveRule(call.receive())) }
        delete("/rules/{id}") {
            s.imports.deleteRule(call.intParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
        post("/existing-keys") { call.respond(s.imports.existingKeys(call.receive<KeysRequest>().keys)) }
        post("/entries") { call.respond(s.imports.import(call.receive<ImportRequest>().rows)) }
    }

    post("/closing/{year}/depreciation") {
        call.respond(HttpStatusCode.Created, s.statements.createDepreciationEntry(call.intParam("year")))
    }

    route("/closing/{year}/household") {
        get { call.respond(s.reports.householdPreview(call.intParam("year"))) }
        post { call.respond(HttpStatusCode.Created, s.reports.createHouseholdEntry(call.intParam("year"), s.journals)) }
    }
}

private fun io.ktor.server.application.ApplicationCall.longParam(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw IllegalArgumentException("$name が不正です")

private fun io.ktor.server.application.ApplicationCall.intParam(name: String): Int =
    parameters[name]?.toIntOrNull() ?: throw IllegalArgumentException("$name が不正です")

private fun io.ktor.server.application.ApplicationCall.year(): Int =
    request.queryParameters["year"]?.toInt() ?: LocalDate.now().year

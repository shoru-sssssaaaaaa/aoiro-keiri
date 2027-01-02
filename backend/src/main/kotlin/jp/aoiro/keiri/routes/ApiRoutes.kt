package jp.aoiro.keiri.routes

import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import jp.aoiro.keiri.Services
import jp.aoiro.keiri.ai.InboxWorker
import jp.aoiro.keiri.ai.AiFailedException
import jp.aoiro.keiri.ai.AiUnavailableException
import jp.aoiro.keiri.ai.ChatLimits
import jp.aoiro.keiri.ai.ClaudeStructured
import jp.aoiro.keiri.ai.ReturnFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import jp.aoiro.keiri.auth.Role
import jp.aoiro.keiri.db.*
import jp.aoiro.keiri.domain.ConsumptionTaxMethod
import jp.aoiro.keiri.domain.InvoiceInput
import jp.aoiro.keiri.domain.JournalEntryInput
import jp.aoiro.keiri.domain.OpeningBalance
import jp.aoiro.keiri.etax.ConsumptionTaxXtx
import jp.aoiro.keiri.etax.IncomeTaxXtx
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
data class UpdateEntryRequest(val version: Int, val entry: JournalEntryInput)

@Serializable
data class AttachRequest(val entryId: Long)

@Serializable
data class AiStatus(val enabled: Boolean, val model: String? = null, val chat: Boolean = false)

@Serializable
data class OpeningRequest(val balances: List<OpeningBalance>)

@Serializable
data class ImportRequest(val rows: List<ImportRow>)

@Serializable
data class IdResponse(val id: Int)

@Serializable
data class KeysRequest(val keys: List<String>)

private const val MAX_RECEIPT_BYTES = 20L * 1024 * 1024
private const val MAX_AI_BYTES = 20L * 1024 * 1024
// Claude API の画像1枚あたりの上限
private const val MAX_AI_IMAGE_BYTES = 5 * 1024 * 1024
private const val MAX_RETURN_FILES = 10
private const val MAX_RETURN_TEXT_BYTES = 500 * 1024

/** 証憑の種類。ブラウザや共有元によっては種類が空や octet-stream で届く（HEIC など）ので、拡張子からも判定する */
internal fun receiptFileType(name: String, contentType: String): String {
    if (contentType.isNotBlank() && contentType != "application/octet-stream") return contentType
    return when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "pdf" -> "application/pdf"
        else -> contentType
    }
}

/** 申告書類の種類をファイル名からも判定する（CSV・e-Tax の XML はブラウザによって種類が付かない） */
internal fun returnFileType(name: String, contentType: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        contentType == "application/pdf" || ext == "pdf" -> "application/pdf"
        contentType in ClaudeStructured.IMAGE_TYPES -> contentType
        ext in setOf("jpg", "jpeg") -> "image/jpeg"
        ext in setOf("png", "gif", "webp") -> "image/$ext"
        contentType.startsWith("text/") || contentType == "application/xml" ||
            ext in setOf("csv", "txt", "tsv", "xml", "xtx") -> "text/plain"
        else -> contentType
    }
}

fun Route.apiRoutes(s: Services) {
    get("/accounts") { call.respond(s.accounts.list()) }
    get("/tax-categories") { call.respond(s.accounts.taxCategories()) }

    route("/journal-entries") {
        get {
            val year = call.request.queryParameters["year"]?.toInt() ?: LocalDate.now().year
            val includeDeleted = call.request.queryParameters["includeDeleted"] == "true"
            call.respond(call.company.services.journals.list(year, includeDeleted))
        }
        post { call.respond(HttpStatusCode.Created, call.company.services.journals.create(call.receive())) }
        get("/{id}") { call.respond(call.company.services.journals.get(call.longParam("id")) ?: throw NotFoundException("仕訳がありません")) }
        put("/{id}") {
            val req = call.receive<UpdateEntryRequest>()
            call.respond(call.company.services.journals.update(call.longParam("id"), req.entry, req.version))
        }
        delete("/{id}") {
            val version = call.request.queryParameters["version"]?.toInt() ?: throw IllegalArgumentException("version が必要です")
            call.company.services.journals.delete(call.longParam("id"), version, call.request.queryParameters["withEquipment"] == "true")
            call.respond(HttpStatusCode.NoContent)
        }
        get("/{id}/history") { call.respond(call.company.services.journals.history(call.longParam("id"))) }
        // 登録済みの仕訳に資産管理番号を付ける
        post("/{id}/equipment") {
            val entry = call.company.services.journals.get(call.longParam("id")) ?: throw NotFoundException("仕訳がありません")
            call.respond(HttpStatusCode.Created, call.company.services.equipment.issue(entry, call.receive()))
        }
    }

    route("/ai") {
        get("/status") { call.respond(AiStatus(s.receiptAnalyzer != null, s.receiptAnalyzer?.model, s.chatAssistant != null)) }
        // 1行に1つの JSON（ChatEvent）を、できたところから順に返す。会話は保存しない
        post("/chat") {
            val assistant = s.chatAssistant ?: throw AiUnavailableException("AIへの質問は無効です（ANTHROPIC_API_KEY が未設定）")
            respondChat(ChatLimits.check(call.receive()), assistant)
        }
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
            val accounts = s.expenseChoices()
            val suggestion = withContext(Dispatchers.IO) {
                analyzer.analyze(data, contentType, accounts, LocalDate.now(ZoneId.of("Asia/Tokyo")))
            }
            call.respond(suggestion)
        }
        // multipart: file（複数可）。前年の申告書類から按分ルールの提案を返すだけで、保存はしない
        post("/previous-return") {
            val analyzer = s.previousReturnAnalyzer ?: throw AiUnavailableException("AI読み取りは無効です（ANTHROPIC_API_KEY が未設定）")
            val files = mutableListOf<ReturnFile>()
            call.receiveMultipart(formFieldLimit = MAX_AI_BYTES).forEachPart { part ->
                if (part is PartData.FileItem) {
                    val name = part.originalFileName ?: "file"
                    val type = part.contentType?.withoutParameters()?.toString() ?: ""
                    files += ReturnFile(name, returnFileType(name, type), part.provider().toByteArray())
                }
                part.dispose()
            }
            require(files.isNotEmpty()) { "ファイルがありません" }
            require(files.size <= MAX_RETURN_FILES) { "ファイルは${MAX_RETURN_FILES}個までにしてください" }
            require(files.sumOf { it.bytes.size.toLong() } <= MAX_AI_BYTES) { "ファイルが大きすぎます（合計20MBまで）" }
            for (f in files) {
                when {
                    f.contentType in ClaudeStructured.IMAGE_TYPES ->
                        require((f.bytes.size + 2L) / 3 * 4 <= MAX_AI_IMAGE_BYTES) { "画像「${f.name}」が大きすぎます（約3.7MBまで）" }
                    f.contentType == "application/pdf" -> {}
                    f.contentType == "text/plain" ->
                        require(f.bytes.size <= MAX_RETURN_TEXT_BYTES) { "「${f.name}」が大きすぎます（テキストは500KBまで）" }
                    else -> throw IllegalArgumentException("「${f.name}」は読み取れない形式です（PDF・画像・CSV・テキスト・XML）")
                }
            }
            val accounts = s.expenseChoices()
            call.respond(withContext(Dispatchers.IO) { analyzer.analyze(files, accounts) })
        }
    }

    route("/inbox") {
        get { call.respond(call.company.services.inbox.open()) }
        // multipart: file（原本。証憑として保存する）, aiImage?（画面で縮小した AI 用の画像）
        post {
            var fileName = "receipt"
            var contentType = ""
            var bytes: ByteArray? = null
            var aiImage: AiImage? = null
            call.receiveMultipart(formFieldLimit = MAX_RECEIPT_BYTES).forEachPart { part ->
                if (part is PartData.FileItem) {
                    val type = part.contentType?.withoutParameters()?.toString() ?: ""
                    when (part.name) {
                        "aiImage" -> aiImage = AiImage(part.provider().toByteArray(), type)
                        else -> {
                            fileName = part.originalFileName?.takeIf { it.isNotBlank() } ?: fileName
                            contentType = type
                            bytes = part.provider().toByteArray()
                        }
                    }
                }
                part.dispose()
            }
            val data = bytes ?: throw IllegalArgumentException("ファイルがありません")
            contentType = receiptFileType(fileName, contentType)
            // AI 用の画像は読める形式・大きさのときだけ使い、そうでなければ原本を読ませる
            val preview = aiImage?.takeIf {
                it.contentType in ClaudeStructured.IMAGE_TYPES && it.bytes.isNotEmpty() &&
                    (it.bytes.size + 2L) / 3 * 4 <= InboxWorker.MAX_AI_IMAGE_BYTES
            }
            val item = call.company.services.inbox.add(fileName, contentType, data, preview, call.user.id, s.inboxWorker != null)
            s.inboxWorker?.wake()
            call.respond(HttpStatusCode.Created, item)
        }
        post("/{id}/post") {
            call.respond(call.company.services.inbox.post(call.longParam("id"), call.receive<InboxPostRequest>().entry))
        }
        post("/{id}/undo") {
            call.respond(call.company.services.inbox.undo(call.longParam("id"), call.receive<UndoRequest>().version))
        }
        post("/{id}/dismiss") { call.respond(call.company.services.inbox.dismiss(call.longParam("id"))) }
        post("/{id}/retry") {
            if (s.inboxWorker == null) throw AiUnavailableException("AI読み取りは無効です（ANTHROPIC_API_KEY が未設定）")
            val item = call.company.services.inbox.retry(call.longParam("id"))
            s.inboxWorker.wake()
            call.respond(item)
        }
    }

    route("/household/rules") {
        get { call.respond(call.company.services.household.rules()) }
        post { call.respond(HttpStatusCode.Created, call.company.services.household.create(call.receive())) }
        put("/{id}") { call.respond(call.company.services.household.update(call.intParam("id"), call.receive())) }
        delete("/{id}") {
            call.company.services.household.delete(call.intParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
    }

    // 毎月の支払いの登録もれチェック
    route("/monthly-payments") {
        get { call.respond(call.company.services.monthlyPayments.report(call.year())) }
        post { call.respond(HttpStatusCode.Created, IdResponse(call.company.services.monthlyPayments.create(call.receive()))) }
        put("/{id}") {
            call.company.services.monthlyPayments.update(call.intParam("id"), call.receive())
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/{id}") {
            call.company.services.monthlyPayments.delete(call.intParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
        // {month} は yyyy-MM
        put("/{id}/skips/{month}") {
            call.company.services.monthlyPayments.skip(call.intParam("id"), call.parameters["month"].orEmpty(), true)
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/{id}/skips/{month}") {
            call.company.services.monthlyPayments.skip(call.intParam("id"), call.parameters["month"].orEmpty(), false)
            call.respond(HttpStatusCode.NoContent)
        }
    }

    // 今週のしごと: 買う物と、期限のある用事
    route("/errands") {
        get { call.respond(call.company.services.errands.open()) }
        post { call.respond(HttpStatusCode.Created, call.company.services.errands.create(call.receive(), call.user.id)) }
        post("/{id}/done") { call.respond(call.company.services.errands.done(call.longParam("id"), call.receive<ErrandDone>().receiptId)) }
        post("/{id}/settle") { call.respond(call.company.services.errands.settle(call.longParam("id"), true)) }
        post("/{id}/unsettle") { call.respond(call.company.services.errands.settle(call.longParam("id"), false)) }
        post("/{id}/reopen") { call.respond(call.company.services.errands.reopen(call.longParam("id"))) }
        delete("/{id}") {
            call.company.services.errands.delete(call.longParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
    }

    get("/weekly-report") { call.respond(call.company.services.weeklyReport.report()) }

    route("/chores") {
        get { call.respond(call.company.services.chores.list()) }
        post { call.respond(HttpStatusCode.Created, call.company.services.chores.create(call.receive(), call.user.id)) }
        put("/{id}") { call.respond(call.company.services.chores.rewrite(call.longParam("id"), call.receive())) }
        // AI に送るのは書かれた文と前の案の名前だけ。1分以上かかることがあるので裏で聞き、画面は thinking が終わるのを待つ
        post("/{id}/propose") {
            val advisor = s.choreAdvisor ?: throw AiUnavailableException("AIの案は使えません（ANTHROPIC_API_KEY が未設定）")
            val repository = call.company.services.chores
            val (chore, askedAt) = repository.startAsking(call.longParam("id"))
            val application = call.application
            application.launch(Dispatchers.IO) {
                try {
                    repository.saveProposals(chore.id, askedAt, advisor.propose(chore.body, chore.proposals.orEmpty().map { it.title }))
                } catch (e: NotFoundException) {
                    // 考えている間に消された
                } catch (e: Exception) {
                    val known = e is IllegalArgumentException || e is AiFailedException
                    if (e !is IllegalArgumentException) application.environment.log.warn("面倒を減らす {} の案が出せませんでした: {}", chore.id, e.message, e)
                    repository.failAsking(chore.id, askedAt, e.message?.takeIf { known } ?: "案を出せませんでした。もう一度お試しください")
                }
            }
            call.respond(HttpStatusCode.Accepted, chore)
        }
        put("/{id}/choice") { call.respond(call.company.services.chores.choose(call.longParam("id"), call.receive<ChoreChoice>().title, call.company.role == Role.ADMIN)) }
        companyAdminOnly {
            put("/{id}/answer") { call.respond(call.company.services.chores.answer(call.longParam("id"), call.receive())) }
        }
        post("/{id}/done") { call.respond(call.company.services.chores.done(call.longParam("id"))) }
        post("/{id}/reopen") { call.respond(call.company.services.chores.reopen(call.longParam("id"))) }
        delete("/{id}") {
            call.company.services.chores.delete(call.longParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/receipts") {
        get {
            val q = call.request.queryParameters
            call.respond(
                call.company.services.receipts.search(
                    ReceiptSearch(
                        dateFrom = q["dateFrom"]?.let(LocalDate::parse),
                        dateTo = q["dateTo"]?.let(LocalDate::parse),
                        amountMin = q["amountMin"]?.toLong(),
                        amountMax = q["amountMax"]?.toLong(),
                        partner = q["partner"],
                        unlinked = q["unlinked"] == "true",
                        deleted = q["deleted"] == "true",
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
            val receipt = call.company.services.receipts.upload(
                filename = fileName,
                contentType = receiptFileType(fileName, contentType),
                bytes = data,
                entryId = fields["entryId"]?.takeIf { it.isNotBlank() }?.toLong(),
                transactionDate = fields["transactionDate"]?.takeIf { it.isNotBlank() }?.let(LocalDate::parse),
                amount = fields["amount"]?.takeIf { it.isNotBlank() }?.toLong(),
                partner = fields["partner"],
            )
            call.respond(HttpStatusCode.Created, receipt)
        }
        get("/{id}") { call.respond(call.company.services.receipts.get(call.longParam("id")) ?: throw NotFoundException("証憑がありません")) }
        get("/{id}/file") {
            val (receipt, bytes) = call.company.services.receipts.file(call.longParam("id")) ?: throw NotFoundException("証憑がありません")
            call.respondBytes(bytes, ContentType.parse(receipt.contentType))
        }
        put("/{id}/entry") {
            call.company.services.receipts.attach(call.longParam("id"), call.receive<AttachRequest>().entryId)
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/{id}") {
            call.company.services.receipts.delete(call.longParam("id"), call.user.id)
            call.respond(HttpStatusCode.NoContent)
        }
        post("/{id}/restore") {
            call.company.services.receipts.restore(call.longParam("id"))
            // 読み取り待ちのまま削除していたものは、続きを読み取る
            s.inboxWorker?.wake()
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/{id}/entry") {
            call.company.services.receipts.detach(
                call.longParam("id"),
                call.request.queryParameters["entryId"]?.toLongOrNull() ?: throw IllegalArgumentException("entryId を指定してください"),
            )
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/invoices") {
        get { call.respond(call.company.services.invoices.list(deleted = call.request.queryParameters["deleted"] == "true")) }
        post { call.respond(HttpStatusCode.Created, call.company.services.invoices.create(call.receive())) }
        get("/next-number") { call.respond(call.company.services.invoices.nextNumber(call.request.queryParameters["prefer"]?.ifBlank { null })) }
        // 保存せずに PDF を作って返す（画面での確認用）
        post("/preview") {
            val id = call.request.queryParameters["id"]?.toLongOrNull()
            val input = call.receive<InvoiceInput>()
            val pdf = withContext(Dispatchers.IO) { call.company.services.invoices.preview(input, id) }
            call.respondBytes(pdf, ContentType.Application.Pdf)
        }
        get("/{id}") { call.respond(call.company.services.invoices.get(call.longParam("id")) ?: throw NotFoundException("請求書がありません")) }
        put("/{id}") { call.respond(call.company.services.invoices.update(call.longParam("id"), call.receive())) }
        delete("/{id}") {
            val q = call.request.queryParameters
            call.company.services.invoices.delete(
                call.longParam("id"), call.user.id,
                withEntries = q["withEntries"] == "true",
                seenEntryIds = q["entryIds"].orEmpty().split(',').filter { it.isNotEmpty() }.map { it.toLong() }.toSet(),
            )
            call.respond(HttpStatusCode.NoContent)
        }
        post("/{id}/restore") { call.respond(call.company.services.invoices.restore(call.longParam("id"))) }
        // PDF を作って証憑として保存する
        post("/{id}/issue") {
            val id = call.longParam("id")
            call.respond(withContext(Dispatchers.IO) { call.company.services.invoices.issue(id) })
        }
        // 前の請求書から次の月の下書きを作る（今週のしごと）
        post("/{id}/next") { call.respond(HttpStatusCode.Created, call.company.services.invoices.createNext(call.longParam("id"), call.receive())) }
        put("/{id}/next-skip") {
            call.respond(call.company.services.invoices.skipNext(call.longParam("id"), call.receive<SkipNextInvoiceRequest>().month))
        }
        // 送ってよいかは会社管理者が答える。アプリから取引先に送ることはない
        companyAdminOnly {
            put("/{id}/send-approval") { call.respond(call.company.services.invoices.approveSending(call.longParam("id"), call.receive())) }
        }
        put("/{id}/sent") { call.respond(call.company.services.invoices.markSent(call.longParam("id"), call.receive(), call.company.role == Role.ADMIN)) }
        post("/{id}/book") { call.respond(call.company.services.invoices.book(call.longParam("id"), call.receive())) }
        put("/{id}/entry") { call.respond(call.company.services.invoices.link(call.longParam("id"), call.receive<LinkInvoiceRequest>().entryId)) }
        delete("/{id}/entry") { call.respond(call.company.services.invoices.unlink(call.longParam("id"))) }
        post("/{id}/payment") { call.respond(call.company.services.invoices.recordPayment(call.longParam("id"), call.receive())) }
    }

    route("/fixed-assets") {
        get { call.respond(call.company.services.fixedAssets.list()) }
        post { call.respond(HttpStatusCode.Created, call.company.services.fixedAssets.create(call.receive())) }
        get("/depreciation") { call.respond(call.company.services.fixedAssets.depreciation(call.year())) }
    }

    // 資産管理番号を付けた備品
    route("/equipment") {
        get { call.respond(call.company.services.equipment.list(call.request.queryParameters["entryId"]?.toLong())) }
        post { call.respond(HttpStatusCode.Created, call.company.services.equipment.create(call.receive())) }
        get("/next-number") { call.respond(call.company.services.equipment.nextNumber()) }
        put("/{id}") { call.respond(call.company.services.equipment.update(call.longParam("id"), call.receive())) }
        put("/{id}/check") { call.respond(call.company.services.equipment.check(call.longParam("id"), call.receive<EquipmentCheck>().date)) }
        delete("/{id}") {
            call.company.services.equipment.delete(call.longParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/reports") {
        get("/trial-balance") { call.respond(call.company.services.reports.trialBalance(call.year())) }
        get("/profit-and-loss") { call.respond(call.company.services.reports.profitAndLoss(call.year())) }
        get("/consumption-tax") {
            val method = call.request.queryParameters["method"] ?: call.company.services.reports.consumptionTaxMethod()
            call.respond(call.company.services.reports.consumptionTax(call.year(), ConsumptionTaxMethod.valueOf(method)))
        }
    }

    get("/reports/blue-return") {
        val maximum = call.request.queryParameters["deduction"]?.toLong() ?: 650_000
        call.respond(call.company.services.statements.blueReturn(call.year(), maximum))
    }

    route("/tax-filer") {
        get { call.respond(call.company.services.taxReturns.filer()) }
        put { call.respond(call.company.services.taxReturns.saveFiler(call.receive())) }
    }

    route("/income-tax/{year}") {
        get { call.respond(call.company.services.taxReturns.incomeTaxReturn(call.intParam("year"))) }
        put("/inputs") { call.respond(call.company.services.taxReturns.saveInputs(call.intParam("year"), call.receive())) }
        // ふるさと納税サイトなどの電子的控除証明書（XML）
        route("/donation-certificates") {
            post {
                val req = call.receive<CertificateUpload>()
                call.respond(HttpStatusCode.Created, call.company.services.taxReturns.addCertificate(call.intParam("year"), req.fileName, req.xml))
            }
            get("/{id}/xml") {
                val (name, xml) = call.company.services.taxReturns.certificateXml(call.intParam("year"), call.longParam("id"))
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, name).toString(),
                )
                call.respondBytes(xml.toByteArray(Charsets.UTF_8), ContentType.Application.Xml)
            }
            delete("/{id}") {
                call.company.services.taxReturns.deleteCertificate(call.intParam("year"), call.longParam("id"))
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // e-Tax 用ファイル（.xtx）。マイナンバーは保存せず、このリクエストの中でだけ使う
        post("/xtx") {
            val year = call.intParam("year")
            val req = call.receive<XtxRequest>()
            val xml = call.company.services.taxReturns.incomeTaxXtx(year, req.myNumber, req.familyNumbers)
            call.response.header(
                HttpHeaders.ContentDisposition,
                ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, IncomeTaxXtx.fileName(year)).toString(),
            )
            call.respondBytes(xml.toByteArray(Charsets.UTF_8), ContentType.Application.Xml)
        }
    }

    // 税金の見込みと節税シミュレーター。計算するだけで何も保存しない
    post("/tax-outlook/{year}") {
        call.respond(call.company.services.taxReturns.outlook(call.intParam("year"), call.receive(), LocalDate.now(ZoneId.of("Asia/Tokyo"))))
    }

    route("/consumption-tax-return/{year}") {
        get { call.respond(call.company.services.taxReturns.consumptionTaxReturn(call.intParam("year"))) }
        put("/inputs") { call.respond(call.company.services.taxReturns.saveConsumptionInputs(call.intParam("year"), call.receive())) }
        post("/xtx") {
            val year = call.intParam("year")
            val req = call.receive<XtxRequest>()
            val xml = call.company.services.taxReturns.consumptionTaxXtx(year, req.myNumber)
            call.response.header(
                HttpHeaders.ContentDisposition,
                ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, ConsumptionTaxXtx.fileName(year)).toString(),
            )
            call.respondBytes(xml.toByteArray(Charsets.UTF_8), ContentType.Application.Xml)
        }
    }

    route("/opening/{year}") {
        get { call.respond(call.company.services.statements.openingBalances(call.intParam("year"))) }
        get("/carry-forward") { call.respond(call.company.services.statements.carryForward(call.intParam("year"))) }
        put {
            val entry = call.company.services.statements.saveOpening(call.intParam("year"), call.receive<OpeningRequest>().balances)
            if (entry == null) call.respond(HttpStatusCode.NoContent) else call.respond(entry)
        }
    }

    route("/import") {
        get("/rules") { call.respond(call.company.services.imports.rules()) }
        post("/rules") { call.respond(call.company.services.imports.saveRule(call.receive())) }
        delete("/rules/{id}") {
            call.company.services.imports.deleteRule(call.intParam("id"))
            call.respond(HttpStatusCode.NoContent)
        }
        post("/existing-keys") { call.respond(call.company.services.imports.existingKeys(call.receive<KeysRequest>().keys)) }
        post("/entries") { call.respond(call.company.services.imports.import(call.receive<ImportRequest>().rows)) }
    }

    post("/closing/{year}/depreciation") {
        call.respond(HttpStatusCode.Created, call.company.services.statements.createDepreciationEntry(call.intParam("year")))
    }

    route("/closing/{year}/household") {
        get { call.respond(call.company.services.household.preview(call.intParam("year"))) }
        post { call.respond(HttpStatusCode.Created, call.company.services.household.createEntry(call.intParam("year"))) }
    }
}

private fun io.ktor.server.application.ApplicationCall.longParam(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw IllegalArgumentException("$name が不正です")

private fun io.ktor.server.application.ApplicationCall.intParam(name: String): Int =
    parameters[name]?.toIntOrNull() ?: throw IllegalArgumentException("$name が不正です")

private fun io.ktor.server.application.ApplicationCall.year(): Int =
    request.queryParameters["year"]?.toInt() ?: LocalDate.now().year

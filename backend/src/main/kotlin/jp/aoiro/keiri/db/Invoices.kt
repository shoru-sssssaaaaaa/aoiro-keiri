package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import jp.aoiro.keiri.invoice.InvoicePdf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet

/** 請求書にひも付いた仕訳の要約。amount は売上（収益の科目の貸方）の合計、入金の仕訳なら入金額 */
@Serializable
data class InvoiceEntryRef(
    val id: Long,
    val entryDate: String,
    val amount: Long,
    val deleted: Boolean,
    /** 売掛金（後日入金）で記帳した額。0 なら入金済みとして記帳してある */
    val receivable: Long = 0,
)

@Serializable
data class Invoice(
    val id: Long,
    val input: InvoiceInput,
    val totals: InvoiceTotals,
    val version: Int,
    /** 今の内容で PDF を作ってあるか */
    val issued: Boolean,
    /** 最新の PDF（証憑）。まだ作っていなければ null */
    val receiptId: Long?,
    /** これまでに作った PDF の数（作り直すと増える。古いものも証憑として残る） */
    val receiptCount: Int,
    val entry: InvoiceEntryRef?,
    val paidEntry: InvoiceEntryRef?,
    /** この請求書から次の月の下書きを作ってある（「今週のしごと」ですすめない） */
    val nextCreated: Boolean,
    /** 「この月は作らない」と決めた最後の月（yyyy-MM） */
    val nextSkippedMonth: String?,
    /** 今の内容で送ってよいと、会社管理者が答えた */
    val sendApproved: Boolean,
    /** 今の内容で取引先に送った */
    val sent: Boolean,
    val createdAt: String,
    val updatedAt: String,
    /** 削除した日時と人。削除していなければ null */
    val deletedAt: String? = null,
    val deletedBy: String? = null,
)

/** 会社の設定の「請求書の発行元」。saved が false なら未保存で、issuer は申告者情報から作った下書き */
@Serializable
data class InvoiceIssuerSettings(val issuer: InvoiceIssuer, val saved: Boolean)

@Serializable
data class SaveInvoiceRequest(val invoice: InvoiceInput, val version: Int? = null)

/** 売上として記帳する。payment: RECEIVABLE（後日入金＝売掛金）/ PERSONAL（個人の口座に入金済み＝事業主貸）/ BANK（事業用の口座に入金済み＝普通預金）/ CASH
 *
 * 入金済みで paidOn（入金日）を送ると、売上は entryDate に売掛金で、入金は paidOn に売掛金の消し込みで、2つの仕訳にする
 * （12月の売上が1月に入金されても、売上が12月に残るように）。paidOn がなければ entryDate の1つの仕訳にする
 */
@Serializable
data class BookInvoiceRequest(val entryDate: String, val payment: String = "RECEIVABLE", val paidOn: String? = null)

@Serializable
data class LinkInvoiceRequest(val entryId: Long)

/** 入金の記録。account: PERSONAL（個人の口座＝事業主貸）/ BANK（事業用の口座＝普通預金）/ CASH（現金） */
@Serializable
data class InvoicePaymentRequest(val entryDate: String, val account: String = "BANK")

/** month（yyyy-MM）までは作らないと決める。null で取り消す */
@Serializable
data class SkipNextInvoiceRequest(val month: String?)

/** version は画面で見ていた内容。見ていない内容に OK しないために使う。value が false なら取り消す */
@Serializable
data class InvoiceSendRequest(val version: Int, val value: Boolean = true)

@Serializable
data class NextInvoiceNumber(val invoiceNo: String)

class InvoiceRepository(
    private val db: Database,
    private val receipts: ReceiptRepository,
    private val journals: JournalRepository,
    private val companyId: Int,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** deleted なら削除したものだけ、そうでなければ削除していないものだけ */
    fun list(deleted: Boolean = false): List<Invoice> = db.read {
        val (filter, order) = if (deleted) "is not null" to "deleted_at desc, id desc" else "is null" to "issue_date desc, id desc"
        query("select id from invoices where company_id = ? and deleted_at $filter order by $order", companyId) { it.getLong("id") }
            .map { load(it)!! }
    }

    fun get(id: Long): Invoice? = db.read { load(id) }

    /** 請求元は入力を使わず、会社の設定（請求書の発行元）を使う */
    fun create(req: SaveInvoiceRequest): Invoice = db.tx { createIn(req) }

    /** 前の請求書（id）から次の月の下書きを作る。同じ請求書からは1枚だけ */
    fun createNext(id: Long, req: SaveInvoiceRequest): Invoice = db.tx {
        if (lock(id).nextCreated) throw ConflictException("次の月の請求書は、もう作ってあります")
        val next = createIn(req)
        update("update invoices set next_invoice_id = ? where id = ? and company_id = ?", next.id, id, companyId)
        next
    }

    fun skipNext(id: Long, month: String?): Invoice = db.tx {
        lock(id)
        val date = month?.let { Date.valueOf(parseDate("$it-01", "月")) }
        update("update invoices set next_skipped_month = cast(? as date) where id = ? and company_id = ?", date, id, companyId)
        load(id)!!
    }

    /** 取引先に送ってよいと答える（会社管理者だけ） */
    fun approveSending(id: Long, req: InvoiceSendRequest): Invoice = db.tx {
        lockVersion(id, req.version)
        update("update invoices set send_approved_version = ? where id = ? and company_id = ?", req.version.takeIf { req.value }, id, companyId)
        load(id)!!
    }

    /** 取引先に送った。byAdmin なら OK を待たずに送れる */
    fun markSent(id: Long, req: InvoiceSendRequest, byAdmin: Boolean): Invoice = db.tx {
        val current = lockVersion(id, req.version)
        if (req.value && !byAdmin && !current.sendApproved) throw ConflictException("送ってよいか、頼んだ人の返事を待っています")
        update("update invoices set sent_version = ? where id = ? and company_id = ?", req.version.takeIf { req.value }, id, companyId)
        load(id)!!
    }

    private fun Connection.lockVersion(id: Long, version: Int): Invoice {
        val current = lock(id)
        if (current.version != version) throw ConflictException("請求書の内容が変わっています。もう一度確かめてください")
        return current
    }

    private fun Connection.createIn(req: SaveInvoiceRequest): Invoice {
        val input = req.invoice.copy(issuer = savedIssuer() ?: InvoiceIssuer()).normalized().also { it.validate() }
        val totals = InvoiceCalculator.totals(input)
        requireUniqueNumber(input.invoiceNo, null)
        val id = insertReturningId(
            """insert into invoices (company_id, invoice_no, issue_date, client_name, data, total, billed)
               values (?, ?, ?, ?, ?::jsonb, ?, ?)""",
            companyId, input.invoiceNo, Date.valueOf(input.issueDate), input.clientName,
            json.encodeToString(InvoiceInput.serializer(), input), totals.total, totals.billed,
        )
        return load(id)!!
    }

    /**
     * PDF をまだ作っていない請求書は会社の設定の発行元に合わせる。
     * PDF を作った請求書は、取引先に渡したものと食い違わないよう、作ったときの発行元のままにする。
     */
    fun update(id: Long, req: SaveInvoiceRequest): Invoice = db.tx {
        val current = load(id) ?: throw NotFoundException("請求書がありません")
        val issuer = if (current.receiptCount > 0) current.input.issuer else savedIssuer() ?: InvoiceIssuer()
        val input = req.invoice.copy(issuer = issuer).normalized().also { it.validate() }
        val totals = InvoiceCalculator.totals(input)
        val version = req.version ?: throw IllegalArgumentException("version が必要です")
        run {
            requireUniqueNumber(input.invoiceNo, id)
            val n = update(
                """update invoices set invoice_no = ?, issue_date = ?, client_name = ?, data = ?::jsonb, total = ?, billed = ?,
                   version = version + 1, updated_at = now()
                   where id = ? and company_id = ? and version = ? and deleted_at is null""",
                input.invoiceNo, Date.valueOf(input.issueDate), input.clientName,
                json.encodeToString(InvoiceInput.serializer(), input), totals.total, totals.billed, id, companyId, version,
            )
            if (n == 0) {
                if (load(id)?.deletedAt != null) throw NotFoundException("削除した請求書です")
                if (load(id) == null) throw NotFoundException("請求書がありません")
                throw ConflictException("ほかの画面で更新されています。読み込み直してください")
            }
            load(id)!!
        }
    }

    /**
     * 論理削除。作った PDF（証憑）も一緒に削除済みにする。
     * withEntries なら、ひも付いた売上と入金の仕訳も削除する（仕訳の削除の履歴は残る）。
     * [seenEntryIds] は画面で見ていた、残っている売上と入金の仕訳。その後に記帳や付け替えがあれば削除しない。
     */
    fun delete(id: Long, userId: Int, withEntries: Boolean, seenEntryIds: Set<Long>) = db.tx {
        val inv = lock(id)
        val entries = listOfNotNull(inv.paidEntry, inv.entry).filter { !it.deleted }
        if (entries.map { it.id }.toSet() != seenEntryIds) throw ConflictException("売上や入金の記帳が変わっています。画面を読み込み直してください")
        if (withEntries) {
            for (ref in entries) {
                val version = query("select version from journal_entries where id = ? and company_id = ?", ref.id, companyId) { it.getInt(1) }.single()
                journals.deleteIn(this, ref.id, version)
            }
        }
        // 同じトランザクションの now() は同じ値。元に戻すとき、一緒に消した PDF をこの日時で見分ける
        update("update receipts set deleted_at = now(), deleted_by = ? where company_id = ? and invoice_id = ? and deleted_at is null", userId, companyId, id)
        update("update invoices set deleted_at = now(), deleted_by = ? where id = ? and company_id = ?", userId, id, companyId)
    }

    /** 削除した請求書を、一緒に消えた PDF ごと元に戻す。一緒に消した仕訳は戻さない（記帳し直す） */
    fun restore(id: Long): Invoice = db.tx {
        query("select id from invoices where id = ? and company_id = ? and deleted_at is not null for no key update", id, companyId) { true }
            .ifEmpty { throw NotFoundException("削除した請求書がありません") }
        val inv = load(id)!!
        requireUniqueNumber(inv.input.invoiceNo, id)
        // 削除している間に、売上の仕訳がほかの請求書にひも付いていたら、そちらを優先する
        val taken = inv.entry != null && query(
            "select 1 from invoices where company_id = ? and entry_id = ? and id <> ? and deleted_at is null", companyId, inv.entry.id, id,
        ) { true }.isNotEmpty()
        if (taken) {
            update("update invoices set entry_id = null, paid_entry_id = null where id = ?", id)
            update("update receipts set entry_id = null where company_id = ? and invoice_id = ?", companyId, id)
        } else if (inv.entry != null && inv.paidEntry?.deleted != false) {
            paymentOnDeleted(inv.entry.id, id)?.let { update("update invoices set paid_entry_id = ? where id = ?", it, id) }
        }
        update(
            """update receipts set deleted_at = null, deleted_by = null
               where company_id = ? and invoice_id = ? and deleted_at = (select deleted_at from invoices where id = ?)""",
            companyId, id, id,
        )
        update("update invoices set deleted_at = null, deleted_by = null where id = ?", id)
        load(id)!!
    }

    /** 画面で確認するための PDF。保存はしない */
    /** id があれば、その請求書と同じ発行元で作る（PDF を作った請求書は作ったときの発行元） */
    fun preview(input: InvoiceInput, id: Long? = null): ByteArray {
        val issuer = db.read {
            val existing = id?.let { load(it) ?: throw NotFoundException("請求書がありません") }
            if (existing != null && existing.receiptCount > 0) existing.input.issuer else savedIssuer() ?: InvoiceIssuer()
        }
        val normalized = input.copy(issuer = issuer).normalized().also { it.validate() }
        return InvoicePdf.render(normalized)
    }

    /**
     * PDF を作って証憑として保存する。今の内容で作ってあれば作り直さない。
     * 記帳済みなら、その仕訳にもひも付ける。
     */
    fun issue(id: Long): Invoice {
        var storedKey: String? = null
        try {
            // 同じ請求書の PDF を同時に二重に作らないよう、行をロックしたまま同じトランザクションで証憑を登録する
            db.tx {
                val locked = lock(id)
                if (locked.issued) return@tx
                // 初めて PDF を作るときは、会社の設定の発行元をその時点のもので入れる
                val issuer = if (locked.receiptCount > 0) locked.input.issuer else savedIssuer() ?: InvoiceIssuer()
                if (issuer.name.isEmpty()) throw IllegalArgumentException("「会社とメンバー」の「請求書の発行元」を設定してください（正式名称が必要です）")
                if (locked.input.issuer != issuer) {
                    update(
                        // 発行元を入れるだけなので、送ってよいという答えと、送った記録は引き継ぐ
                        """update invoices set data = ?::jsonb, version = version + 1, updated_at = now(),
                           send_approved_version = case when send_approved_version = version then version + 1 end,
                           sent_version = case when sent_version = version then version + 1 end
                           where id = ? and company_id = ?""",
                        json.encodeToString(InvoiceInput.serializer(), locked.input.copy(issuer = issuer)), id, companyId,
                    )
                }
                val inv = load(id)!!
                val (_, key) = receipts.uploadIn(
                    this,
                    filename = fileName(inv.input),
                    contentType = "application/pdf",
                    bytes = InvoicePdf.render(inv.input),
                    entryId = inv.entry?.takeIf { !it.deleted }?.id,
                    transactionDate = java.time.LocalDate.parse(inv.input.issueDate),
                    amount = inv.totals.total,
                    partner = inv.input.clientName,
                    invoiceId = id,
                )
                storedKey = key
                update("update invoices set issued_version = version where id = ? and company_id = ?", id, companyId)
            }
        } catch (e: Exception) {
            // 証憑の行は取り消されたので、置いたファイルも消す
            storedKey?.let(receipts::discard)
            throw e
        }
        return get(id)!!
    }

    fun book(id: Long, req: BookInvoiceRequest): Invoice = db.tx {
        val inv = lock(id)
        if (inv.entry != null && !inv.entry.deleted) throw ConflictException("この請求書は記帳済みです")
        val deposit = if (req.payment == "RECEIVABLE") null else depositCode(req.payment) ?: throw IllegalArgumentException("入金方法が正しくありません")
        val debitCode = if (deposit == null || req.paidOn != null) "103" else deposit
        val t = inv.totals
        val taxCode = when (inv.input.taxRate) {
            10 -> "SALES10"
            8 -> "SALES8"
            else -> "OUT"
        }
        val lines = buildList {
            add(JournalLineInput(Side.D, accountId(debitCode), t.billed))
            if (t.withholdingTax > 0) add(JournalLineInput(Side.D, accountId("192"), t.withholdingTax, memo = "源泉徴収税額"))
            add(JournalLineInput(Side.C, accountId("401"), t.total, taxCode))
        }
        val entry = journals.createIn(
            this,
            JournalEntryInput(
                entryDate = req.entryDate,
                description = description(inv.input),
                partner = inv.input.clientName,
                lines = lines,
            ),
        )
        linkIn(id, entry.id)
        val booked = load(id)!!
        if (deposit != null && req.paidOn != null) recordPaymentIn(booked, req.paidOn, deposit) else booked
    }

    /** 登録済みの売上の仕訳にひも付ける */
    fun link(id: Long, entryId: Long): Invoice = db.tx {
        lock(id)
        val revenue = query(
            """select coalesce(sum(case when a.category = 'REVENUE' and l.side = 'C' then 1 else 0 end), 0)
               from journal_entries e join journal_lines l on l.entry_id = e.id join accounts a on a.id = l.account_id
               where e.id = ? and e.company_id = ? and e.deleted_at is null""",
            entryId, companyId,
        ) { it.getLong(1) }.single()
        if (revenue == 0L) throw IllegalArgumentException("売上（収益の科目）の仕訳を選んでください")
        val other = query("select invoice_no from invoices where company_id = ? and entry_id = ? and id <> ? and deleted_at is null", companyId, entryId, id) { it.getString(1) }
        if (other.isNotEmpty()) throw ConflictException("この仕訳は請求書 ${other.first()} にひも付いています")
        linkIn(id, entryId)
        load(id)!!
    }

    /** ひも付けを外す（仕訳は消さない） */
    fun unlink(id: Long): Invoice = db.tx {
        val inv = lock(id)
        val entryId = inv.entry?.id ?: return@tx inv
        requireNoPayment(inv)
        update("update receipts set entry_id = null where company_id = ? and invoice_id = ? and entry_id = ?", companyId, id, entryId)
        update("update invoices set entry_id = null, paid_entry_id = null, updated_at = now() where id = ? and company_id = ?", id, companyId)
        load(id)!!
    }

    /** 売掛金で記帳した請求書の入金を記録する（個人の口座なら 事業主貸 / 売掛金、事業用の口座なら 普通預金 / 売掛金） */
    fun recordPayment(id: Long, req: InvoicePaymentRequest): Invoice = db.tx {
        val inv = lock(id)
        recordPaymentIn(inv, req.entryDate, depositCode(req.account) ?: throw IllegalArgumentException("入金先が正しくありません"))
    }

    private fun Connection.recordPaymentIn(inv: Invoice, paidOn: String, depositCode: String): Invoice {
        val entry = inv.entry?.takeIf { !it.deleted } ?: throw ConflictException("先に売上として記帳してください")
        if (inv.paidEntry != null && !inv.paidEntry.deleted) throw ConflictException("入金は記録済みです")
        val receivable = accountId("103")
        val amount = query(
            "select coalesce(sum(amount), 0) from journal_lines where entry_id = ? and side = 'D' and account_id = ?",
            entry.id, receivable,
        ) { it.getLong(1) }.single()
        if (amount == 0L) throw ConflictException("この売上は売掛金で記帳されていないので、入金の記録は不要です")
        val debit = accountId(depositCode)
        val paid = journals.createIn(
            this,
            JournalEntryInput(
                entryDate = paidOn,
                description = "${description(inv.input)} 入金",
                partner = inv.input.clientName,
                lines = listOf(JournalLineInput(Side.D, debit, amount), JournalLineInput(Side.C, receivable, amount)),
            ),
        )
        update("update invoices set paid_entry_id = ?, updated_at = now() where id = ? and company_id = ?", paid.id, inv.id, companyId)
        return load(inv.id)!!
    }

    /** 次の請求書番号。[prefer]（月を表す番号など）が空いていればそれ */
    fun nextNumber(prefer: String? = null): NextInvoiceNumber = db.read {
        // 送ったあとで削除した請求書の番号は、取引先の手元にあるのですすめない。送っていなければ同じ番号で作り直せる
        val used = "company_id = ? and (deleted_at is null or sent_version is not null)"
        val last = query("select invoice_no from invoices where $used order by id desc limit 1", companyId) { it.getString(1) }.firstOrNull()
        var candidate = prefer ?: InvoiceCalculator.nextNumber(last)
        // 進めた番号が使われていたら、空くまで進める
        repeat(100) { i ->
            if (query("select 1 from invoices where $used and invoice_no = ?", companyId, candidate) { true }.isEmpty()) {
                return@read NextInvoiceNumber(candidate)
            }
            candidate = InvoiceCalculator.nextNumber(if (i == 0 && prefer != null) last else candidate)
        }
        NextInvoiceNumber(candidate)
    }

    /** 請求書の発行元（会社の設定）。まだ保存していなければ、確定申告の申告者情報から下書きを作る */
    fun issuer(): InvoiceIssuerSettings = db.read {
        savedIssuer()?.let { InvoiceIssuerSettings(it, true) } ?: InvoiceIssuerSettings(draftIssuer().normalized(), false)
    }

    /** 保存済みの発行元。請求書に入れるのはこれだけ（申告者情報からの下書きは、確認して保存されるまで使わない） */
    private fun Connection.savedIssuer(): InvoiceIssuer? =
        query("select issuer from invoice_profiles where company_id = ?", companyId) {
            json.decodeFromString(InvoiceIssuer.serializer(), it.getString(1))
        }.singleOrNull()

    private fun Connection.draftIssuer(): InvoiceIssuer =
        query("select name, phone, address, business_address, refund_account from tax_filers where company_id = ?", companyId) { rs ->
            val bank = json.decodeFromString(RefundAccount.serializer(), rs.getString("refund_account"))
            InvoiceIssuer(
                name = rs.getString("name"),
                address = rs.getString("business_address").ifBlank { rs.getString("address") },
                phone = rs.getString("phone"),
                bankName = bank.bankName,
                branchName = bank.branchName,
                accountType = when (bank.accountType) { 2 -> "当座"; 6 -> "貯蓄"; else -> "普通" },
                accountNumber = bank.accountNumber,
            )
        }.singleOrNull() ?: InvoiceIssuer()

    fun saveIssuer(issuer: InvoiceIssuer): InvoiceIssuerSettings {
        val normalized = issuer.normalized()
        normalized.errors().takeIf { it.isNotEmpty() }?.let { throw ValidationException(it) }
        db.tx { saveIssuerIn(this, normalized) }
        return InvoiceIssuerSettings(normalized, true)
    }

    private fun saveIssuerIn(conn: Connection, issuer: InvoiceIssuer) = with(conn) {
        update(
            """insert into invoice_profiles (company_id, issuer) values (?, ?::jsonb)
               on conflict (company_id) do update set issuer = excluded.issuer, updated_at = now()""",
            companyId, json.encodeToString(InvoiceIssuer.serializer(), issuer),
        )
    }

    /** 入金の仕訳が残っているうちは、売上の仕訳を付け替えない（入金を二重に記録しないため） */
    private fun Connection.requireNoPayment(inv: Invoice) {
        if (inv.paidEntry != null && !inv.paidEntry.deleted) {
            // 削除した請求書から引き継いだ入金なら、外しても、次にひも付けた請求書がまた引き継ぐ
            if (inv.entry != null && !inv.entry.deleted && paymentOnDeleted(inv.entry.id, inv.id) == inv.paidEntry.id) return
            throw ConflictException("入金を記録済みです。付け替えるときは、先に入金の仕訳を削除してください")
        }
    }

    /**
     * 同じ売上にひも付いていた、削除済みのほかの請求書で記録した入金の仕訳。
     * 「請求書だけ削除」して作り直したり元に戻したりしたときに引き継ぐ（入金を二重に記録しないため）
     */
    private fun Connection.paymentOnDeleted(entryId: Long, exceptId: Long): Long? = query(
        """select v.paid_entry_id from invoices v join journal_entries j on j.id = v.paid_entry_id and j.deleted_at is null
           where v.company_id = ? and v.entry_id = ? and v.id <> ? and v.deleted_at is not null order by v.deleted_at desc limit 1""",
        companyId, entryId, exceptId,
    ) { it.getLong(1) }.firstOrNull()

    private fun Connection.linkIn(id: Long, entryId: Long) {
        val inv = load(id)!!
        val previous = inv.entry?.id
        if (previous == entryId) return
        requireNoPayment(inv)
        if (previous != null) {
            update("update receipts set entry_id = null where company_id = ? and invoice_id = ? and entry_id = ?", companyId, id, previous)
        }
        val paid = paymentOnDeleted(entryId, id)
        update("update invoices set entry_id = ?, paid_entry_id = ?, updated_at = now() where id = ? and company_id = ?", entryId, paid, id, companyId)
        // 作った PDF をすべてその仕訳の証憑にする
        update("update receipts set entry_id = ? where company_id = ? and invoice_id = ?", entryId, companyId, id)
    }

    private fun Connection.requireUniqueNumber(no: String, exceptId: Long?) {
        val used = query("select id from invoices where company_id = ? and invoice_no = ? and deleted_at is null", companyId, no) { it.getLong(1) }
        if (used.any { it != exceptId }) throw ConflictException("請求書番号 $no は使われています")
    }

    private fun Connection.lock(id: Long): Invoice {
        query("select id from invoices where id = ? and company_id = ? and deleted_at is null for no key update", id, companyId) { it.getLong(1) }.singleOrNull()
            ?: throw NotFoundException("請求書がありません")
        return load(id)!!
    }

    private fun Connection.accountId(code: String): Int =
        query("select id from accounts where code = ?", code) { it.getInt(1) }.singleOrNull()
            ?: throw IllegalStateException("科目 $code がありません")

    private fun Connection.entryRef(entryId: Long?, revenue: Boolean): InvoiceEntryRef? {
        entryId ?: return null
        val amountSql = if (revenue) {
            "coalesce((select sum(l.amount) from journal_lines l join accounts a on a.id = l.account_id where l.entry_id = e.id and l.side = 'C' and a.category = 'REVENUE'), 0)"
        } else {
            "coalesce((select sum(l.amount) from journal_lines l where l.entry_id = e.id and l.side = 'D'), 0)"
        }
        val receivableSql = "coalesce((select sum(l.amount) from journal_lines l join accounts a on a.id = l.account_id where l.entry_id = e.id and l.side = 'D' and a.code = '103'), 0)"
        return query(
            "select e.id, e.entry_date, e.deleted_at is not null as deleted, $amountSql as amount, $receivableSql as receivable from journal_entries e where e.id = ? and e.company_id = ?",
            entryId, companyId,
        ) {
            InvoiceEntryRef(it.getLong("id"), it.getDate("entry_date").toString(), it.getLong("amount"), it.getBoolean("deleted"), if (revenue) it.getLong("receivable") else 0)
        }.singleOrNull()
    }

    private fun Connection.load(id: Long): Invoice? {
        val row = query(
            """select v.*, (select u.display_name from users u where u.id = v.deleted_by) as deleted_by_name,
                      exists (select 1 from invoices n where n.id = v.next_invoice_id and n.deleted_at is null) as next_created
               from invoices v where v.id = ? and v.company_id = ?""",
            id, companyId,
        ) { it.toRow() }.singleOrNull() ?: return null
        val receiptIds = query(
            """select r.id from receipts r join invoices v on v.id = r.invoice_id
               where r.company_id = ? and r.invoice_id = ? and (r.deleted_at is null or r.deleted_at = v.deleted_at) order by r.id""",
            companyId, id,
        ) { it.getLong(1) }
        val input = json.decodeFromString(InvoiceInput.serializer(), row.data)
        return Invoice(
            id = id,
            input = input,
            totals = InvoiceCalculator.totals(input),
            version = row.version,
            issued = row.issuedVersion == row.version,
            receiptId = receiptIds.lastOrNull(),
            receiptCount = receiptIds.size,
            entry = entryRef(row.entryId, revenue = true),
            paidEntry = entryRef(row.paidEntryId, revenue = false),
            nextCreated = row.nextCreated,
            nextSkippedMonth = row.nextSkippedMonth,
            sendApproved = row.sendApprovedVersion == row.version,
            sent = row.sentVersion == row.version,
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            deletedAt = row.deletedAt,
            deletedBy = row.deletedBy,
        )
    }

    private class Row(val data: String, val version: Int, val issuedVersion: Int?, val entryId: Long?, val paidEntryId: Long?, val nextCreated: Boolean, val nextSkippedMonth: String?, val sendApprovedVersion: Int?, val sentVersion: Int?, val createdAt: String, val updatedAt: String, val deletedAt: String?, val deletedBy: String?)

    private fun ResultSet.toRow() = Row(
        data = getString("data"),
        version = getInt("version"),
        issuedVersion = getInt("issued_version").let { if (wasNull()) null else it },
        entryId = getLongOrNull("entry_id"),
        paidEntryId = getLongOrNull("paid_entry_id"),
        nextCreated = getBoolean("next_created"),
        nextSkippedMonth = getDate("next_skipped_month")?.toString()?.take(7),
        sendApprovedVersion = getInt("send_approved_version").let { if (wasNull()) null else it },
        sentVersion = getInt("sent_version").let { if (wasNull()) null else it },
        createdAt = getTimestamp("created_at").toInstant().toString(),
        updatedAt = getTimestamp("updated_at").toInstant().toString(),
        deletedAt = getTimestamp("deleted_at")?.toInstant()?.toString(),
        deletedBy = getString("deleted_by_name"),
    )

    companion object {
        /** お金が入った先の科目。個人の口座に入った代金は、事業のお金を自分に渡したのと同じなので事業主貸にする */
        private fun depositCode(account: String): String? = when (account) {
            "PERSONAL" -> "190"
            "BANK" -> "102"
            "CASH" -> "101"
            else -> null
        }

        /** 仕訳の摘要: 「2026年11月分 ソフトウェア開発業務 ほか」 */
        fun description(input: InvoiceInput): String {
            val first = input.items.firstOrNull()?.name ?: ""
            val items = if (input.items.size > 1) "$first ほか" else first
            return listOf(input.title, items).filter { it.isNotEmpty() }.joinToString(" ").take(200)
        }

        /** 「SCALE_Signal_請求書_2026年11月分.pdf」。ファイル名に使えない文字は _ にする */
        fun fileName(input: InvoiceInput): String {
            val clean = { s: String -> s.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_') }
            val label = input.title.ifEmpty { input.invoiceNo }
            return listOf(clean(input.clientName).take(60), "請求書", clean(label).take(40)).filter { it.isNotEmpty() }.joinToString("_") + ".pdf"
        }
    }
}

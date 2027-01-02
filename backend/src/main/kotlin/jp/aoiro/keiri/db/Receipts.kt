package jp.aoiro.keiri.db

import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID

/** 証憑ファイルの保存先。本番は S3 互換ストレージ実装に差し替える想定 */
interface FileStorage {
    fun put(key: String, bytes: ByteArray)
    fun get(key: String): ByteArray?

    /** DB 登録に失敗したときの後始末専用。登録済みの証憑には使わない */
    fun discard(key: String)
}

class LocalFileStorage(root: Path) : FileStorage {
    private val root: Path = root.toAbsolutePath().normalize()

    init { Files.createDirectories(this.root) }

    override fun put(key: String, bytes: ByteArray) {
        val path = resolve(key)
        Files.createDirectories(path.parent)
        // 上書きしない（保存後の改ざん防止）
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW)
    }

    override fun get(key: String): ByteArray? = resolve(key).takeIf { Files.exists(it) }?.let { Files.readAllBytes(it) }

    override fun discard(key: String) {
        Files.deleteIfExists(resolve(key))
    }

    private fun resolve(key: String): Path {
        val p = root.resolve(key).normalize()
        require(p.startsWith(root)) { "不正なキーです" }
        return p
    }
}

@Serializable
data class Receipt(
    val id: Long,
    val entryId: Long?,
    val originalFilename: String,
    val contentType: String,
    val sha256: String,
    val sizeBytes: Long,
    val transactionDate: String?,
    val amount: Long?,
    val partner: String?,
    val uploadedAt: String,
    /** 取引にひも付けられる（未ひも付け、またはひも付け先の仕訳が削除済みで、「経費にしない」にしていない） */
    val linkable: Boolean = false,
    /** 請求書から作った PDF なら、その請求書 */
    val invoiceId: Long? = null,
    /** 削除した日時と人。削除していなければ null */
    val deletedAt: String? = null,
    val deletedBy: String? = null,
)

data class ReceiptSearch(
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    val amountMin: Long? = null,
    val amountMax: Long? = null,
    val partner: String? = null,
    /** 取引にまだひも付いていないものだけ（ひも付け先の仕訳が削除されたものも含む。「経費にしない」にしたものは除く） */
    val unlinked: Boolean = false,
    /** 削除したものだけ（ふだんは削除していないものだけを返す） */
    val deleted: Boolean = false,
)

/**
 * 証憑。電子帳簿保存法の電子取引データ保存要件のうち
 * 「取引年月日・金額・取引先で検索できること」「訂正・削除の事実と内容を確認できること」を満たす作り。
 * 削除は論理削除だけで、行もファイルも残る（「削除済み」で検索・閲覧でき、元に戻せる）。
 */
class ReceiptRepository(private val db: Database, private val storage: FileStorage, private val companyId: Int) {
    private val allowedTypes = setOf("image/jpeg", "image/png", "image/heic", "image/heif", "image/webp", "application/pdf")

    fun upload(
        filename: String,
        contentType: String,
        bytes: ByteArray,
        entryId: Long?,
        transactionDate: LocalDate?,
        amount: Long?,
        partner: String?,
    ): Receipt {
        val (id, _) = db.tx { uploadIn(this, filename, contentType, bytes, entryId, transactionDate, amount, partner) }
        return get(id)!!
    }

    /**
     * 呼び出し側のトランザクションの中で証憑を登録する。ファイルを置いてから行を入れ、(id, 保存キー) を返す。
     * ここで失敗したらファイルは消す。後でトランザクションが失敗したときは、呼び出し側が [discard] でファイルを消す。
     */
    fun uploadIn(
        conn: Connection,
        filename: String,
        contentType: String,
        bytes: ByteArray,
        entryId: Long?,
        transactionDate: LocalDate?,
        amount: Long?,
        partner: String?,
        invoiceId: Long? = null,
    ): Pair<Long, String> = with(conn) {
        require(contentType in allowedTypes) { "対応していないファイル形式です: $contentType" }
        require(bytes.isNotEmpty()) { "ファイルが空です" }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val today = LocalDate.now()
        val key = "%04d/%02d/%s".format(today.year, today.monthValue, UUID.randomUUID())
        if (entryId != null && query("select 1 from journal_entries where id = ? and company_id = ?", entryId, companyId) { true }.isEmpty()) {
            throw NotFoundException("ひも付ける仕訳がありません")
        }
        storage.put(key, bytes)
        try {
            insertReturningId(
                """insert into receipts (company_id, entry_id, original_filename, content_type, storage_key, sha256, size_bytes,
                   transaction_date, amount, partner, invoice_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                companyId, entryId, filename, contentType, key, sha, bytes.size.toLong(),
                transactionDate?.let { Date.valueOf(it) }, amount, partner?.ifBlank { null }, invoiceId,
            ) to key
        } catch (e: Exception) {
            storage.discard(key)
            throw e
        }
    }

    /** [uploadIn] の後でトランザクションが失敗したときの後始末 */
    fun discard(key: String) = storage.discard(key)

    /**
     * 仕訳へのひも付けのみ変更可能。スマホから写真だけ先に送った証憑は、ここで取引にひも付ける。
     * 取引日・金額・取引先が空の証憑には仕訳の内容を記録し（電子帳簿保存法の検索要件）、受信箱からは片付ける。
     */
    fun attach(id: Long, entryId: Long) = db.tx {
        val entry = query(
            """select e.entry_date, e.partner, (select coalesce(sum(amount), 0) from journal_lines l where l.entry_id = e.id and l.side = 'D') as total
               from journal_entries e where e.id = ? and e.company_id = ? and e.deleted_at is null""",
            entryId, companyId,
        ) { Triple(it.getDate(1), it.getString(2), it.getLong(3)) }.singleOrNull() ?: throw NotFoundException("ひも付ける仕訳がありません")
        val current = query(
            """select entry_id, exists (select 1 from journal_entries j where j.id = receipts.entry_id and j.deleted_at is null) as live
               from receipts where id = ? and company_id = ? and deleted_at is null for update""",
            id, companyId,
        ) { it.getLongOrNull("entry_id") to it.getBoolean("live") }.singleOrNull() ?: throw NotFoundException("証憑がありません")
        val (currentEntry, live) = current
        if (currentEntry == entryId) return@tx
        // ほかの取引の証憑を黙って付け替えない（先に向こうの取引を削除する）
        if (currentEntry != null && live) throw ConflictException("この証憑はほかの取引にひも付いています")
        val (date, partner, total) = entry
        if (currentEntry != null) {
            // 削除された取引の内容が残っているので、新しい取引の内容で書き直す
            update(
                "update receipts set entry_id = ?, transaction_date = ?, amount = ?, partner = ? where id = ?",
                entryId, date, total.takeIf { it > 0 }, partner, id,
            )
        } else {
            // スマホから送っただけの写真。登録時に入れた内容があればそれを残し、空いている項目だけ仕訳から記録する
            update(
                """update receipts set entry_id = ?,
                       transaction_date = coalesce(transaction_date, ?), amount = coalesce(amount, ?), partner = coalesce(partner, ?)
                   where id = ?""",
                entryId, date, total.takeIf { it > 0 }, partner, id,
            )
        }
        update(
            """update receipt_inbox set status = 'DONE', ai_image = null, updated_at = now()
               where receipt_id = ? and status in ('PENDING', 'ANALYZING', 'READY', 'FAILED')""",
            id,
        )
    }

    /**
     * 間違えたひも付けを外す。ファイルは消さず「ひも付け待ち」に戻す。
     * 取引日・金額・取引先は空に戻す（違う取引の内容を残さず、次にひも付けた取引の内容を入れるため）。
     * [entryId] は画面で見ていたひも付け先。その後ほかの取引に付け替えられていたら外さない。
     */
    fun detach(id: Long, entryId: Long) = db.tx {
        val (current, invoiceId) = query(
            "select entry_id, invoice_id from receipts where id = ? and company_id = ? and deleted_at is null for update", id, companyId,
        ) { it.getLongOrNull("entry_id") to it.getLongOrNull("invoice_id") }.singleOrNull() ?: throw NotFoundException("証憑がありません")
        if (current != entryId) throw ConflictException("この証憑のひも付けは変更されています。画面を読み込み直してください")
        if (invoiceId != null) throw ConflictException("請求書の証憑です。「請求書」の画面でひも付けを外してください")
        update("update receipts set entry_id = null, transaction_date = null, amount = null, partner = null where id = ?", id)
        // 受信箱から来たものは受信箱にも戻す。ただし「OK」で作った取引が残っているうちは戻さない（もう一度 OK すると二重に登録されるため）。
        // 読み取る前にひも付けていたものは「失敗」にして、もう一度読み取れるようにする
        update(
            """update receipt_inbox set
                   status = case when suggestion is null then 'FAILED' else 'READY' end,
                   error = case when suggestion is null then 'まだ読み取っていません' end,
                   posted_entry_id = null, updated_at = now()
               where receipt_id = ? and status = 'DONE'
                 and not exists (select 1 from journal_entries j where j.id = posted_entry_id and j.deleted_at is null)""",
            id,
        )
    }

    /**
     * 論理削除。ひも付け先は残しておき、元に戻したときに同じ取引へ戻す（取引そのものは消さない）。
     * 請求書の最新の PDF だけは、請求書と食い違わないよう請求書ごと削除する。
     */
    fun delete(id: Long, userId: Int) = db.tx {
        val invoiceId = lockInvoiceOf(id)
        query("select 1 from receipts where id = ? and company_id = ? and deleted_at is null for update", id, companyId) { true }
            .ifEmpty { throw NotFoundException("証憑がありません") }
        if (invoiceId != null) {
            val latest = query("select max(id) from receipts where invoice_id = ? and deleted_at is null", invoiceId) { it.getLong(1) }.single()
            if (latest == id) throw ConflictException("請求書の PDF です。「請求書」の画面で、請求書ごと削除してください")
        }
        update("update receipts set deleted_at = now(), deleted_by = ? where id = ?", userId, id)
    }

    /** 請求書の PDF なら、請求書の削除・復元と行き違わないよう、先に請求書をロックする */
    private fun Connection.lockInvoiceOf(id: Long): Long? =
        query(
            "select v.id from invoices v join receipts r on r.invoice_id = v.id where r.id = ? and r.company_id = ? for no key update of v",
            id, companyId,
        ) { it.getLong(1) }.singleOrNull()

    fun restore(id: Long) = db.tx {
        lockInvoiceOf(id)
        val invoiceDeleted = query(
            """select exists (select 1 from invoices v where v.id = receipts.invoice_id and v.deleted_at is not null)
               from receipts where id = ? and company_id = ? and deleted_at is not null for update""",
            id, companyId,
        ) { it.getBoolean(1) }.singleOrNull() ?: throw NotFoundException("削除した証憑がありません")
        if (invoiceDeleted) throw ConflictException("削除した請求書の PDF です。「請求書」の画面の「削除済み」から、請求書を元に戻してください")
        update("update receipts set deleted_at = null, deleted_by = null where id = ?", id)
    }

    fun get(id: Long): Receipt? = db.read { query("$SELECT where id = ? and company_id = ?", id, companyId, map = ::map).singleOrNull() }

    fun file(id: Long): Pair<Receipt, ByteArray>? {
        val key = db.read { query("select storage_key from receipts where id = ? and company_id = ?", id, companyId) { it.getString(1) }.singleOrNull() }
            ?: return null
        val bytes = storage.get(key) ?: return null
        return get(id)!! to bytes
    }

    fun search(s: ReceiptSearch): List<Receipt> = db.read {
        val where = mutableListOf("company_id = ?")
        val params = mutableListOf<Any?>(companyId)
        where += if (s.deleted) "deleted_at is not null" else "deleted_at is null"
        s.dateFrom?.let { where += "transaction_date >= ?"; params += Date.valueOf(it) }
        s.dateTo?.let { where += "transaction_date <= ?"; params += Date.valueOf(it) }
        s.amountMin?.let { where += "amount >= ?"; params += it }
        s.amountMax?.let { where += "amount <= ?"; params += it }
        s.partner?.takeIf { it.isNotBlank() }?.let { where += "partner ilike ? escape '\\'"; params += "%${escapeLike(it)}%" }
        if (s.unlinked) where += LINKABLE
        // ひも付け待ちは、新しく撮ったものから
        val order = when {
            s.deleted -> "deleted_at desc, id desc"
            s.unlinked -> "id desc"
            else -> "transaction_date desc nulls last, id desc"
        }
        val sql = "$SELECT where " + where.joinToString(" and ") + " order by $order limit 500"
        query(sql, *params.toTypedArray(), map = ::map)
    }

    private fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun map(rs: ResultSet) = Receipt(
        id = rs.getLong("id"),
        entryId = rs.getLongOrNull("entry_id"),
        originalFilename = rs.getString("original_filename"),
        contentType = rs.getString("content_type"),
        sha256 = rs.getString("sha256"),
        sizeBytes = rs.getLong("size_bytes"),
        transactionDate = rs.getDate("transaction_date")?.toString(),
        amount = rs.getLongOrNull("amount"),
        partner = rs.getString("partner"),
        uploadedAt = rs.getTimestamp("uploaded_at").toInstant().toString(),
        linkable = rs.getBoolean("linkable"),
        invoiceId = rs.getLongOrNull("invoice_id"),
        deletedAt = rs.getTimestamp("deleted_at")?.toInstant()?.toString(),
        deletedBy = rs.getString("deleted_by_name"),
    )

    private companion object {
        /** ひも付けられる証憑の条件（画面の「ひも付け待ち」と同じ） */
        const val LINKABLE = """(receipts.deleted_at is null and (entry_id is null or exists (select 1 from journal_entries j where j.id = receipts.entry_id and j.deleted_at is not null))
            and not exists (select 1 from receipt_inbox i where i.receipt_id = receipts.id and i.status = 'DISMISSED'))"""
        const val SELECT = """select receipts.*, $LINKABLE as linkable,
            (select u.display_name from users u where u.id = receipts.deleted_by) as deleted_by_name from receipts"""
    }
}

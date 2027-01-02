package jp.aoiro.keiri.db

import jp.aoiro.keiri.ai.ReceiptSuggestion
import jp.aoiro.keiri.domain.JournalEntryInput
import jp.aoiro.keiri.domain.Side
import jp.aoiro.keiri.domain.parseDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Date
import java.sql.ResultSet

@Serializable
data class InboxItem(
    val id: Long,
    val receiptId: Long,
    /** PENDING / ANALYZING / READY / FAILED / DONE / DISMISSED */
    val status: String,
    val suggestion: ReceiptSuggestion? = null,
    val error: String? = null,
    val contentType: String,
    val originalFilename: String,
    val createdAt: String,
    val entryId: Long? = null,
)

@Serializable
data class InboxPostRequest(val entry: JournalEntryInput)

@Serializable
data class InboxPostResult(val item: InboxItem, val entry: JournalEntry)

@Serializable
data class UndoRequest(val version: Int)

/** AI に送る縮小画像（なければ原本を送る） */
class AiImage(val bytes: ByteArray, val contentType: String)

/**
 * 撮るだけ受信箱。レシートは届いた時点で証憑として保存し、
 * AI の読み取り結果を利用者が確かめて「OK」したときに仕訳にする。
 */
class InboxRepository(
    private val db: Database,
    private val receipts: ReceiptRepository,
    private val journals: JournalRepository,
    private val equipment: EquipmentRepository,
    private val companyId: Int,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** レシートを証憑として保存し、受信箱に入れる。AI が使えないときは最初から確認待ちにする */
    fun add(filename: String, contentType: String, bytes: ByteArray, aiImage: AiImage?, userId: Int, aiEnabled: Boolean): InboxItem {
        val receipt = receipts.upload(filename, contentType, bytes, null, null, null, null)
        val id = db.tx {
            insertReturningId(
                """insert into receipt_inbox (company_id, receipt_id, status, ai_image, ai_image_type, created_by)
                   values (?, ?, ?, ?, ?, ?)""",
                companyId, receipt.id, if (aiEnabled) "PENDING" else "READY",
                aiImage?.bytes, aiImage?.contentType, userId,
            )
        }
        return get(id)!!
    }

    /** まだ仕訳にしていないもの（読み取り中・確認待ち・失敗）。古い順 */
    fun open(): List<InboxItem> = db.read {
        query(
            "$SELECT where i.company_id = ? and i.status in ('PENDING', 'ANALYZING', 'READY', 'FAILED') and r.deleted_at is null order by i.id",
            companyId, map = ::map,
        )
    }

    fun get(id: Long): InboxItem? = db.read { query("$SELECT where i.id = ? and i.company_id = ?", id, companyId, map = ::map).singleOrNull() }

    /** 内容を確かめて仕訳にする。証憑にも取引日・金額・取引先を記録する（電子帳簿保存法の検索要件） */
    fun post(id: Long, input: JournalEntryInput): InboxPostResult = db.tx {
        val status = lockStatus(id)
        if (status == "DONE") throw ConflictException("このレシートはもう登録済みです")
        if (status == "DISMISSED") throw ConflictException("このレシートは「経費にしない」にしてあります")
        val entry = journals.createIn(this, input.copy(kind = "NORMAL"))
        val amount = input.lines.filter { it.side == Side.D }.sumOf { it.amount }
        val receiptId = query(
            """update receipts set entry_id = ?, transaction_date = ?, amount = ?, partner = ?
               where id = (select receipt_id from receipt_inbox where id = ?) and company_id = ? and deleted_at is null
                 and (entry_id is null or exists (select 1 from journal_entries j where j.id = receipts.entry_id and j.deleted_at is not null))
               returning id""",
            entry.id, Date.valueOf(parseDate(input.entryDate)), amount, input.partner?.ifBlank { null }, id, companyId,
        ) { it.getLong(1) }.singleOrNull() ?: throw ConflictException("このレシートはもう別の仕訳にひも付いています")
        update("update receipt_inbox set status = 'DONE', posted_entry_id = ?, ai_image = null, updated_at = now() where id = ?", entry.id, id)
        InboxPostResult(getIn(this, id)!!, entry.copy(receiptIds = entry.receiptIds + receiptId))
    }

    /** 登録の取り消し: 仕訳を削除し（履歴は残る）、受信箱の確認待ちに戻す */
    fun undo(id: Long, entryVersion: Int): InboxItem = db.tx {
        if (lockStatus(id) != "DONE") throw ConflictException("取り消せるのは登録済みのレシートだけです")
        // 「OK」で作った仕訳だけを消す（その後に証憑を別の仕訳へひも付け直していても、そちらは消さない）
        val entryId = query("select posted_entry_id from receipt_inbox where id = ?", id) { it.getLongOrNull("posted_entry_id") }.single()
            ?: throw ConflictException("取り消せる仕訳がありません")
        journals.deleteIn(this, entryId, entryVersion)
        equipment.deleteByEntryIn(this, entryId)
        update(
            "update receipts set entry_id = null where id = (select receipt_id from receipt_inbox where id = ?) and company_id = ? and entry_id = ?",
            id, companyId, entryId,
        )
        update("update receipt_inbox set status = 'READY', posted_entry_id = null, updated_at = now() where id = ?", id)
        getIn(this, id)!!
    }

    /** 経費にしない（私用の買い物など）。証憑の画面には残る */
    fun dismiss(id: Long): InboxItem = db.tx {
        val status = lockStatus(id)
        if (status == "DONE") throw ConflictException("登録済みのレシートです。仕訳帳から削除してください")
        update("update receipt_inbox set status = 'DISMISSED', ai_image = null, updated_at = now() where id = ?", id)
        getIn(this, id)!!
    }

    /** 読み取りに失敗したものをもう一度読み取る */
    fun retry(id: Long): InboxItem = db.tx {
        if (lockStatus(id) != "FAILED") throw ConflictException("読み取りに失敗したものだけやり直せます")
        update("update receipt_inbox set status = 'PENDING', error = null, updated_at = now() where id = ?", id)
        getIn(this, id)!!
    }

    private fun java.sql.Connection.lockStatus(id: Long): String =
        query("""select i.status from receipt_inbox i join receipts r on r.id = i.receipt_id
               where i.id = ? and i.company_id = ? and r.deleted_at is null for update of i""", id, companyId) { it.getString(1) }
            .singleOrNull() ?: throw NotFoundException("受信箱にありません")

    private fun getIn(conn: java.sql.Connection, id: Long): InboxItem? =
        conn.query("$SELECT where i.id = ? and i.company_id = ?", id, companyId, map = ::map).singleOrNull()

    private fun map(rs: ResultSet) = InboxItem(
        id = rs.getLong("id"),
        receiptId = rs.getLong("receipt_id"),
        status = rs.getString("status"),
        suggestion = rs.getString("suggestion")?.let { json.decodeFromString<ReceiptSuggestion>(it) },
        error = rs.getString("error"),
        contentType = rs.getString("content_type"),
        originalFilename = rs.getString("original_filename"),
        createdAt = rs.getTimestamp("created_at").toInstant().toString(),
        entryId = rs.getLongOrNull("entry_id"),
    )

    private companion object {
        const val SELECT = """select i.id, i.receipt_id, i.status, i.suggestion::text as suggestion, i.error, i.created_at,
                                     r.content_type, r.original_filename, r.entry_id
                              from receipt_inbox i join receipts r on r.id = i.receipt_id"""
    }
}

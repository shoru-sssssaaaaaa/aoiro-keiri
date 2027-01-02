package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.parseDate
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet

/** 「今週のしごと」に出す買う物（BUY）と、期限のある用事（DEADLINE） */
@Serializable
data class Errand(
    val id: Long,
    val kind: String,
    val title: String,
    val note: String?,
    val url: String?,
    val dueOn: String?,
    val doneAt: String?,
    val receiptId: Long?,
)

@Serializable
data class ErrandInput(
    val kind: String,
    val title: String,
    val note: String? = null,
    val url: String? = null,
    val dueOn: String? = null,
)

/** receiptId は買ったときのレシート（証憑）。なければ付けずに完了にする */
@Serializable
data class ErrandDone(val receiptId: Long? = null)

class ErrandRepository(private val db: Database, private val companyId: Int) {
    /** これからのもの。期限の近い順（期限のない物は後ろ） */
    fun open(): List<Errand> = db.read {
        query("select * from errands where company_id = ? and done_at is null order by due_on nulls last, id", companyId, map = ::map)
    }

    /** この7日間に買い終わった物の名前 */
    fun recentlyBought(): List<String> = db.read {
        query("select title from errands where company_id = ? and kind = 'BUY' and done_at > now() - interval '7 days' order by done_at", companyId) { it.getString(1) }
    }

    /** 30日以内か過ぎた期限で、頼んだ人がまだ済ませていないもの（知らせたかどうかは問わない） */
    fun unsettledDeadlines(): List<Errand> = db.read {
        query(
            """select * from errands where company_id = ? and kind = 'DEADLINE' and settled_at is null
               and due_on <= (now() at time zone 'Asia/Tokyo')::date + 30 order by due_on, id""",
            companyId, map = ::map,
        )
    }

    /** 頼んだ人が用事を済ませた・取り消す。済ませたら「今週のしごと」にも出さない */
    fun settle(id: Long, settled: Boolean): Errand = db.tx {
        require(lock(id).kind == "DEADLINE") { "期限のある用事だけです" }
        if (settled) update("update errands set settled_at = now(), done_at = coalesce(done_at, now()) where id = ?", id)
        // 知らせる前に済ませたものは、知らせる前に戻す（済ませたときに done_at も同じ時刻で入れている）
        else update("update errands set done_at = case when done_at = settled_at then null else done_at end, settled_at = null where id = ?", id)
        load(id)
    }

    fun create(input: ErrandInput, userId: Int): Errand = db.tx {
        require(input.kind in KINDS) { "種類が正しくありません" }
        val title = input.title.trim()
        require(title.isNotEmpty()) { if (input.kind == "BUY") "買う物の名前を入れてください" else "用事の名前を入れてください" }
        require(title.length <= 100) { "名前が長すぎます（100文字まで）" }
        val note = input.note?.trim()?.ifEmpty { null }
        require(note == null || note.length <= 500) { "メモが長すぎます（500文字まで）" }
        val url = input.url?.trim()?.ifEmpty { null }
        // 画面でそのままリンクにするので、javascript: などは受け付けない
        require(url == null || (url.length <= 2000 && Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(url))) {
            "リンクは https:// から始まるものを入れてください"
        }
        val due = input.dueOn?.ifBlank { null }?.let { Date.valueOf(parseDate(it, "期限")) }
        require(input.kind != "DEADLINE" || due != null) { "期限の日付を入れてください" }
        val id = insertReturningId(
            "insert into errands (company_id, kind, title, note, url, due_on, created_by) values (?, ?, ?, ?, ?, ?, ?)",
            companyId, input.kind, title, note, url, due, userId,
        )
        load(id)
    }

    fun done(id: Long, receiptId: Long?): Errand = db.tx {
        val current = lock(id)
        if (current.doneAt != null) throw ConflictException("「${current.title}」はもう終わっています")
        if (receiptId != null) {
            require(current.kind == "BUY") { "レシートを付けられるのは買う物だけです" }
            if (query("select 1 from receipts where id = ? and company_id = ? and deleted_at is null", receiptId, companyId) { true }.isEmpty()) {
                throw NotFoundException("レシートがありません")
            }
        }
        update("update errands set done_at = now(), receipt_id = ? where id = ?", receiptId, id)
        load(id)
    }

    /** 完了の取り消し。送ったレシートは証憑なので残る */
    fun reopen(id: Long): Errand = db.tx {
        lock(id)
        update("update errands set done_at = null, receipt_id = null where id = ?", id)
        load(id)
    }

    fun delete(id: Long) = db.tx {
        if (lock(id).doneAt != null) throw ConflictException("終わったものは削除できません")
        update("delete from errands where id = ?", id)
        Unit
    }

    private fun Connection.lock(id: Long): Errand =
        query("select * from errands where id = ? and company_id = ? for update", id, companyId, map = ::map).singleOrNull()
            ?: throw NotFoundException("この用事は見つかりません（削除されたかもしれません）")

    private fun Connection.load(id: Long): Errand =
        query("select * from errands where id = ? and company_id = ?", id, companyId, map = ::map).single()

    private fun map(rs: ResultSet) = Errand(
        id = rs.getLong("id"),
        kind = rs.getString("kind"),
        title = rs.getString("title"),
        note = rs.getString("note"),
        url = rs.getString("url"),
        dueOn = rs.getDate("due_on")?.toString(),
        doneAt = rs.getTimestamp("done_at")?.toInstant()?.toString(),
        receiptId = rs.getLongOrNull("receipt_id"),
    )

    private companion object {
        val KINDS = setOf("BUY", "DEADLINE")
    }
}

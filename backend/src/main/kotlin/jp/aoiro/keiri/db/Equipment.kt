package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.AssetNumber
import jp.aoiro.keiri.domain.EquipmentIssue
import jp.aoiro.keiri.domain.Side
import jp.aoiro.keiri.domain.parseDate
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet

/** 資産管理番号を付けた備品1つ */
@Serializable
data class Equipment(
    val id: Long,
    val assetNo: String,
    val name: String,
    val acquiredOn: String?,
    val cost: Long?,
    val location: String?,
    val memo: String?,
    val entryId: Long?,
    /** 買ったときの仕訳が削除されている */
    val entryDeleted: Boolean,
    val lastCheckedOn: String?,
    val disposedOn: String?,
    val version: Int,
)

@Serializable
data class EquipmentInput(
    /** 空なら、登録のときは自動で付ける */
    val assetNo: String? = null,
    val name: String,
    val acquiredOn: String? = null,
    val cost: Long? = null,
    val location: String? = null,
    val memo: String? = null,
    val disposedOn: String? = null,
    /** 変更のとき、画面で見ていた版 */
    val version: Int? = null,
)

@Serializable
data class EquipmentCheck(/** 棚卸しで確かめた日。null で取り消す */ val date: String?)

@Serializable
data class NextAssetNumber(val assetNo: String)

class EquipmentRepository(private val db: Database, private val companyId: Int) {
    fun list(entryId: Long? = null): List<Equipment> = db.read {
        if (entryId == null) query("$SELECT where q.company_id = ? order by q.asset_no", companyId, map = ::map)
        else query("$SELECT where q.company_id = ? and q.entry_id = ? order by q.id", companyId, entryId, map = ::map)
    }

    fun nextNumber(): NextAssetNumber = db.read { NextAssetNumber(AssetNumber.next(numbers()).single()) }

    /** 取引にひも付かない備品（前から持っていた物など） */
    fun create(input: EquipmentInput): Equipment = db.tx {
        lockNumbers()
        val no = input.assetNo?.ifBlank { null }?.let { unused(it) } ?: AssetNumber.next(numbers()).single()
        val v = checked(input)
        val id = insertReturningId(
            """insert into equipment (company_id, asset_no, name, acquired_on, cost, location, memo, disposed_on)
               values (?, ?, ?, ?, ?, ?, ?, ?)""",
            companyId, no, v.name, v.acquiredOn, input.cost, v.location, v.memo, v.disposedOn,
        )
        load(id)!!
    }

    fun update(id: Long, input: EquipmentInput): Equipment = db.tx {
        lockNumbers()
        val current = load(id) ?: throw NotFoundException(NOT_FOUND)
        if (input.version != current.version) throw ConflictException("ほかの操作で変更されています。画面を開き直してから、もう一度編集してください")
        val no = AssetNumber.normalize(input.assetNo.orEmpty()).let { if (it == current.assetNo) it else unused(it) }
        val v = checked(input)
        update(
            """update equipment set asset_no = ?, name = ?, acquired_on = ?, cost = ?, location = ?, memo = ?, disposed_on = ?, version = version + 1, updated_at = now()
               where id = ? and company_id = ?""",
            no, v.name, v.acquiredOn, input.cost, v.location, v.memo, v.disposedOn, id, companyId,
        )
        load(id)!!
    }

    fun check(id: Long, date: String?): Equipment = db.tx {
        update(
            "update equipment set last_checked_on = ?, updated_at = now() where id = ? and company_id = ?",
            date?.let { Date.valueOf(parseDate(it, "確認した日")) }, id, companyId,
        )
        load(id) ?: throw NotFoundException(NOT_FOUND)
    }

    /** まちがえて付けた番号を消す。手放した物は消さずに廃棄日を入れる */
    fun delete(id: Long) = db.tx {
        if (update("delete from equipment where id = ? and company_id = ?", id, companyId) == 0) throw NotFoundException(NOT_FOUND)
    }

    /** 登録済みの仕訳に番号を付ける */
    fun issue(entry: JournalEntry, issue: EquipmentIssue): List<Equipment> = db.tx { issueIn(this, entry, issue) }

    /** 仕訳の内容（品名・日付・金額）から備品を作り、番号を付ける。仕訳の作成と同じトランザクションで使う */
    fun issueIn(conn: Connection, entry: JournalEntry, issue: EquipmentIssue): List<Equipment> = with(conn) {
        require(entry.kind == "NORMAL" && !entry.deleted) { "この仕訳には資産管理番号を付けられません" }
        require(issue.quantity in 1..AssetNumber.MAX_QUANTITY) { "資産管理番号は1つから${AssetNumber.MAX_QUANTITY}個まで付けられます" }
        val custom = issue.assetNo?.ifBlank { null }
        require(custom == null || issue.quantity == 1) { "番号を自分で決められるのは1つのときだけです" }
        lockNumbers()
        val nos = custom?.let { listOf(unused(it)) } ?: AssetNumber.next(numbers(), issue.quantity)
        // あとから追加した分は、金額を二重に数えないよう空にする
        val first = query("select 1 from equipment where entry_id = ? limit 1", entry.id) { true }.isEmpty()
        val costs = if (first) purchaseCost(entry)?.let { AssetNumber.splitCost(it, issue.quantity) } else null
        val name = nameFrom(entry)
        nos.mapIndexed { i, no ->
            load(
                insertReturningId(
                    "insert into equipment (company_id, asset_no, name, acquired_on, cost, entry_id) values (?, ?, ?, ?, ?, ?)",
                    companyId, no, name, Date.valueOf(entry.entryDate), costs?.get(i), entry.id,
                ),
            )!!
        }
    }

    /** 仕訳を訂正したら、仕訳から写したままの品名・日付・金額も合わせる。備品管理で直した値はそのまま残す */
    fun followIn(conn: Connection, old: JournalEntry, new: JournalEntry) = with(conn) {
        val items = query("$SELECT where q.company_id = ? and q.entry_id = ? order by q.id", companyId, new.id, map = ::map)
        val priced = items.filter { it.cost != null }
        val copied = priced.isNotEmpty() && priced.map { it.cost } == purchaseCost(old)?.let { AssetNumber.splitCost(it, priced.size) }
        val costs = if (copied) purchaseCost(new)?.let { priced.map(Equipment::id).zip(AssetNumber.splitCost(it, priced.size)).toMap() } else null
        for (e in items) {
            val name = if (e.name == nameFrom(old)) nameFrom(new) else e.name
            val date = if (e.acquiredOn == old.entryDate) new.entryDate else e.acquiredOn
            val cost = costs?.get(e.id) ?: e.cost
            if (name == e.name && date == e.acquiredOn && cost == e.cost) continue
            update(
                "update equipment set name = ?, acquired_on = ?, cost = ?, version = version + 1, updated_at = now() where id = ?",
                name, date?.let(Date::valueOf), cost, e.id,
            )
        }
    }

    private fun nameFrom(entry: JournalEntry): String =
        entry.description.trim().ifEmpty { entry.lines.first { it.side == Side.D }.accountName }

    /** 物の代金。経費か固定資産の行が1つのときだけ分かる（事業主貸などは含めず、複数あれば決めない） */
    private fun Connection.purchaseCost(entry: JournalEntry): Long? {
        val purchases = query("select id from accounts where category = 'EXPENSE' or code in ('110', '111')") { it.getInt(1) }.toSet()
        return entry.lines.filter { it.side == Side.D && it.accountId in purchases }.singleOrNull()?.amount
    }

    /** 登録の取り消し: 仕訳と一緒に付けた番号も消す */
    fun deleteByEntryIn(conn: Connection, entryId: Long) {
        conn.update("delete from equipment where entry_id = ? and company_id = ?", entryId, companyId)
    }

    private class Checked(val name: String, val acquiredOn: Date?, val location: String?, val memo: String?, val disposedOn: Date?)

    private fun checked(input: EquipmentInput): Checked {
        require(input.name.isNotBlank()) { "品名を入力してください" }
        require(input.cost == null || input.cost >= 0) { "金額は0円以上で入力してください" }
        return Checked(
            input.name.trim(),
            input.acquiredOn?.ifBlank { null }?.let { Date.valueOf(parseDate(it, "買った日")) },
            input.location?.trim()?.ifEmpty { null },
            input.memo?.trim()?.ifEmpty { null },
            input.disposedOn?.ifBlank { null }?.let { Date.valueOf(parseDate(it, "廃棄・売却した日")) },
        )
    }

    /** 同時に登録しても同じ番号を付けないように、会社ごとに順番に処理する */
    private fun Connection.lockNumbers() {
        query("select pg_advisory_xact_lock(?, ?)", ASSET_NUMBER_LOCK_KEY, companyId) { }
    }

    private fun Connection.numbers(): List<String> =
        query("select asset_no from equipment where company_id = ?", companyId) { it.getString(1) }

    private fun Connection.unused(value: String): String {
        val no = AssetNumber.normalize(value)
        if (no in numbers()) throw ConflictException("資産管理番号「$no」はもう使われています。別の番号にしてください")
        return no
    }

    private fun Connection.load(id: Long): Equipment? =
        query("$SELECT where q.id = ? and q.company_id = ?", id, companyId, map = ::map).singleOrNull()

    private fun map(rs: ResultSet) = Equipment(
        id = rs.getLong("id"),
        assetNo = rs.getString("asset_no"),
        name = rs.getString("name"),
        acquiredOn = rs.getDate("acquired_on")?.toString(),
        cost = rs.getLongOrNull("cost"),
        location = rs.getString("location"),
        memo = rs.getString("memo"),
        entryId = rs.getLongOrNull("entry_id"),
        entryDeleted = rs.getBoolean("entry_deleted"),
        lastCheckedOn = rs.getDate("last_checked_on")?.toString(),
        disposedOn = rs.getDate("disposed_on")?.toString(),
        version = rs.getInt("version"),
    )

    private companion object {
        const val ASSET_NUMBER_LOCK_KEY = 4_810_004
        const val NOT_FOUND = "備品がありません"
        const val SELECT = """select q.*, (e.deleted_at is not null) as entry_deleted
                              from equipment q left join journal_entries e on e.id = q.entry_id"""
    }
}

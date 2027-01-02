package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.Date
import java.time.LocalDate

@Serializable
data class JournalLine(
    val lineNo: Int,
    val side: Side,
    val accountId: Int,
    val accountName: String,
    val amount: Long,
    val taxCode: String,
    val memo: String?,
)

@Serializable
data class JournalEntry(
    val id: Long,
    val entryDate: String,
    val description: String,
    val partner: String?,
    val partnerInvoiceNo: String?,
    val kind: String,
    val version: Int,
    val deleted: Boolean,
    val lines: List<JournalLine>,
    val receiptIds: List<Long>,
)

@Serializable
data class HistoryItem(val version: Int, val operation: String, val changedAt: String, val snapshot: String)

/** 仕訳。訂正・削除はすべて journal_entry_history にスナップショットを残す（優良な電子帳簿の訂正削除履歴要件） */
class JournalRepository(private val db: Database, private val equipment: EquipmentRepository, private val companyId: Int) {
    private val json = Json { encodeDefaults = true }

    fun list(year: Int, includeDeleted: Boolean = false): List<JournalEntry> = db.read {
        val ids = query(
            """select id from journal_entries
               where company_id = ? and entry_date between ? and ? ${if (includeDeleted) "" else "and deleted_at is null"}
               order by entry_date, id""",
            companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { it.getLong(1) }
        ids.map { load(it)!! }
    }

    fun get(id: Long): JournalEntry? = db.read { load(id) }

    fun create(input: JournalEntryInput): JournalEntry {
        JournalValidator.requireValid(input)
        return db.tx { createIn(this, input) }
    }

    /** 同一トランザクション内で使えるように公開（家事按分・減価償却の自動仕訳用） */
    fun createIn(conn: Connection, input: JournalEntryInput): JournalEntry = with(conn) {
        JournalValidator.requireValid(input)
        val id = insertReturningId(
            """insert into journal_entries (company_id, entry_date, description, partner, partner_invoice_no, kind)
               values (?, ?, ?, ?, ?, ?)""",
            companyId, Date.valueOf(parseDate(input.entryDate)), input.description, input.partner?.ifBlank { null },
            input.partnerInvoiceNo?.ifBlank { null }, input.kind,
        )
        insertLines(id, input.lines)
        val entry = load(id)!!
        writeHistory(entry, "CREATE")
        input.equipment?.let { equipment.issueIn(this, entry, it) }
        entry
    }

    fun update(id: Long, input: JournalEntryInput, expectedVersion: Int): JournalEntry {
        JournalValidator.requireValid(input)
        return db.tx {
            val old = load(id)
            val updated = update(
                """update journal_entries
                   set entry_date = ?, description = ?, partner = ?, partner_invoice_no = ?, kind = ?,
                       version = version + 1, updated_at = now()
                   where id = ? and company_id = ? and version = ? and deleted_at is null""",
                Date.valueOf(parseDate(input.entryDate)), input.description, input.partner?.ifBlank { null },
                input.partnerInvoiceNo?.ifBlank { null }, input.kind, id, companyId, expectedVersion,
            )
            if (updated == 0) throw ConflictException("仕訳が見つからないか、他の操作で更新されています")
            update("delete from journal_lines where entry_id = ?", id)
            insertLines(id, input.lines)
            val entry = load(id)!!
            writeHistory(entry, "UPDATE")
            if (old != null) equipment.followIn(this, old, entry)
            entry
        }
    }

    /** 論理削除。履歴は残る。withEquipment は登録直後の取り消し用で、この仕訳に付けた資産管理番号も消す */
    fun delete(id: Long, expectedVersion: Int, withEquipment: Boolean = false) = db.tx {
        deleteIn(this, id, expectedVersion)
        if (withEquipment) equipment.deleteByEntryIn(this, id)
    }

    fun deleteIn(conn: Connection, id: Long, expectedVersion: Int) = with(conn) {
        val updated = update(
            "update journal_entries set deleted_at = now(), version = version + 1 where id = ? and company_id = ? and version = ? and deleted_at is null",
            id, companyId, expectedVersion,
        )
        if (updated == 0) throw ConflictException("仕訳が見つからないか、他の操作で更新されています")
        writeHistory(load(id)!!, "DELETE")
    }

    fun history(id: Long): List<HistoryItem> = db.read {
        query(
            """select h.version, h.operation, h.changed_at, h.snapshot from journal_entry_history h
               join journal_entries e on e.id = h.entry_id where h.entry_id = ? and e.company_id = ? order by h.id""",
            id, companyId,
        ) {
            HistoryItem(it.getInt(1), it.getString(2), it.getTimestamp(3).toInstant().toString(), it.getString(4))
        }
    }

    private fun Connection.insertLines(entryId: Long, lines: List<JournalLineInput>) {
        lines.forEachIndexed { i, l ->
            update(
                "insert into journal_lines (entry_id, line_no, side, account_id, amount, tax_code, memo) values (?, ?, ?, ?, ?, ?, ?)",
                entryId, i + 1, l.side.name, l.accountId, l.amount, l.taxCode, l.memo,
            )
        }
    }

    private fun Connection.writeHistory(entry: JournalEntry, op: String) {
        update(
            "insert into journal_entry_history (entry_id, version, operation, snapshot) values (?, ?, ?, ?::jsonb)",
            entry.id, entry.version, op, json.encodeToString(JournalEntry.serializer(), entry),
        )
    }

    private fun Connection.load(id: Long): JournalEntry? {
        if (query("select 1 from journal_entries where id = ? and company_id = ?", id, companyId) { true }.isEmpty()) return null
        val lines = query(
            """select l.*, a.name as account_name from journal_lines l join accounts a on a.id = l.account_id
               where l.entry_id = ? order by l.line_no""", id,
        ) { rs ->
            JournalLine(
                lineNo = rs.getInt("line_no"),
                side = Side.valueOf(rs.getString("side")),
                accountId = rs.getInt("account_id"),
                accountName = rs.getString("account_name"),
                amount = rs.getLong("amount"),
                taxCode = rs.getString("tax_code"),
                memo = rs.getString("memo"),
            )
        }
        val receiptIds = query("select id from receipts where entry_id = ? and deleted_at is null order by id", id) { it.getLong(1) }
        return query("select * from journal_entries where id = ?", id) { rs ->
            JournalEntry(
                id = rs.getLong("id"),
                entryDate = rs.getDate("entry_date").toString(),
                description = rs.getString("description"),
                partner = rs.getString("partner"),
                partnerInvoiceNo = rs.getString("partner_invoice_no"),
                kind = rs.getString("kind"),
                version = rs.getInt("version"),
                deleted = rs.getTimestamp("deleted_at") != null,
                lines = lines,
                receiptIds = receiptIds,
            )
        }.singleOrNull()
    }
}

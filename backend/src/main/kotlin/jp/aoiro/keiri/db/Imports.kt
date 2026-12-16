package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable

@Serializable
data class ImportRule(val id: Int, val keyword: String, val accountId: Int, val taxCode: String, val partner: String?)

@Serializable
data class ImportRuleInput(val keyword: String, val accountId: Int, val taxCode: String, val partner: String? = null)

@Serializable
enum class Direction { OUT, IN }

/** 明細1行。OUT は出金（費用など / 口座）、IN は入金（口座 / 売上など） */
@Serializable
data class ImportRow(
    val entryDate: String,
    val description: String,
    val partner: String? = null,
    val amount: Long,
    val direction: Direction,
    val sourceAccountId: Int,
    val counterAccountId: Int,
    val taxCode: String = "OUT",
    /** 明細を一意に表すキー（取込元・日付・金額・摘要・同日同内容の連番から作る） */
    val importKey: String,
)

@Serializable
data class ExistingKey(val key: String, val deleted: Boolean)

@Serializable
data class ImportResult(val created: Int, val skipped: Int, val skippedKeys: List<String>)

class ImportRepository(private val db: Database, private val journals: JournalRepository, private val companyId: Int) {
    fun rules(): List<ImportRule> = db.read {
        query("select * from import_rules where company_id = ? order by length(keyword) desc, keyword", companyId) { rs ->
            ImportRule(rs.getInt("id"), rs.getString("keyword"), rs.getInt("account_id"), rs.getString("tax_code"), rs.getString("partner"))
        }
    }

    /** 同じキーワードがあれば上書き */
    fun saveRule(input: ImportRuleInput): ImportRule {
        val keyword = input.keyword.trim()
        require(keyword.isNotEmpty()) { "キーワードを入力してください" }
        db.tx {
            update(
                """insert into import_rules (company_id, keyword, account_id, tax_code, partner) values (?, ?, ?, ?, ?)
                   on conflict (company_id, keyword) do update set account_id = excluded.account_id, tax_code = excluded.tax_code,
                   partner = excluded.partner""",
                companyId, keyword, input.accountId, input.taxCode, input.partner?.ifBlank { null },
            )
        }
        return rules().first { it.keyword == keyword }
    }

    fun deleteRule(id: Int) = db.tx {
        if (update("delete from import_rules where id = ? and company_id = ?", id, companyId) == 0) throw NotFoundException("ルールがありません")
    }

    /** 取込済みのキー（プレビューで重複を示すため）。削除済みの仕訳のキーも含める */
    fun existingKeys(keys: List<String>): List<ExistingKey> = if (keys.isEmpty()) emptyList() else db.read {
        query(
            "select import_key, deleted_at is not null from journal_entries where company_id = ? and import_key = any(?)",
            companyId, createArrayOf("text", keys.toTypedArray()),
        ) { ExistingKey(it.getString(1), it.getBoolean(2)) }
    }

    /** 明細から仕訳を作る。取込済み（同じ importKey）の行は飛ばす。1件でも不正なら何も登録しない */
    fun import(rows: List<ImportRow>): ImportResult {
        require(rows.isNotEmpty()) { "取り込む明細がありません" }
        require(rows.size <= 2000) { "一度に取り込めるのは2000件までです" }
        require(rows.map { it.importKey }.toSet().size == rows.size) { "同じ取込キーの行が重複しています" }
        val inputs = rows.map { it to toEntry(it) }
        val errors = inputs.flatMapIndexed { i, (_, entry) -> JournalValidator.validate(entry).map { "${i + 1}行目: $it" } }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return db.tx {
            val existing = query(
                "select import_key from journal_entries where company_id = ? and import_key = any(?)",
                companyId, createArrayOf("text", rows.map { it.importKey }.toTypedArray()),
            ) { it.getString(1) }.toSet()
            var created = 0
            inputs.forEach { (row, entry) ->
                if (row.importKey in existing) return@forEach
                val saved = journals.createIn(this, entry)
                update("update journal_entries set import_key = ? where id = ? and company_id = ?", row.importKey, saved.id, companyId)
                created++
            }
            ImportResult(created, existing.size, existing.toList())
        }
    }

    private fun toEntry(row: ImportRow): JournalEntryInput {
        val counter = JournalLineInput(if (row.direction == Direction.OUT) Side.D else Side.C, row.counterAccountId, row.amount, row.taxCode)
        val source = JournalLineInput(if (row.direction == Direction.OUT) Side.C else Side.D, row.sourceAccountId, row.amount)
        return JournalEntryInput(
            entryDate = row.entryDate,
            description = row.description,
            partner = row.partner,
            lines = if (row.direction == Direction.OUT) listOf(counter, source) else listOf(source, counter),
        )
    }
}


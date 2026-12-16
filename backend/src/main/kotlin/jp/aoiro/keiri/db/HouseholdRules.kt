package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable
import java.sql.Date
import java.time.LocalDate

@Serializable
data class HouseholdRule(
    val id: Int,
    val name: String,
    val accountId: Int,
    val keyword: String?,
    val businessRatio: Double,
    val basis: String,
    val basisBusiness: Double?,
    val basisTotal: Double?,
    val memo: String?,
)

@Serializable
data class HouseholdRuleInput(
    val name: String,
    val accountId: Int,
    val keyword: String? = null,
    val businessRatio: Double,
    val basis: String = "OTHER",
    val basisBusiness: Double? = null,
    val basisTotal: Double? = null,
    val memo: String? = null,
)

private const val HOUSEHOLD_LOCK_KEY = 4_810_001
private val BASES = setOf("AREA", "TIME", "OTHER")

/** 家事按分のルールと、年末の振替仕訳 */
class HouseholdRepository(private val db: Database, private val journals: JournalRepository, private val companyId: Int) {
    fun rules(): List<HouseholdRule> = db.read {
        query(
            """select r.* from household_rules r join accounts a on a.id = r.account_id
               where r.company_id = ?
               order by a.sort_order, r.keyword nulls first, r.id""",
            companyId,
        ) { rs ->
            HouseholdRule(
                id = rs.getInt("id"),
                name = rs.getString("name"),
                accountId = rs.getInt("account_id"),
                keyword = rs.getString("keyword"),
                businessRatio = rs.getBigDecimal("business_ratio").toDouble(),
                basis = rs.getString("basis"),
                basisBusiness = rs.getBigDecimal("basis_business")?.toDouble(),
                basisTotal = rs.getBigDecimal("basis_total")?.toDouble(),
                memo = rs.getString("memo"),
            )
        }
    }

    fun create(input: HouseholdRuleInput): HouseholdRule {
        val clean = validate(input)
        val id = db.tx {
            checkAccount(clean.accountId)
            checkDuplicate(clean, null)
            insertReturningId(
                """insert into household_rules (company_id, name, account_id, keyword, business_ratio, basis, basis_business, basis_total, memo)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                companyId, clean.name, clean.accountId, clean.keyword, clean.businessRatio.toBigDecimal(), clean.basis,
                clean.basisBusiness?.toBigDecimal(), clean.basisTotal?.toBigDecimal(), clean.memo,
            ).toInt()
        }
        return rules().first { it.id == id }
    }

    fun update(id: Int, input: HouseholdRuleInput): HouseholdRule {
        val clean = validate(input)
        db.tx {
            checkAccount(clean.accountId)
            checkDuplicate(clean, id)
            val n = update(
                """update household_rules set name = ?, account_id = ?, keyword = ?, business_ratio = ?, basis = ?,
                          basis_business = ?, basis_total = ?, memo = ? where id = ? and company_id = ?""",
                clean.name, clean.accountId, clean.keyword, clean.businessRatio.toBigDecimal(), clean.basis,
                clean.basisBusiness?.toBigDecimal(), clean.basisTotal?.toBigDecimal(), clean.memo, id, companyId,
            )
            if (n == 0) throw NotFoundException("按分ルールがありません")
        }
        return rules().first { it.id == id }
    }

    fun delete(id: Int) = db.tx {
        if (update("delete from household_rules where id = ? and company_id = ?", id, companyId) == 0) throw NotFoundException("按分ルールがありません")
    }

    private fun validate(input: HouseholdRuleInput): HouseholdRuleInput {
        val name = input.name.trim()
        require(name.isNotEmpty()) { "ルールの名前を入力してください（例: マンション管理費）" }
        require(input.businessRatio in 0.0..100.0) { "事業で使う割合は 0〜100% で指定してください" }
        require(input.basis in BASES) { "割合の根拠が不正です" }
        require(input.basisBusiness == null || input.basisBusiness >= 0) { "事業で使う広さ・時間は 0 以上で入力してください" }
        require(input.basisTotal == null || input.basisTotal > 0) { "全体の広さ・時間は 0 より大きい数で入力してください" }
        require(input.basisBusiness == null || input.basisTotal == null || input.basisBusiness <= input.basisTotal) {
            "事業で使う広さ・時間が全体より大きくなっています"
        }
        return input.copy(
            name = name.take(100),
            keyword = input.keyword?.trim()?.takeIf { it.isNotEmpty() }?.take(100),
            memo = input.memo?.trim()?.takeIf { it.isNotEmpty() }?.take(1000),
        )
    }

    private fun java.sql.Connection.checkAccount(accountId: Int) {
        val code = query("select code, category from accounts where id = ?", accountId) { it.getString(1) to it.getString(2) }.singleOrNull()
            ?: throw IllegalArgumentException("存在しない科目です")
        require(code.second == "EXPENSE") { "按分できるのは経費の科目だけです" }
        // 減価償却費は資産ごとの事業割合で計算済みなので、科目での按分はしない
        require(code.first != "511") { "減価償却費の事業割合は固定資産ごとに設定してください" }
    }

    private fun java.sql.Connection.checkDuplicate(input: HouseholdRuleInput, selfId: Int?) {
        val dup = query(
            """select name from household_rules where company_id = ? and account_id = ? and id <> ?
               and ((cast(? as text) is null and keyword is null) or keyword = ?)""",
            companyId, input.accountId, selfId ?: -1, input.keyword, input.keyword,
        ) { it.getString(1) }.firstOrNull()
        if (dup != null) {
            throw ConflictException(
                if (input.keyword == null) "この科目全体のルール「$dup」が既にあります。そちらを編集してください"
                else "同じ科目・同じキーワードのルール「$dup」が既にあります",
            )
        }
    }

    /** 家事按分の振替額（プレビュー）。HOUSEHOLD・DEPRECIATION 仕訳は集計から除いて二重按分を防ぐ */
    fun preview(year: Int): List<HouseholdAdjustment> {
        val rules = rules()
        if (rules.isEmpty()) return emptyList()
        val (names, lines) = db.read {
            val names = query("select id, name from accounts") { it.getInt(1) to it.getString(2) }.toMap()
            val lines = query(
                """select l.account_id,
                          case when l.side = 'D' then l.amount else -l.amount end as amount,
                          concat_ws(' ', e.partner, e.description, l.memo) as text
                   from journal_lines l
                   join journal_entries e on e.id = l.entry_id
                   join accounts a on a.id = l.account_id
                   where a.category = 'EXPENSE' and a.code <> '511'
                     and e.company_id = ? and e.deleted_at is null and e.kind not in ('HOUSEHOLD', 'DEPRECIATION') and e.entry_date between ? and ?""",
                companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
            ) { ExpenseLine(it.getInt(1), it.getLong(2), it.getString(3) ?: "") }
            names to lines
        }
        return HouseholdAllocator.allocate(
            rules.map { AllocationRule(it.id, it.name, it.accountId, it.keyword, it.businessRatio) },
            lines,
        ) { names[it] ?: "" }
    }

    /** 家事按分仕訳を作成（借方 事業主貸 / 貸方 各経費）。既存の HOUSEHOLD 仕訳がある年は作らない */
    fun createEntry(year: Int): JournalEntry {
        val adjustments = preview(year).filter { it.privatePortion > 0 }
        require(adjustments.isNotEmpty()) { "按分する経費がありません（按分ルールを設定し、対象の支払いを記帳してください）" }
        return db.tx {
            // 同時実行（ボタンの連打など）で二重に作られないよう、年ごとにロックしてから確認する
            query("select pg_advisory_xact_lock(?, ?)", HOUSEHOLD_LOCK_KEY, companyYearLockKey(companyId, year)) { }
            val exists = query(
                "select count(*) from journal_entries where company_id = ? and kind = 'HOUSEHOLD' and deleted_at is null and entry_date between ? and ?",
                companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
            ) { it.getInt(1) }.single()
            if (exists > 0) throw ConflictException("$year 年の家事按分仕訳は作成済みです。削除してから作り直してください")
            val ownerDrawId = query("select id from accounts where code = '190'") { it.getInt(1) }.single()
            val lines = listOf(JournalLineInput(Side.D, ownerDrawId, adjustments.sumOf { it.privatePortion })) +
                adjustments.map {
                    JournalLineInput(Side.C, it.accountId, it.privatePortion, memo = "家事分 ${formatPercent(100 - it.businessRatio)}%（${it.ruleName}）")
                }
            journals.createIn(this, JournalEntryInput("$year-12-31", "家事按分", kind = "HOUSEHOLD", lines = lines))
        }
    }
}

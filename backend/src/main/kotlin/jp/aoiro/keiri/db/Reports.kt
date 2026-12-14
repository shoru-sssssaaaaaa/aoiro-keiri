package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable
import java.sql.Date
import java.time.LocalDate

@Serializable
data class TrialBalanceRow(
    val accountId: Int,
    val code: String,
    val name: String,
    val category: String,
    val debit: Long,
    val credit: Long,
    /** 正常残高側で見た残高（資産・費用は借方、負債・資本・収益は貸方） */
    val balance: Long,
)

@Serializable
data class ProfitAndLoss(
    val year: Int,
    val revenue: List<TrialBalanceRow>,
    val expenses: List<TrialBalanceRow>,
    val totalRevenue: Long,
    val totalExpenses: Long,
    /** 青色申告特別控除前の所得金額 */
    val incomeBeforeBlueDeduction: Long,
)

private const val HOUSEHOLD_LOCK_KEY = 4_810_001

internal fun formatPercent(value: Double): String =
    java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

class ReportRepository(private val db: Database) {
    fun trialBalance(year: Int): List<TrialBalanceRow> = db.read {
        query(
            """select a.id, a.code, a.name, a.category,
                      coalesce(sum(case when l.side = 'D' then l.amount end), 0) as debit,
                      coalesce(sum(case when l.side = 'C' then l.amount end), 0) as credit
               from accounts a
               left join journal_lines l on l.account_id = a.id
                    and l.entry_id in (select id from journal_entries
                                       where deleted_at is null and entry_date between ? and ?)
               group by a.id order by a.sort_order, a.code""",
            Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { rs ->
            val category = rs.getString("category")
            val debit = rs.getLong("debit")
            val credit = rs.getLong("credit")
            TrialBalanceRow(
                accountId = rs.getInt("id"),
                code = rs.getString("code"),
                name = rs.getString("name"),
                category = category,
                debit = debit,
                credit = credit,
                balance = if (category == "ASSET" || category == "EXPENSE") debit - credit else credit - debit,
            )
        }
    }

    fun profitAndLoss(year: Int): ProfitAndLoss {
        val tb = trialBalance(year)
        val revenue = tb.filter { it.category == "REVENUE" }
        val expenses = tb.filter { it.category == "EXPENSE" }
        val totalRevenue = revenue.sumOf { it.balance }
        val totalExpenses = expenses.sumOf { it.balance }
        return ProfitAndLoss(year, revenue, expenses, totalRevenue, totalExpenses, totalRevenue - totalExpenses)
    }

    /** 課税売上の税区分ごとの税込合計（貸方 − 借方） */
    fun taxableSales(year: Int): Map<String, Long> = db.read {
        query(
            """select l.tax_code, sum(case when l.side = 'C' then l.amount else -l.amount end)
               from journal_lines l
               join journal_entries e on e.id = l.entry_id
               join tax_categories t on t.code = l.tax_code
               where e.deleted_at is null and e.entry_date between ? and ? and t.kind = 'SALES'
               group by l.tax_code""",
            Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { it.getString(1) to it.getLong(2) }.toMap()
    }

    fun consumptionTax(year: Int, method: ConsumptionTaxMethod): ConsumptionTaxResult {
        val sales = taxableSales(year)
        return ConsumptionTaxCalculator.calculate(method, sales["SALES10"] ?: 0, sales["SALES8"] ?: 0)
    }

    fun setting(key: String): String? = db.read {
        query("select value from app_settings where key = ?", key) { it.getString(1) }.singleOrNull()
    }

    /** 家事按分の振替額（プレビュー）。HOUSEHOLD 仕訳は集計から除いて二重按分を防ぐ */
    fun householdPreview(year: Int): List<HouseholdAdjustment> = db.read {
        query(
            """select a.id, a.name, a.business_ratio,
                      coalesce(sum(case when l.side = 'D' then l.amount else -l.amount end), 0) as total
               from accounts a
               join journal_lines l on l.account_id = a.id
               join journal_entries e on e.id = l.entry_id
               where a.category = 'EXPENSE' and a.business_ratio is not null and a.business_ratio < 100
                 and a.code <> '511'
                 and e.deleted_at is null and e.kind not in ('HOUSEHOLD', 'DEPRECIATION') and e.entry_date between ? and ?
               group by a.id order by a.sort_order""",
            Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { rs ->
            val ratio = rs.getBigDecimal("business_ratio").toDouble()
            val total = rs.getLong("total")
            HouseholdAdjustment(rs.getInt("id"), rs.getString("name"), total, ratio,
                if (total > 0) HouseholdAllocator.privatePortion(total, ratio) else 0)
        }.filter { it.privatePortion > 0 }
    }

    /** 家事按分仕訳を作成（借方 事業主貸 / 貸方 各経費）。既存の HOUSEHOLD 仕訳がある年は作らない */
    fun createHouseholdEntry(year: Int, journals: JournalRepository): JournalEntry {
        val adjustments = householdPreview(year)
        require(adjustments.isNotEmpty()) { "按分対象の経費がありません（科目の事業割合を設定してください）" }
        return db.tx {
            // 同時実行（ボタンの連打など）で二重に作られないよう、年ごとにロックしてから確認する
            query("select pg_advisory_xact_lock(?, ?)", HOUSEHOLD_LOCK_KEY, year) { }
            val exists = query(
                "select count(*) from journal_entries where kind = 'HOUSEHOLD' and deleted_at is null and entry_date between ? and ?",
                Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
            ) { it.getInt(1) }.single()
            if (exists > 0) throw ConflictException("$year 年の家事按分仕訳は作成済みです。削除してから作り直してください")
            val ownerDrawId = query("select id from accounts where code = '190'") { it.getInt(1) }.single()
            val lines = listOf(JournalLineInput(Side.D, ownerDrawId, adjustments.sumOf { it.privatePortion })) +
                adjustments.map { JournalLineInput(Side.C, it.accountId, it.privatePortion, memo = "家事分 ${formatPercent(100 - it.businessRatio)}%") }
            journals.createIn(this, JournalEntryInput("$year-12-31", "家事按分", kind = "HOUSEHOLD", lines = lines))
        }
    }
}

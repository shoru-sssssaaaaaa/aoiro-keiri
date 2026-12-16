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
}

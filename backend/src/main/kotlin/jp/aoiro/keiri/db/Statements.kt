package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.Date
import java.time.LocalDate

@Serializable
data class StatementLine(val label: String, val amount: Long)

@Serializable
data class MonthlyRow(val month: Int, val sales: Long, val purchases: Long)

@Serializable
data class RentRow(val partner: String, val total: Long, val deductible: Long)

@Serializable
data class BalanceSheetRow(val accountId: Int, val name: String, val opening: Long, val closing: Long)

@Serializable
data class BalanceSheet(
    val assets: List<BalanceSheetRow>,
    val liabilities: List<BalanceSheetRow>,
    val capitalOpening: Long,
    val capitalClosing: Long,
    val incomeBeforeBlueDeduction: Long,
    val totalAssetsOpening: Long,
    val totalAssetsClosing: Long,
    val totalLiabilitiesAndCapitalOpening: Long,
    val totalLiabilitiesAndCapitalClosing: Long,
)

/** 青色申告決算書（一般用）の各ページに対応する数字 */
@Serializable
data class BlueReturnStatement(
    val year: Int,
    // 1ページ目: 損益計算書
    val sales: Long,
    val purchases: Long,
    val grossProfit: Long,
    val expenses: List<StatementLine>,
    val totalExpenses: Long,
    val miscIncome: Long,
    val incomeBeforeBlueDeduction: Long,
    val blueDeductionMaximum: Long,
    val blueDeduction: Long,
    val income: Long,
    // 2ページ目: 月別売上・仕入
    val monthly: List<MonthlyRow>,
    // 3ページ目: 減価償却・地代家賃
    val depreciation: List<DepreciationRow>,
    val rent: List<RentRow>,
    // 4ページ目: 貸借対照表
    val balanceSheet: BalanceSheet,
)

class StatementRepository(
    private val db: Database,
    private val reports: ReportRepository,
    private val fixedAssets: FixedAssetRepository,
    private val journals: JournalRepository,
    private val household: HouseholdRepository,
    private val companyId: Int,
) {
    /** company_id = ? and ... entry_date between ? and ? の3つのパラメータ */
    private fun yearRange(year: Int) = arrayOf<Any?>(companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)))

    fun blueReturn(year: Int, blueDeductionMaximum: Long): BlueReturnStatement {
        val tb = reports.trialBalance(year)
        val accounts = AccountRepository(db).list().associateBy { it.id }
        fun byCode(code: String) = tb.firstOrNull { it.code == code }?.balance ?: 0
        val sales = byCode("401")
        val misc = byCode("402")
        val purchases = byCode("450")
        val expenseRows = tb.filter { it.category == "EXPENSE" && it.code != "450" && it.balance != 0L }
        val expenses = expenseRows
            .groupBy { accounts[it.accountId]?.statementLine ?: it.name }
            .map { (label, rows) -> StatementLine(label, rows.sumOf { it.balance }) }
        val totalExpenses = expenses.sumOf { it.amount }
        val incomeBefore = sales + misc - purchases - totalExpenses
        val deduction = BlueDeduction.amount(incomeBefore, blueDeductionMaximum, year)
        return BlueReturnStatement(
            year = year,
            sales = sales,
            purchases = purchases,
            // ⑦ 差引金額 = 売上（雑収入を含む）− 売上原価（棚卸は 0 として仕入のみ）
            grossProfit = sales + misc - purchases,
            expenses = expenses,
            totalExpenses = totalExpenses,
            miscIncome = misc,
            incomeBeforeBlueDeduction = incomeBefore,
            blueDeductionMaximum = blueDeductionMaximum,
            blueDeduction = deduction,
            income = incomeBefore - deduction,
            monthly = monthly(year),
            depreciation = fixedAssets.depreciation(year).filter { it.asset.inServiceDuring(year) },
            rent = rent(year),
            balanceSheet = balanceSheet(year, tb, incomeBefore),
        )
    }

    private fun monthly(year: Int): List<MonthlyRow> {
        val rows = db.read {
            query(
                """select extract(month from e.entry_date)::int as m, a.code,
                          sum(case when l.side = 'C' then l.amount else -l.amount end) as credit_net
                   from journal_lines l
                   join journal_entries e on e.id = l.entry_id
                   join accounts a on a.id = l.account_id
                   where e.company_id = ? and e.deleted_at is null and e.entry_date between ? and ? and a.code in ('401', '450')
                   group by m, a.code""",
                *yearRange(year),
            ) { Triple(it.getInt(1), it.getString(2), it.getLong(3)) }
        }
        return (1..12).map { m ->
            MonthlyRow(
                month = m,
                sales = rows.filter { it.first == m && it.second == "401" }.sumOf { it.third },
                purchases = -rows.filter { it.first == m && it.second == "450" }.sumOf { it.third },
            )
        }
    }

    /**
     * 地代家賃の内訳。必要経費算入額は損益計算書の地代家賃と一致させるため、
     * 実際に記帳した家事按分（HOUSEHOLD 仕訳の貸方）を、按分ルールの割合で重み付けして支払先ごとに配る。
     */
    private fun rent(year: Int): List<RentRow> {
        val householdCredit = db.read {
            query(
                """select coalesce(sum(case when l.side = 'C' then l.amount else -l.amount end), 0)
                   from journal_lines l
                   join journal_entries e on e.id = l.entry_id
                   join accounts a on a.id = l.account_id
                   where e.company_id = ? and e.deleted_at is null and e.kind = 'HOUSEHOLD' and e.entry_date between ? and ? and a.code = '516'""",
                *yearRange(year),
            ) { it.getLong(1) }.single()
        }
        val lines = db.read {
            query(
                """select coalesce(nullif(e.partner, ''), '（取引先未入力）') as partner, l.account_id,
                          case when l.side = 'D' then l.amount else -l.amount end as amount,
                          concat_ws(' ', e.partner, e.description, l.memo) as text
                   from journal_lines l
                   join journal_entries e on e.id = l.entry_id
                   join accounts a on a.id = l.account_id
                   where e.company_id = ? and e.deleted_at is null and e.kind not in ('HOUSEHOLD', 'DEPRECIATION') and e.entry_date between ? and ? and a.code = '516'""",
                *yearRange(year),
            ) { it.getString(1) to ExpenseLine(it.getInt(2), it.getLong(3), it.getString(4) ?: "") }
        }
        val rules = household.rules().map { AllocationRule(it.id, it.name, it.accountId, it.keyword, it.businessRatio) }
        return RentBreakdown.distribute(lines, rules, householdCredit).map { RentRow(it.partner, it.total, it.deductible) }
    }

    private fun balanceSheet(year: Int, tb: List<TrialBalanceRow>, incomeBefore: Long): BalanceSheet {
        val opening = db.read {
            query(
                """select l.account_id, sum(case when l.side = 'D' then l.amount else -l.amount end)
                   from journal_lines l join journal_entries e on e.id = l.entry_id
                   where e.company_id = ? and e.deleted_at is null and e.kind = 'OPENING' and e.entry_date between ? and ?
                   group by l.account_id""",
                *yearRange(year),
            ) { it.getInt(1) to it.getLong(2) }.toMap()
        }
        fun row(r: TrialBalanceRow): BalanceSheetRow {
            val debitNet = opening[r.accountId] ?: 0
            val openingBalance = if (r.category == "ASSET") debitNet else -debitNet
            return BalanceSheetRow(r.accountId, r.name, openingBalance, r.balance)
        }
        val assets = tb.filter { it.category == "ASSET" }.map(::row).filter { it.opening != 0L || it.closing != 0L }
        val liabilities = tb.filter { it.category == "LIABILITY" }.map(::row).filter { it.opening != 0L || it.closing != 0L }
        val capital = tb.firstOrNull { it.code == OpeningCarryForward.CAPITAL_CODE }?.let(::row)
        val capitalOpening = capital?.opening ?: 0
        val capitalClosing = capital?.closing ?: 0
        return BalanceSheet(
            assets = assets,
            liabilities = liabilities,
            capitalOpening = capitalOpening,
            capitalClosing = capitalClosing,
            incomeBeforeBlueDeduction = incomeBefore,
            totalAssetsOpening = assets.sumOf { it.opening },
            totalAssetsClosing = assets.sumOf { it.closing },
            totalLiabilitiesAndCapitalOpening = liabilities.sumOf { it.opening } + capitalOpening,
            totalLiabilitiesAndCapitalClosing = liabilities.sumOf { it.closing } + capitalClosing + incomeBefore,
        )
    }

    // ---- 期首残高 ----

    fun openingBalances(year: Int): List<OpeningBalance> = db.read {
        query(
            """select l.account_id, a.category, sum(case when l.side = 'D' then l.amount else -l.amount end)
               from journal_lines l join journal_entries e on e.id = l.entry_id join accounts a on a.id = l.account_id
               where e.company_id = ? and e.deleted_at is null and e.kind = 'OPENING' and e.entry_date between ? and ?
                 and a.category in ('ASSET', 'LIABILITY')
               group by l.account_id, a.category""",
            *yearRange(year),
        ) { OpeningBalance(it.getInt(1), if (it.getString(2) == "ASSET") it.getLong(3) else -it.getLong(3)) }
    }.filter { it.amount != 0L }

    fun carryForward(year: Int): List<OpeningBalance> =
        OpeningCarryForward.fromClosing(reports.trialBalance(year - 1).map { ClosingBalance(it.accountId, it.code, it.category, it.balance) })

    /** 期首残高仕訳（1月1日付、種別 OPENING）を置き換える。元入金は差額で自動計算 */
    fun saveOpening(year: Int, balances: List<OpeningBalance>): JournalEntry? {
        val accounts = AccountRepository(db).list().associateBy { it.id }
        balances.forEach {
            val a = accounts[it.accountId] ?: throw ValidationException(listOf("存在しない科目です: ${it.accountId}"))
            require(a.category == "ASSET" || a.category == "LIABILITY") { "期首残高は資産・負債の科目に入力してください: ${a.name}" }
            require(a.code !in setOf(OpeningCarryForward.OWNER_DRAW_CODE, OpeningCarryForward.WITHHOLDING_CODE, OpeningCarryForward.OWNER_CONTRIBUTION_CODE)) {
                "事業主貸・源泉所得税・事業主借は期首に 0 になるため入力できません"
            }
        }
        val nonZero = balances.filter { it.amount != 0L }
        val capitalId = accounts.values.first { it.code == OpeningCarryForward.CAPITAL_CODE }.id
        return db.tx {
            lockYear(OPENING_LOCK_KEY, year)
            deleteEntriesOfKind("OPENING", year)
            if (nonZero.isEmpty()) return@tx null
            val lines = nonZero.map {
                val isAsset = accounts.getValue(it.accountId).category == "ASSET"
                // マイナス残高（当座借越など）は反対側に計上
                val side = if ((it.amount > 0) == isAsset) Side.D else Side.C
                JournalLineInput(side, it.accountId, kotlin.math.abs(it.amount))
            }.toMutableList()
            val capital = OpeningCarryForward.capital(nonZero) { accounts.getValue(it).category }
            if (capital != 0L) lines += JournalLineInput(if (capital > 0) Side.C else Side.D, capitalId, kotlin.math.abs(capital))
            journals.createIn(this, JournalEntryInput("$year-01-01", "期首残高", kind = "OPENING", lines = lines))
        }
    }

    // ---- 減価償却仕訳 ----

    /** 減価償却費の仕訳（12月31日付、直接法）。事業割合以外は事業主貸 */
    fun createDepreciationEntry(year: Int): JournalEntry {
        val rows = fixedAssets.depreciation(year).filter { it.result.depreciation > 0 }
        require(rows.isNotEmpty()) { "$year 年に償却する固定資産がありません" }
        val accounts = AccountRepository(db).list()
        val expenseId = accounts.first { it.code == "511" }.id
        val ownerDrawId = accounts.first { it.code == OpeningCarryForward.OWNER_DRAW_CODE }.id
        // 資産の取得が記帳されていない（経費で処理済みなど）と二重に経費化されるため、科目残高を確認する
        val balances = reports.trialBalance(year).associate { it.accountId to it.balance }
        rows.groupBy { it.asset.accountId }.forEach { (accountId, list) ->
            val needed = list.sumOf { it.result.depreciation }
            val available = balances[accountId] ?: 0
            if (available < needed) {
                val name = accounts.first { it.id == accountId }.name
                throw ValidationException(listOf(
                    "${name}の残高（$available 円）が償却額（$needed 円）より少ないため作成できません。" +
                        "資産の購入を「$name」で仕訳するか、期首残高に入れてください。経費で処理済みの資産は固定資産台帳に登録しないでください",
                ))
            }
        }
        val deductible = rows.sumOf { it.result.deductible }
        val private = rows.sumOf { it.result.depreciation - it.result.deductible }
        val lines = buildList {
            if (deductible > 0) add(JournalLineInput(Side.D, expenseId, deductible))
            if (private > 0) add(JournalLineInput(Side.D, ownerDrawId, private, memo = "減価償却費の家事分"))
            rows.forEach { add(JournalLineInput(Side.C, it.asset.accountId, it.result.depreciation, memo = it.asset.name)) }
        }
        return db.tx {
            lockYear(DEPRECIATION_LOCK_KEY, year)
            val exists = query(
                "select count(*) from journal_entries where company_id = ? and kind = 'DEPRECIATION' and deleted_at is null and entry_date between ? and ?",
                *yearRange(year),
            ) { it.getInt(1) }.single()
            if (exists > 0) throw ConflictException("$year 年の減価償却仕訳は作成済みです。削除してから作り直してください")
            journals.createIn(this, JournalEntryInput("$year-12-31", "減価償却費", kind = "DEPRECIATION", lines = lines))
        }
    }

    private fun Connection.lockYear(key: Int, year: Int) {
        query("select pg_advisory_xact_lock(?, ?)", key, companyYearLockKey(companyId, year)) { }
    }

    private fun Connection.deleteEntriesOfKind(kind: String, year: Int) {
        val ids = query(
            "select id, version from journal_entries where kind = ? and company_id = ? and deleted_at is null and entry_date between ? and ?",
            kind, *yearRange(year),
        ) { it.getLong(1) to it.getInt(2) }
        ids.forEach { (id, version) -> journals.deleteIn(this, id, version) }
    }

    private companion object {
        const val OPENING_LOCK_KEY = 4_810_002
        const val DEPRECIATION_LOCK_KEY = 4_810_003
    }
}

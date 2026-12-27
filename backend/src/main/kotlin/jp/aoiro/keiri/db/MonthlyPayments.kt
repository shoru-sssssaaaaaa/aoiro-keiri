package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.HouseholdAllocator
import jp.aoiro.keiri.domain.MonthlyPayments
import jp.aoiro.keiri.domain.MonthlyRule
import jp.aoiro.keiri.domain.PaidExpense
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.Date
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

@Serializable
data class MonthlyPaymentInput(
    val name: String,
    val accountId: Int,
    val keyword: String? = null,
    /** 支払日のめやす（1〜31。31 は月末） */
    val dueDay: Int? = null,
    /** yyyy-MM */
    val startMonth: String,
    val endMonth: String? = null,
)

@Serializable
data class MonthlyPaidEntry(val id: Long, val date: String, val amount: Long)

/** ある月の状態。支払日を過ぎたかどうかは、画面の日付で決める */
@Serializable
data class MonthlyPaymentMonth(val month: String, val entries: List<MonthlyPaidEntry>, val skipped: Boolean)

/** 前回の内容。抜けた月を登録するときの初期値にする */
@Serializable
data class MonthlyLastPaid(
    val date: String,
    /** 毎回同じ金額のときだけ入る */
    val fixedAmount: Long?,
    val partner: String?,
    val partnerInvoiceNo: String?,
    val taxCode: String,
    /** 支払方法（貸方の科目）。貸方が1つのときだけ入る */
    val paymentCode: String?,
)

@Serializable
data class MonthlyPayment(
    val id: Int,
    val name: String,
    val accountId: Int,
    val accountName: String,
    val keyword: String?,
    val dueDay: Int?,
    val startMonth: String,
    val endMonth: String?,
    val months: List<MonthlyPaymentMonth>,
    val last: MonthlyLastPaid?,
)

@Serializable
data class MonthlySuggestion(
    val name: String,
    val keyword: String,
    val accountId: Int,
    val accountName: String,
    val dueDay: Int,
    val startMonth: String,
    val amount: Long,
)

@Serializable
data class MonthlyPaymentReport(val payments: List<MonthlyPayment>, val suggestions: List<MonthlySuggestion>)

/** 毎月の支払いの登録もれを見つける */
class MonthlyPaymentRepository(private val db: Database, private val companyId: Int) {
    fun report(year: Int): MonthlyPaymentReport = db.read {
        val names = query("select id, name from accounts") { it.getInt(1) to it.getString(2) }.toMap()
        val rows = query(
            """select p.* from monthly_payments p join accounts a on a.id = p.account_id
               where p.company_id = ? order by a.sort_order, p.id""",
            companyId,
        ) { rs ->
            rs.getString("name") to MonthlyRule(
                id = rs.getInt("id"),
                accountId = rs.getInt("account_id"),
                keyword = rs.getString("keyword"),
                dueDay = rs.getLongOrNull("due_day")?.toInt(),
                start = YearMonth.from(rs.getDate("start_month").toLocalDate()),
                end = rs.getDate("end_month")?.toLocalDate()?.let(YearMonth::from),
            )
        }
        val rules = rows.map { it.second }
        val skips = query(
            "select s.payment_id, s.month from monthly_payment_skips s join monthly_payments p on p.id = s.payment_id where p.company_id = ?",
            companyId,
        ) { it.getInt(1) to YearMonth.from(it.getDate(2).toLocalDate()) }.toSet()
        // 月末払いのずれは前の月から順に決まるので、支払いの始まりの少し前からすべて読む
        val from = minOf(rules.minOfOrNull { it.start.minusMonths(3).atDay(1) } ?: LocalDate.MAX, LocalDate.of(year - 1, 1, 1))
        val expenses = expenses(from)
        val assigned = MonthlyPayments.assign(rules, expenses)
        val payments = rows.map { (name, rule) ->
            val paid = assigned.getValue(rule.id)
            MonthlyPayment(
                id = rule.id, name = name, accountId = rule.accountId, accountName = names.getValue(rule.accountId),
                keyword = rule.keyword, dueDay = rule.dueDay, startMonth = rule.start.toString(), endMonth = rule.end?.toString(),
                months = (1..12).map { YearMonth.of(year, it) }.map { month ->
                    MonthlyPaymentMonth(
                        month.toString(),
                        MonthlyPayments.byEntry(paid[month].orEmpty()).map { MonthlyPaidEntry(it.entryId, it.date.toString(), it.amount) },
                        (rule.id to month) in skips,
                    )
                },
                last = lastPaid(rule, MonthlyPayments.byEntry(paid.values.flatten())),
            )
        }
        val range = LocalDate.of(year - 1, 1, 1)..LocalDate.of(year, 12, 31)
        val latest = expenses.maxOfOrNull { YearMonth.from(it.date) } ?: YearMonth.of(year, 12)
        val suggestions = MonthlyPayments.candidates(rules, expenses.filter { it.date in range }, latest).map {
            MonthlySuggestion(it.name, it.keyword, it.accountId, names.getValue(it.accountId), it.dueDay, it.start.toString(), it.amount)
        }
        MonthlyPaymentReport(payments, suggestions)
    }

    fun create(input: MonthlyPaymentInput): Int = db.tx {
        val v = checked(input, null)
        insertReturningId(
            "insert into monthly_payments (company_id, name, account_id, keyword, due_day, start_month, end_month) values (?, ?, ?, ?, ?, ?, ?)",
            companyId, v.name, input.accountId, v.keyword, input.dueDay, v.start.sql(), v.end?.sql(),
        ).toInt()
    }

    fun update(id: Int, input: MonthlyPaymentInput) = db.tx {
        val v = checked(input, id)
        val n = update(
            "update monthly_payments set name = ?, account_id = ?, keyword = ?, due_day = ?, start_month = ?, end_month = ? where id = ? and company_id = ?",
            v.name, input.accountId, v.keyword, input.dueDay, v.start.sql(), v.end?.sql(), id, companyId,
        )
        if (n == 0) throw NotFoundException(NOT_FOUND)
    }

    fun delete(id: Int) = db.tx {
        if (update("delete from monthly_payments where id = ? and company_id = ?", id, companyId) == 0) throw NotFoundException(NOT_FOUND)
    }

    /** 「この月は支払いなし」を付ける・外す */
    fun skip(id: Int, month: String, skipped: Boolean) = db.tx {
        val date = parseMonth(month).sql()
        if (query("select 1 from monthly_payments where id = ? and company_id = ?", id, companyId) { true }.isEmpty()) throw NotFoundException(NOT_FOUND)
        if (skipped) update("insert into monthly_payment_skips (payment_id, month) values (?, ?) on conflict do nothing", id, date)
        else update("delete from monthly_payment_skips where payment_id = ? and month = ?", id, date)
        Unit
    }

    private fun Connection.expenses(from: LocalDate): List<PaidExpense> = query(
        """select e.id, e.entry_date, l.account_id, e.partner, e.description, l.amount,
                  concat_ws(' ', e.partner, e.description, l.memo) as text
           from journal_entries e
           join journal_lines l on l.entry_id = e.id
           join accounts a on a.id = l.account_id
           where e.company_id = ? and e.deleted_at is null and e.kind = 'NORMAL' and a.category = 'EXPENSE' and l.side = 'D' and e.entry_date >= ?
           order by e.entry_date, e.id, l.line_no""",
        companyId, Date.valueOf(from),
    ) { rs ->
        PaidExpense(
            entryId = rs.getLong("id"),
            date = rs.getDate("entry_date").toLocalDate(),
            accountId = rs.getInt("account_id"),
            amount = rs.getLong("amount"),
            partner = rs.getString("partner"),
            description = rs.getString("description"),
            text = rs.getString("text"),
        )
    }

    private fun Connection.lastPaid(rule: MonthlyRule, paid: List<PaidExpense>): MonthlyLastPaid? {
        val last = paid.lastOrNull() ?: return null
        val taxCode = query(
            "select tax_code from journal_lines where entry_id = ? and account_id = ? and side = 'D' order by line_no limit 1", last.entryId, rule.accountId,
        ) { it.getString(1) }.single()
        val credits = query(
            "select a.code from journal_lines l join accounts a on a.id = l.account_id where l.entry_id = ? and l.side = 'C'", last.entryId,
        ) { it.getString(1) }
        return MonthlyLastPaid(
            date = last.date.toString(),
            fixedAmount = last.amount.takeIf { paid.size >= 2 && paid[paid.size - 2].amount == it },
            partner = last.partner,
            partnerInvoiceNo = query("select partner_invoice_no from journal_entries where id = ?", last.entryId) { it.getString(1) }.single(),
            taxCode = taxCode,
            paymentCode = credits.singleOrNull(),
        )
    }

    private class Checked(val name: String, val keyword: String?, val start: YearMonth, val end: YearMonth?)

    private fun Connection.checked(input: MonthlyPaymentInput, selfId: Int?): Checked {
        val name = input.name.trim()
        require(name.isNotEmpty()) { "支払いの名前を入力してください（例: 家賃）" }
        require(input.dueDay == null || input.dueDay in 1..31) { "支払日は1日から31日で選んでください" }
        val start = parseMonth(input.startMonth)
        val end = input.endMonth?.ifBlank { null }?.let(::parseMonth)
        require(end == null || end >= start) { "終わりの月は、始まりの月より後にしてください" }
        val account = query("select code, category from accounts where id = ?", input.accountId) { it.getString(1) to it.getString(2) }.singleOrNull()
            ?: throw IllegalArgumentException("存在しない科目です")
        require(account.second == "EXPENSE" && account.first != "511") { "毎月の支払いにできるのは経費の科目だけです" }
        val keyword = input.keyword?.trim()?.ifEmpty { null }?.take(100)
        // 同じ条件の支払いが2つあると、どちらの分か見分けられない
        val duplicate = query(
            """select name, keyword from monthly_payments
               where company_id = ? and account_id = ? and id <> ?
                 and start_month <= coalesce(cast(? as date), 'infinity') and coalesce(end_month, 'infinity') >= ?""",
            companyId, input.accountId, selfId ?: -1, end?.sql(), start.sql(),
        ) { it.getString(1) to it.getString(2) }
            .firstOrNull { it.second?.let(HouseholdAllocator::normalize) == keyword?.let(HouseholdAllocator::normalize) }?.first
        if (duplicate != null) {
            throw ConflictException("「$duplicate」と科目・キーワードが同じです。取引先など、見分けられる言葉をキーワードに入れてください")
        }
        return Checked(name.take(100), keyword, start, end)
    }

    private fun parseMonth(value: String): YearMonth = try {
        YearMonth.parse(value)
    } catch (_: DateTimeParseException) {
        throw IllegalArgumentException("月が正しくありません（yyyy-MM）: $value")
    }

    private fun YearMonth.sql(): Date = Date.valueOf(atDay(1))

    private companion object {
        const val NOT_FOUND = "毎月の支払いがありません"
    }
}

package jp.aoiro.keiri.domain

import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth

/** 毎月の支払い1つ。keyword が null なら科目全体、dueDay は支払日のめやす */
data class MonthlyRule(
    val id: Int,
    val accountId: Int,
    val keyword: String?,
    val dueDay: Int?,
    val start: YearMonth,
    val end: YearMonth?,
) {
    fun covers(month: YearMonth) = month >= start && (end == null || month <= end)
}

/** 記帳済みの経費。1つの仕訳に同じ科目の行がいくつかあっても、科目ごとに1件にまとめておく */
data class PaidExpense(
    val entryId: Long,
    val date: LocalDate,
    val accountId: Int,
    val amount: Long,
    val partner: String?,
    val description: String,
    /** キーワードを探す文（取引先・品名・メモ） */
    val text: String,
)

/** 帳簿から見つけた「毎月ありそうな支払い」 */
data class MonthlyCandidate(val name: String, val keyword: String, val accountId: Int, val dueDay: Int, val start: YearMonth, val amount: Long)

/** 毎月あるはずの支払いが、どの月に記帳されているかを調べる */
object MonthlyPayments {
    /** 支払日がこの日以後のものは、土日・祝日で翌月の初めに引き落とされることがある */
    private const val MONTH_END_FROM = 26
    /** 翌月のこの日までに払ったものは、前の月の分かもしれない */
    private const val LATE_UNTIL = 5
    private const val MIN_MONTHS = 3
    private const val MAX_CANDIDATES = 8

    /** 支払いごと・月ごとの記帳済みの経費 */
    fun assign(rules: List<MonthlyRule>, expenses: List<PaidExpense>): Map<Int, Map<YearMonth, List<PaidExpense>>> {
        val result = rules.associate { it.id to mutableMapOf<YearMonth, MutableList<PaidExpense>>() }
        for (e in expenses.sortedWith(compareBy({ it.date }, { it.entryId }))) {
            val rule = match(e, rules) ?: continue
            val months = result.getValue(rule.id)
            val own = YearMonth.from(e.date)
            val previous = own.minusMonths(1)
            // 月末払いが翌月の初めにずれたもの。前の月の分がまだ無いときだけ、前の月の分とみなす
            val late = isLate(rule, e) && rule.covers(previous) && previous !in months
            val month = if (late) previous else own
            if (rule.covers(month)) months.getOrPut(month) { mutableListOf() } += e
        }
        return result
    }

    private fun isLate(rule: MonthlyRule, e: PaidExpense) =
        rule.dueDay != null && rule.dueDay >= MONTH_END_FROM && e.date.dayOfMonth <= LATE_UNTIL

    /** 家事按分と同じ決め方: 当てはまるキーワードのうち最も長いもの、なければ科目全体 */
    private fun match(e: PaidExpense, rules: List<MonthlyRule>): MonthlyRule? {
        val month = YearMonth.from(e.date)
        val active = rules.filter { it.covers(month) || (isLate(it, e) && it.covers(month.minusMonths(1))) }
        val hit = HouseholdAllocator.matchRule(
            ExpenseLine(e.accountId, e.amount, e.text),
            active.map { AllocationRule(it.id, "", it.accountId, it.keyword, 100.0) },
        )
        return active.firstOrNull { it.id == hit?.id }
    }

    /**
     * まだ「毎月の支払い」に入っていない経費のうち、同じ相手に月1回ずつ、3か月以上続けて払っているもの。
     * 途中で抜けた月があっても見つける（その月こそ登録もれかもしれない）。
     */
    fun candidates(rules: List<MonthlyRule>, expenses: List<PaidExpense>): List<MonthlyCandidate> {
        // 終わった支払いも含めて、一度登録したものはすすめない
        val always = rules.map { it.copy(start = YearMonth.of(1, 1), end = null) }
        val latest = expenses.maxOfOrNull { YearMonth.from(it.date) } ?: return emptyList()
        return expenses.filter { match(it, always) == null }
            .mapNotNull { e -> keywordOf(e)?.let { it to e } }
            .groupBy { (keyword, e) -> e.accountId to HouseholdAllocator.normalize(keyword) }
            .values.mapNotNull { group ->
                val paid = group.map { it.second }.sortedBy { it.date }
                val months = paid.map { YearMonth.from(it.date) }
                if (months.distinct().size != months.size || !hasRun(months)) return@mapNotNull null
                // もう払っていないものはすすめない
                if (months.last() < latest.minusMonths(2)) return@mapNotNull null
                val keyword = group.last().first
                MonthlyCandidate(keyword, keyword, paid.last().accountId, paid.takeLast(MIN_MONTHS).maxOf { it.date.dayOfMonth }, months.first(), paid.last().amount)
            }
            .sortedByDescending { it.amount }
            .take(MAX_CANDIDATES)
    }

    private fun hasRun(months: List<YearMonth>) =
        months.windowed(MIN_MONTHS).any { it.last() == it.first().plusMonths(MIN_MONTHS - 1L) }

    private val period = Regex("[0-9]+[年月日回号/.-]*分?")

    /** 支払いを見分ける言葉。取引先、なければ品名から「12月分」などを除いた一番長い部分 */
    private fun keywordOf(e: PaidExpense): String? {
        e.partner?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return Normalizer.normalize(e.description, Normalizer.Form.NFKC).split(period)
            .map { it.trim() }.maxByOrNull { it.length }?.takeIf { it.length >= 2 }
    }
}

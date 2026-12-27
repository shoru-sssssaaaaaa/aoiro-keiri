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

/** 記帳済みの経費の明細1行 */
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
    /** 翌月のこの日までに払ったものは、前の月の分かもしれない（年末年始の休みに土日が続くと6日になる） */
    private const val LATE_UNTIL = 6
    private const val MIN_MONTHS = 3
    private const val MAX_CANDIDATES = 8

    /** 支払いごと・月ごとの記帳済みの経費 */
    fun assign(rules: List<MonthlyRule>, expenses: List<PaidExpense>): Map<Int, Map<YearMonth, List<PaidExpense>>> {
        val result = rules.associate { it.id to mutableMapOf<YearMonth, MutableList<PaidExpense>>() }
        for (e in expenses.sortedWith(compareBy({ it.date }, { it.entryId }))) {
            val own = YearMonth.from(e.date)
            val previous = own.minusMonths(1)
            // 月末払いが翌月の初めにずれたもの。前の月の分がまだ無いときだけ、前の月の分とみなす
            fun slipped(r: MonthlyRule) = isLate(r, e) && result.getValue(r.id)[previous].orEmpty().all { it.entryId == e.entryId }
            val taking = rules.filter { slipped(it) && it.covers(previous) }
            // 始まりより前の支払いも覚えておき、それがずれて最初の月に入っても、最初の月の分と数えないようにする
            val rule = match(e, taking + (rules - taking.toSet()).filter { it.covers(own) })
                ?: match(e, rules.filter { own < it.start })
                ?: continue
            result.getValue(rule.id).getOrPut(if (slipped(rule)) previous else own) { mutableListOf() } += e
        }
        return rules.associate { rule -> rule.id to result.getValue(rule.id).filterKeys(rule::covers) }
    }

    private fun isLate(rule: MonthlyRule, e: PaidExpense) =
        rule.dueDay != null && rule.dueDay >= MONTH_END_FROM && e.date.dayOfMonth <= LATE_UNTIL

    /** 家事按分と同じ決め方: 当てはまるキーワードのうち最も長いもの、なければ科目全体。同じなら先のもの */
    private fun match(e: PaidExpense, rules: List<MonthlyRule>): MonthlyRule? {
        val hit = HouseholdAllocator.matchRule(
            ExpenseLine(e.accountId, e.amount, e.text),
            rules.map { AllocationRule(it.id, "", it.accountId, it.keyword, 100.0) },
        )
        return rules.firstOrNull { it.id == hit?.id }
    }

    /**
     * まだ「毎月の支払い」に入っていない経費のうち、同じ相手に月1回ずつ、3か月以上続けて払っているもの。
     * 途中で抜けた月があっても見つける（その月こそ登録もれかもしれない）。
     * latest は帳簿でいちばん新しい経費の月。そのころ払っていないものは、もう終わった支払いとみなす。
     */
    fun candidates(rules: List<MonthlyRule>, expenses: List<PaidExpense>, latest: YearMonth): List<MonthlyCandidate> =
        // 期間が終わったものも含めて、一度登録した支払いはすすめない
        expenses.filter { match(it, rules) == null }
            .mapNotNull { e -> keywordOf(e)?.let { it to e } }
            .groupBy { (keyword, e) -> e.accountId to HouseholdAllocator.normalize(keyword) }
            .values.mapNotNull { group -> candidate(group.last().first, byEntry(group.map { it.second }), latest) }
            .sortedByDescending { it.amount }
            .take(MAX_CANDIDATES)

    private fun candidate(keyword: String, paid: List<PaidExpense>, latest: YearMonth): MonthlyCandidate? {
        // 月末払いは、休日で翌月の初めにずれた分を前の月に戻して数える
        val monthEnd = paid.any { it.date.dayOfMonth >= MONTH_END_FROM }
        fun late(e: PaidExpense) = monthEnd && e.date.dayOfMonth <= LATE_UNTIL
        val months = paid.map { YearMonth.from(it.date).minusMonths(if (late(it)) 1 else 0) }
        if (months.distinct().size != months.size || !hasRun(months) || months.last() < latest.minusMonths(2)) return null
        val dueDay = if (paid.any(::late)) 31 else paid.takeLast(MIN_MONTHS).maxOf { it.date.dayOfMonth }
        return MonthlyCandidate(keyword, keyword, paid.last().accountId, dueDay, months.first(), paid.last().amount)
    }

    /** 明細を仕訳ごとに1件にまとめる（日付順） */
    fun byEntry(lines: List<PaidExpense>): List<PaidExpense> =
        lines.groupBy { it.entryId }.values.map { l -> l.first().copy(amount = l.sumOf { it.amount }) }
            .sortedWith(compareBy({ it.date }, { it.entryId }))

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

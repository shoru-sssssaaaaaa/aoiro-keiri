package jp.aoiro.keiri.domain

import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals

class MonthlyPaymentsTest {
    private val jan = YearMonth.of(2027, 1)
    private var nextId = 1L

    private fun rule(id: Int, account: Int = 1, keyword: String? = null, dueDay: Int? = null, start: YearMonth = jan, end: YearMonth? = null) =
        MonthlyRule(id, account, keyword, dueDay, start, end)

    private fun paid(date: String, partner: String? = null, description: String = "", account: Int = 1, amount: Long = 1000) =
        PaidExpense(nextId++, LocalDate.parse(date), account, amount, partner, description, listOfNotNull(partner, description).joinToString(" "))

    private fun months(rules: List<MonthlyRule>, expenses: List<PaidExpense>, id: Int) =
        MonthlyPayments.assign(rules, expenses).getValue(id).mapValues { (_, v) -> v.map { it.date.toString() } }

    @Test
    fun `キーワードは全角半角を区別せず、長いものを優先する`() {
        val rules = listOf(rule(1), rule(2, keyword = "ネット"), rule(3, keyword = "ネット回線"))
        val expenses = listOf(paid("2027-01-05", "ﾈｯﾄ回線 ひかり"), paid("2027-01-06", "ネット書店"), paid("2027-01-07", "電話"), paid("2027-01-08", "ネット", account = 2))
        assertEquals(mapOf(jan to listOf("2027-01-07")), months(rules, expenses, 1))
        assertEquals(mapOf(jan to listOf("2027-01-06")), months(rules, expenses, 2))
        assertEquals(mapOf(jan to listOf("2027-01-05")), months(rules, expenses, 3))
    }

    @Test
    fun `月末払いが休日で翌月にずれても、前の月の分とみなす`() {
        // 2027年1月31日と2月28日は日曜
        val expenses = listOf(paid("2027-02-01"), paid("2027-03-01"), paid("2027-03-31"))
        assertEquals(
            mapOf(jan to listOf("2027-02-01"), jan.plusMonths(1) to listOf("2027-03-01"), jan.plusMonths(2) to listOf("2027-03-31")),
            months(listOf(rule(1, dueDay = 31)), expenses, 1),
        )
        // 支払日が月の初めのものは、ずらさない（1月分が抜けている）
        assertEquals(setOf(jan.plusMonths(1), jan.plusMonths(2)), months(listOf(rule(1, dueDay = 1)), expenses, 1).keys)
    }

    @Test
    fun `期間の外の支払いは数えず、最後の月の分は翌月の初めでも数える`() {
        val rules = listOf(rule(1, dueDay = 31, end = jan))
        assertEquals(mapOf(jan to listOf("2027-02-01")), months(rules, listOf(paid("2026-12-20"), paid("2027-02-01"), paid("2027-02-28")), 1))
        // 前の月の分があれば、期間の外の月の分になる
        assertEquals(mapOf(jan to listOf("2027-01-29")), months(rules, listOf(paid("2027-01-29"), paid("2027-02-01")), 1))
    }

    @Test
    fun `月1回ずつ続いている支払いをすすめる`() {
        val expenses = listOf(
            paid("2026-08-10", "みどり電力"), paid("2026-09-10", "みどり電力"), paid("2026-10-12", "みどり電力"), paid("2026-12-10", "みどり電力", amount = 9000),
            // 月に2回ある、続いていない、もう払っていない
            paid("2026-10-01", "カフェ"), paid("2026-10-20", "カフェ"), paid("2026-11-01", "カフェ"), paid("2026-12-01", "カフェ"),
            paid("2026-08-01", "本屋"), paid("2026-10-01", "本屋"), paid("2026-12-01", "本屋"),
            paid("2026-03-01", "旧サーバー"), paid("2026-04-01", "旧サーバー"), paid("2026-05-01", "旧サーバー"),
            // 取引先がなければ、品名から月を除いた言葉で見分ける
            paid("2026-10-05", description = "10月分 家賃"), paid("2026-11-05", description = "１１月分 家賃"), paid("2026-12-05", description = "12月分 家賃"),
        )
        assertEquals(
            listOf(
                MonthlyCandidate("みどり電力", "みどり電力", 1, 12, YearMonth.of(2026, 8), 9000),
                MonthlyCandidate("家賃", "家賃", 1, 5, YearMonth.of(2026, 10), 1000),
            ),
            MonthlyPayments.candidates(emptyList(), expenses),
        )
        // 登録済みのものは、期間が終わっていてもすすめない
        val ended = rule(1, keyword = "みどり", start = YearMonth.of(2026, 1), end = YearMonth.of(2026, 1))
        assertEquals(listOf("家賃"), MonthlyPayments.candidates(listOf(ended), expenses).map { it.name })
    }
}

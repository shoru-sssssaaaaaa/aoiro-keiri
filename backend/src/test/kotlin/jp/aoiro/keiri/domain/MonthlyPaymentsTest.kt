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
            MonthlyPayments.candidates(emptyList(), expenses, YearMonth.of(2026, 12)),
        )
        // 登録済みのものは、期間が終わっていてもすすめない
        val ended = rule(1, keyword = "みどり", start = YearMonth.of(2026, 1), end = YearMonth.of(2026, 1))
        assertEquals(listOf("家賃"), MonthlyPayments.candidates(listOf(ended), expenses, YearMonth.of(2026, 12)).map { it.name })
    }

    @Test
    fun `条件が同じ支払いに切り替わっても、それぞれの期間に数える`() {
        val rules = listOf(rule(1, keyword = "さくら", dueDay = 31, end = jan), rule(2, keyword = "さくら", dueDay = 1, start = jan.plusMonths(1)))
        val expenses = listOf(paid("2027-01-29", "さくら不動産"), paid("2027-02-01", "さくら不動産"))
        assertEquals(mapOf(jan to listOf("2027-01-29")), months(rules, expenses, 1))
        assertEquals(mapOf(jan.plusMonths(1) to listOf("2027-02-01")), months(rules, expenses, 2))
    }

    @Test
    fun `始まりの前の月の分がずれて入っても、最初の月の分と数えない`() {
        assertEquals(emptyMap(), months(listOf(rule(1, dueDay = 31)), listOf(paid("2027-01-06")), 1))
        // 前の月の分が記帳されていれば、最初の月の分
        assertEquals(setOf(jan), months(listOf(rule(1, dueDay = 31)), listOf(paid("2026-12-30"), paid("2027-01-04")), 1).keys)
    }

    @Test
    fun `1つの仕訳の別々の行を、それぞれの支払いに数える`() {
        val power = paid("2027-01-27", "みどり電力", account = 1)
        val gas = paid("2027-01-27", "ガス").copy(entryId = power.entryId)
        val rules = listOf(rule(1, keyword = "みどり電力"), rule(2, keyword = "ガス"))
        assertEquals(setOf(jan), months(rules, listOf(power, gas), 1).keys)
        assertEquals(setOf(jan), months(rules, listOf(power, gas), 2).keys)
        // 同じ支払いの2行は、月末払いのずれでも同じ月に入る
        val a = paid("2027-02-01")
        assertEquals(setOf(jan), months(listOf(rule(1, dueDay = 31)), listOf(a, a.copy(amount = 5)), 1).keys)
        assertEquals(1005, MonthlyPayments.byEntry(listOf(a, a.copy(amount = 5))).single().amount)
    }

    @Test
    fun `月末払いがずれた支払いもすすめ、いまは払っていないものはすすめない`() {
        val expenses = listOf(paid("2026-02-02", "大家"), paid("2026-03-02", "大家"), paid("2026-03-31", "大家"), paid("2026-04-30", "大家"))
        assertEquals(
            listOf(MonthlyCandidate("大家", "大家", 1, 31, YearMonth.of(2026, 1), 1000)),
            MonthlyPayments.candidates(emptyList(), expenses, YearMonth.of(2026, 5)),
        )
        assertEquals(emptyList(), MonthlyPayments.candidates(emptyList(), expenses, YearMonth.of(2027, 5)))
    }
}

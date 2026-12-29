package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable
import java.time.LocalDate

/** 節税シミュレーターの「もし〜したら」。金額は今の帳簿・申告の入力に足す分 */
@Serializable
data class OutlookScenario(
    val sales: Long = 0,
    val expenses: Long = 0,
    /** ふるさと納税 */
    val donations: Long = 0,
    /** iDeCo・小規模企業共済の掛金 */
    val mutualAid: Long = 0,
    /** 青色申告特別控除の上限を変える（null なら今のまま） */
    val blueDeductionMaximum: Long? = null,
)

@Serializable
data class OutlookRequest(
    /** 年末までにまだ増える見込みの売上・経費（見込みと「もし」の両方に入れる） */
    val expectedSales: Long = 0,
    val expectedExpenses: Long = 0,
    val scenario: OutlookScenario = OutlookScenario(),
    /** 個人事業税がかからない業種なら false */
    val includeBusinessTax: Boolean = true,
) {
    fun validate() {
        val amounts = with(scenario) { listOf(sales, expenses, donations, mutualAid) } + expectedSales + expectedExpenses
        require(amounts.all { it in 0..MAX_AMOUNT }) { "金額は0円以上、1,000億円未満で入力してください" }
    }
}

private const val MAX_AMOUNT = 99_999_999_999L

/** 計算のもとになる帳簿の数字 */
data class OutlookBooks(
    val year: Int,
    /** 売上と雑収入（税込） */
    val sales: Long,
    /** 仕入と経費。年末にまとめて作る仕訳（減価償却・家事按分）の見込みも入れる */
    val expenses: Long,
    val withheld: Long,
    val taxableSales10: Long,
    val taxableSales8: Long,
    /** null なら消費税を見込めない（簡易課税・本則課税など） */
    val consumptionTaxMethod: ConsumptionTaxMethod?,
)

/** 1つの条件での、1年分の税金 */
@Serializable
data class TaxOutlook(
    val sales: Long,
    val expenses: Long,
    val incomeBeforeBlueDeduction: Long,
    val incomeTax: IncomeTaxResult,
    val residentTax: ResidentTaxResult,
    val businessTax: Long,
    val consumptionTax: Long?,
    /** 4つの税金の合計（すでに天引き・前払いした分も含む） */
    val total: Long,
)

@Serializable
enum class LeverKind { SALES, EXPENSES, DONATIONS, MUTUAL_AID, BLUE_DEDUCTION }

/** その条件1つだけを変えたときの効果 */
@Serializable
data class LeverEffect(
    val kind: LeverKind,
    val amount: Long,
    /** 税金の増減（マイナスなら減る） */
    val taxChange: Long,
    /** 手元のお金の増減（入る・払うお金と、税金の増減を合わせたもの） */
    val cashChange: Long,
)

/** これまでの月平均から出した、年末までに増える額の目安 */
@Serializable
data class OutlookForecast(val sales: Long, val expenses: Long)

data class MonthTotals(val sales: Long, val expenses: Long)

@Serializable
data class TaxOutlookReport(
    val year: Int,
    val base: TaxOutlook,
    val simulated: TaxOutlook,
    val effects: List<LeverEffect>,
    /** 条件を全部合わせたときの、手元のお金の増減 */
    val cashChange: Long,
    /** 給与だけだったときと比べて、事業で増えた税金（給与がなければ null） */
    val taxFromBusiness: Long? = null,
    /** 今年すでに寄附したふるさと納税 */
    val hometownDonated: Long,
    /** ふるさと納税を上限の目安まで寄附したときの自己負担。所得税と住民税で税率の段が違うと2,000円より多くなる */
    val hometownBurden: Long,
    /** 今の設定の青色申告特別控除の上限 */
    val blueDeductionMaximum: Long,
    val pendingDepreciation: Long = 0,
    val pendingHousehold: Long = 0,
    val forecast: OutlookForecast? = null,
    /** 給与・家族・保険料に前の年の入力を仮に使ったとき、その年 */
    val provisionalFrom: Int? = null,
    /** 確定申告の画面の入力（給与・控除）がまだ何もない */
    val inputsMissing: Boolean = false,
    /** 特定親族特別控除の対象かもしれず、計算に入っていない家族 */
    val uncountedRelatives: List<String> = emptyList(),
)

object OutlookCalculator {
    fun report(books: OutlookBooks, inputs: IncomeTaxInputs, request: OutlookRequest): TaxOutlookReport {
        fun run(s: OutlookScenario) = calculate(books, inputs, request, s)
        val none = OutlookScenario()
        val scenario = request.scenario
        val base = run(none)
        val simulated = run(scenario)
        fun effect(kind: LeverKind, amount: Long, cash: Long, only: OutlookScenario): LeverEffect? {
            if (only == none) return null
            val change = run(only).total - base.total
            return LeverEffect(kind, amount, change, cash - change)
        }
        val effects = with(scenario) {
            listOfNotNull(
                effect(LeverKind.EXPENSES, expenses, -expenses, OutlookScenario(expenses = expenses)),
                effect(LeverKind.DONATIONS, donations, -donations, OutlookScenario(donations = donations)),
                effect(LeverKind.MUTUAL_AID, mutualAid, -mutualAid, OutlookScenario(mutualAid = mutualAid)),
                effect(LeverKind.SALES, sales, sales, OutlookScenario(sales = sales)),
                blueDeductionMaximum?.let { effect(LeverKind.BLUE_DEDUCTION, it, 0, OutlookScenario(blueDeductionMaximum = it)) },
            )
        }
        val withoutBusiness = if (inputs.salaries.isEmpty()) null else calculate(
            books.copy(sales = 0, expenses = 0, withheld = 0, taxableSales10 = 0, taxableSales8 = 0),
            inputs, request.copy(expectedSales = 0, expectedExpenses = 0), none,
        )
        return TaxOutlookReport(
            year = books.year,
            base = base,
            simulated = simulated,
            effects = effects,
            cashChange = with(scenario) { sales - expenses - donations - mutualAid } - (simulated.total - base.total),
            taxFromBusiness = withoutBusiness?.let { base.total - it.total },
            hometownDonated = inputs.donations.filter { it.hometown }.sumOf { it.amount },
            hometownBurden = hometownBurden(base.residentTax.hometownLimit) { hometown ->
                calculate(books, inputs.copy(donations = inputs.donations.filter { !it.hometown } + hometown), request, none).total
            },
            blueDeductionMaximum = inputs.blueDeductionMaximum,
        )
    }

    /** 寄附した額 − 実際に減る税金。特例控除の割合は住民税の課税所得で決まるので、目安の式だけでは分からない */
    private fun hometownBurden(limit: Long, totalTax: (List<DonationItem>) -> Long): Long =
        if (limit <= 0) 0 else limit - (totalTax(emptyList()) - totalTax(listOf(DonationItem("上限の目安", amount = limit))))

    private fun calculate(books: OutlookBooks, inputs: IncomeTaxInputs, request: OutlookRequest, s: OutlookScenario): TaxOutlook {
        val addedSales = request.expectedSales + s.sales
        val sales = books.sales + addedSales
        val expenses = books.expenses + request.expectedExpenses + s.expenses
        val changed = inputs.copy(
            donations = if (s.donations > 0) inputs.donations + DonationItem("シミュレーション", amount = s.donations) else inputs.donations,
            smallBusinessMutualAid = if (s.mutualAid > 0) inputs.smallBusinessMutualAid + PremiumItem("シミュレーション", s.mutualAid) else inputs.smallBusinessMutualAid,
            blueDeductionMaximum = s.blueDeductionMaximum ?: inputs.blueDeductionMaximum,
        )
        val income = IncomeTaxCalculator.calculate(books.year, sales, sales - expenses, books.withheld, changed)
        val resident = ResidentTaxCalculator.calculate(books.year, changed, income)
        val business = if (request.includeBusinessTax) BusinessTaxCalculator.calculate(sales - expenses) else 0
        // これから増える売上は、10%の課税売上として見込む
        val consumption = books.consumptionTaxMethod?.let {
            ConsumptionTaxReturnCalculator.special(it, books.taxableSales10 + addedSales, books.taxableSales8, 0, ConsumptionTaxInputs())
        }?.let { it.netTax + it.localTax }
        return TaxOutlook(
            sales = sales,
            expenses = expenses,
            incomeBeforeBlueDeduction = sales - expenses,
            incomeTax = income,
            residentTax = resident,
            businessTax = business,
            consumptionTax = consumption,
            total = income.totalIncomeTax + resident.total + business + (consumption ?: 0),
        )
    }

    /** 2割特例・3割特例の会社だけ見込む。どちらになるかは年分で決まる。2年前の課税売上が1,000万円を超える年は使えない */
    fun consumptionTaxMethod(setting: ConsumptionTaxMethod, year: Int, basePeriodSales: Long): ConsumptionTaxMethod? = when {
        setting.payableRatioPercent == null || basePeriodSales > 10_000_000 -> null
        year >= 2027 -> ConsumptionTaxMethod.SPECIAL_30
        else -> ConsumptionTaxMethod.SPECIAL_20
    }

    /** 給与・家族・保険料のどれも入っていない（寄附や予定納税だけ先に入れた年も含む） */
    fun lacksProfile(i: IncomeTaxInputs): Boolean = i.salaries.isEmpty() && i.spouse == null && i.dependents.isEmpty() &&
        i.socialInsurance.isEmpty() && i.smallBusinessMutualAid.isEmpty() &&
        i.lifeInsurance == LifeInsurancePremiums() && i.earthquakeInsurance == EarthquakePremiums()

    /**
     * 今年の給与・家族・保険料をまだ入れていないとき、前の年の入力から仮の数字を作る。
     * 寄附と予定納税は年ごとに変わるので、今年の入力（なければ0）を使う。
     */
    fun provisionalInputs(previous: IncomeTaxInputs, saved: IncomeTaxInputs?, year: Int): IncomeTaxInputs = previous.copy(
        donations = saved?.donations.orEmpty(),
        prepaidTax = saved?.prepaidTax ?: 0,
        // 紙で出す人の55万円は、2027年分から10万円になる
        blueDeductionMaximum = saved?.blueDeductionMaximum ?: previous.blueDeductionMaximum
            .let { if (it == 550_000L && year >= BlueDeduction.FIRST_YEAR_OF_750K) 100_000 else it },
    )

    /**
     * 年末までに増える売上・経費の目安。取引のある最初の月から先月までの平均を、残りの月に当てはめる。
     * 今月からの各月は、もう記帳した額が平均に足りない分だけ増えるとみなす（先の月の分を先に登録していても二重にしない）。今年でない、または終わった月の記録がなければ null。
     * @param privatePortion 今の帳簿の経費のうち、家事按分で経費から外れる額（同じ割合で目安からも除く）
     */
    fun forecast(year: Int, today: LocalDate, months: Map<Int, MonthTotals>, privatePortion: Long): OutlookForecast? {
        if (year != today.year) return null
        val now = today.monthValue
        val first = months.filterValues { it.sales != 0L || it.expenses != 0L }.keys.minOrNull() ?: return null
        if (first >= now) return null
        val past = months.filterKeys { it in first until now }.values
        val count = now - first
        fun rest(pick: (MonthTotals) -> Long): Long {
            val average = past.sumOf(pick) / count
            return (now..12).sumOf { m -> (average - (months[m]?.let(pick) ?: 0)).coerceAtLeast(0) }
        }
        val grossExpenses = months.values.sumOf { it.expenses }
        val restExpenses = rest { it.expenses }
        val privateShare = if (grossExpenses > 0) (privatePortion.toDouble() / grossExpenses).coerceIn(0.0, 1.0) else 0.0
        return OutlookForecast(
            sales = rest { it.sales } / 1000 * 1000,
            expenses = (restExpenses * (1 - privateShare)).toLong() / 1000 * 1000,
        )
    }
}

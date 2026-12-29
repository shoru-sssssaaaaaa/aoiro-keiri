package jp.aoiro.keiri.domain

import java.time.LocalDate
import kotlin.math.abs
import kotlin.test.*

class TaxOutlookTest {
    private val books = OutlookBooks(2026, 6_000_000, 1_000_000, 100_000, 6_000_000, 0, ConsumptionTaxMethod.SPECIAL_20)
    private val inputs = IncomeTaxInputs(
        socialInsurance = listOf(PremiumItem("国民健康保険", 200_000), PremiumItem("国民年金", 100_000)),
        smallBusinessMutualAid = listOf(PremiumItem("小規模企業共済", 840_000)),
        lifeInsurance = LifeInsurancePremiums(newGeneral = 100_000),
        earthquakeInsurance = EarthquakePremiums(earthquake = 30_000),
        donations = listOf(DonationItem("〇〇市", amount = 50_000)),
    )
    /** 所得税40%の人が副業をしている例 */
    private val salaried = IncomeTaxInputs(salaries = listOf(SalarySlip("会社", revenue = 24_000_000, withheld = 5_000_000, socialInsurance = 1_600_000)))
    private val sideBooks = OutlookBooks(2026, 3_000_000, 1_000_000, 0, 3_000_000, 0, ConsumptionTaxMethod.SPECIAL_20)

    private fun run(b: OutlookBooks, i: IncomeTaxInputs, s: OutlookScenario = OutlookScenario()) = OutlookCalculator.report(b, i, OutlookRequest(scenario = s))

    @Test
    fun `事業だけの人の4つの税金（手計算と一致）`() {
        val o = run(books, inputs).base
        assertEquals(109_961, o.incomeTax.totalIncomeTax)
        with(o.residentTax) {
            assertEquals(1_613_000, totalDeductions)
            assertEquals(2_737_000, taxableIncome)
            assertEquals(2_500, adjustmentCredit)
            // 基本分 4,800 + 特例分 48,000 × 79.79%
            assertEquals(43_099, donationCredit)
            assertEquals(228_100, incomeLevy)
            assertEquals(233_100, total)
            assertEquals(69_000, hometownLimit)
        }
        assertEquals(105_000, o.businessTax)
        assertEquals(108_900, o.consumptionTax)
        assertEquals(556_961, o.total)
    }

    @Test
    fun `経費を足すと税率の分だけ税金が減り、手元のお金は残りの分だけ減る`() {
        val r = run(sideBooks, salaried, OutlookScenario(expenses = 100_000))
        // 所得税40% × 1.021 + 住民税10% = 50.84%
        assertTrue(abs(r.effects.single().taxChange + 50_840) <= 100, "${r.effects}")
        assertEquals(r.simulated.total - r.base.total, r.effects.single().taxChange)
        assertEquals(-100_000 - r.effects.single().taxChange, r.cashChange)
        // 消費税（2割特例）は経費では変わらない
        assertEquals(r.base.consumptionTax, r.simulated.consumptionTax)
    }

    @Test
    fun `ふるさと納税は目安までなら自己負担がほぼ2000円で、超えると増える`() {
        val limit = run(sideBooks, salaried).base.residentTax.hometownLimit
        assertTrue(limit in 700_000..900_000, "$limit")
        fun burden(amount: Long) = -run(sideBooks, salaried, OutlookScenario(donations = amount)).cashChange
        assertTrue(abs(burden(limit) - 2_000) <= 700, "${burden(limit)}")
        assertTrue(burden(limit + 100_000) > 40_000)
    }

    @Test
    fun `所得税と住民税で税率の段が違うと、目安まで寄附したときの自己負担は2000円より多いと分かる`() {
        assertTrue(abs(run(sideBooks, salaried).hometownBurden - 2_000) <= 700)
        // 住民税の課税所得 360万円（所得税20%の段の割合）、所得税の課税所得 299万円（10%の段）
        val i = IncomeTaxInputs(socialInsurance = listOf(PremiumItem("国民健康保険", 800_000)))
        val r = run(books.copy(sales = 5_480_000, expenses = 0), i)
        assertEquals(3_600_000, r.base.residentTax.taxableIncome)
        assertEquals(2_990_000, r.base.incomeTax.taxableIncome)
        assertTrue(r.hometownBurden in 10_000..14_000, "${r.hometownBurden}")
    }

    @Test
    fun `副業で増えた税金は、給与だけのときとの差`() {
        val r = run(sideBooks, salaried)
        val salaryOnly = run(sideBooks.copy(sales = 0, expenses = 0, taxableSales10 = 0), salaried)
        assertEquals(r.base.total - salaryOnly.base.total, r.taxFromBusiness)
        assertEquals(0, salaryOnly.taxFromBusiness)
        assertNull(run(books, inputs).taxFromBusiness)
    }

    @Test
    fun `売上を足すと消費税も増え、年末までの見込みは両方に入る`() {
        val r = OutlookCalculator.report(books, inputs, OutlookRequest(expectedSales = 1_100_000, scenario = OutlookScenario(sales = 1_100_000)))
        assertEquals(7_100_000, r.base.sales)
        assertEquals(8_200_000, r.simulated.sales)
        assertTrue(r.simulated.consumptionTax!! > r.base.consumptionTax!!)
        assertTrue(r.effects.single().cashChange in 1..1_100_000)
        assertEquals(0, OutlookCalculator.report(books, inputs, OutlookRequest(includeBusinessTax = false)).base.businessTax)
    }

    @Test
    fun `青色申告特別控除が10万円に下がると税金が増える`() {
        val e = run(books, inputs, OutlookScenario(blueDeductionMaximum = 100_000)).effects.single()
        assertEquals(LeverKind.BLUE_DEDUCTION, e.kind)
        assertTrue(e.taxChange > 100_000, "$e")
        assertEquals(-e.taxChange, e.cashChange)
    }

    @Test
    fun `住民税の非課税と、所得がないとき`() {
        fun resident(income: Long, i: IncomeTaxInputs = IncomeTaxInputs(blueDeductionMaximum = 100_000)) =
            run(books.copy(sales = income + 100_000, expenses = 0), i).base.residentTax
        assertEquals(0, resident(450_000).total)
        assertEquals(5_000, resident(451_000).flatLevy)
        // 扶養1人: 所得割は112万円まで、均等割は101万円まで
        val one = IncomeTaxInputs(blueDeductionMaximum = 100_000, dependents = listOf(Dependent("子", "子", "2020-01-05")))
        assertEquals(0, resident(1_010_000, one).total)
        assertEquals(5_000, resident(1_120_000, one).total)
        assertTrue(resident(1_130_000, one).incomeLevy > 0)
        assertEquals(0, resident(-500_000).hometownLimit)
    }

    @Test
    fun `住民税の家族の控除と調整控除`() {
        val family = IncomeTaxInputs(
            spouse = SpouseInfo("妻", "1985-05-05"),
            dependents = listOf(Dependent("長男", "子", "2005-06-01"), Dependent("母", "母", "1950-01-01")),
        )
        val r = run(books, family).base.residentTax
        // 配偶者33 + 特定扶養45 + 同居老親45 + 基礎43
        assertEquals(1_660_000, r.totalDeductions)
        // 差の合計 5+18+13+5 = 41万円、課税所得 269万円 → 5万円が下限
        assertEquals(2_500, r.adjustmentCredit)
        assertEquals(20_500, ResidentTaxCalculator.adjustmentCredit(5_000_000, 1_500_000, 410_000))
        assertEquals(0, ResidentTaxCalculator.adjustmentCredit(25_000_001, 20_000_000, 50_000))
    }

    @Test
    fun `住民税の生命保険料控除と地震保険料控除`() {
        val c = ResidentTaxCalculator
        assertEquals(28_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 80_000)))
        assertEquals(35_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 80_000, oldGeneral = 80_000)))
        assertEquals(28_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 30_000, oldGeneral = 20_000)))
        assertEquals(70_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(80_000, 80_000, 80_000, 80_000, 80_000)))
        assertEquals(25_000, c.earthquakeDeduction(EarthquakePremiums(80_000, 20_000)))
        assertEquals(7_500, c.earthquakeDeduction(EarthquakePremiums(0, 10_000)))
    }

    @Test
    fun `ふるさと納税の特例控除は2027年の所得から193万円が上限`() {
        val rich = IncomeTaxInputs(salaries = listOf(SalarySlip("会社", revenue = 200_000_000)))
        fun limit(year: Int) = run(sideBooks.copy(year = year), rich).base.residentTax.hometownLimit
        assertEquals(4_382_000, limit(2027)) // 1,930,000 ÷ 44.055% + 2,000
        assertTrue(limit(2026) > 8_000_000)
    }

    @Test
    fun `消費税の計算方法は年分で決まる`() {
        fun f(setting: ConsumptionTaxMethod, year: Int, base: Long) = OutlookCalculator.consumptionTaxMethod(setting, year, base)
        assertEquals(ConsumptionTaxMethod.SPECIAL_20, f(ConsumptionTaxMethod.SPECIAL_20, 2026, 0))
        assertEquals(ConsumptionTaxMethod.SPECIAL_30, f(ConsumptionTaxMethod.SPECIAL_20, 2027, 0))
        assertNull(f(ConsumptionTaxMethod.SPECIAL_20, 2026, 10_000_001))
        assertNull(f(ConsumptionTaxMethod.GENERAL, 2026, 0))
        assertNull(run(books.copy(consumptionTaxMethod = null), inputs).base.consumptionTax)
    }

    @Test
    fun `年末までの見込みは、始めた月から先月までの平均を使う`() {
        val months = mapOf(4 to MonthTotals(300_000, 60_000), 5 to MonthTotals(100_000, 40_000), 6 to MonthTotals(50_000, 80_000))
        val f = OutlookCalculator.forecast(2026, LocalDate.of(2026, 6, 10), months, 0)!!
        // 売上: 平均20万 × 6か月 + 今月の足りない15万。経費: 平均5万 × 6か月（今月はもう超えている）
        assertEquals(OutlookForecast(1_350_000, 300_000), f)
        // 先の月の分をもう登録していれば、その月には足さない
        val booked = months + (7..12).associateWith { MonthTotals(0, 50_000) }
        assertEquals(0, OutlookCalculator.forecast(2026, LocalDate.of(2026, 6, 10), booked, 0)!!.expenses)
        // 経費18万円のうち9万円が私用なら、見込みも半分
        assertEquals(150_000, OutlookCalculator.forecast(2026, LocalDate.of(2026, 6, 10), months, 90_000)!!.expenses)
        assertNull(OutlookCalculator.forecast(2026, LocalDate.of(2027, 1, 5), months, 0))
        assertNull(OutlookCalculator.forecast(2026, LocalDate.of(2026, 4, 20), months, 0))
    }

    @Test
    fun `前の年の入力を仮に使うとき、寄附と予定納税は引き継がない`() {
        val p = OutlookCalculator.provisionalInputs(inputs.copy(prepaidTax = 10_000, blueDeductionMaximum = 550_000), null, 2027)
        assertTrue(p.donations.isEmpty())
        assertEquals(0, p.prepaidTax)
        assertEquals(100_000, p.blueDeductionMaximum)
        // 寄附だけ先に入れた年は、給与などがまだとみなし、寄附は今年の分を使う
        val saved = IncomeTaxInputs(donations = listOf(DonationItem("△△市", amount = 30_000)))
        assertTrue(OutlookCalculator.lacksProfile(saved))
        assertFalse(OutlookCalculator.lacksProfile(inputs))
        assertEquals(saved.donations, OutlookCalculator.provisionalInputs(inputs, saved, 2026).donations)
        assertEquals(inputs.socialInsurance, p.socialInsurance)
    }

    @Test
    fun `金額の範囲を確かめる`() {
        assertFailsWith<IllegalArgumentException> { OutlookRequest(scenario = OutlookScenario(expenses = -1)).validate() }
        assertFailsWith<IllegalArgumentException> { OutlookRequest(expectedSales = Long.MAX_VALUE).validate() }
    }
}

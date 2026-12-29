package jp.aoiro.keiri.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class IncomeTaxCalculatorTest {
    @Test
    fun `事業所得だけの個人事業主の令和8年分`() {
        val r = IncomeTaxCalculator.calculate(
            year = 2026,
            businessRevenue = 8_000_000,
            incomeBeforeBlueDeduction = 5_000_000,
            withholdingTax = 100_000,
            inputs = IncomeTaxInputs(
                socialInsurance = listOf(PremiumItem("国民健康保険", 200_000), PremiumItem("国民年金", 100_000)),
                smallBusinessMutualAid = listOf(PremiumItem("小規模企業共済", 840_000)),
                lifeInsurance = LifeInsurancePremiums(newGeneral = 100_000),
                earthquakeInsurance = EarthquakePremiums(earthquake = 30_000),
                donations = listOf(DonationItem("〇〇市", amount = 50_000)),
            ),
        )
        assertEquals(650_000, r.blueDeduction)
        assertEquals(4_350_000, r.businessIncome)
        assertEquals(4_350_000, r.totalIncome)
        assertEquals(300_000, r.socialInsuranceDeduction)
        assertEquals(840_000, r.smallBusinessMutualAidDeduction)
        assertEquals(40_000, r.lifeInsuranceDeduction)
        assertEquals(30_000, r.earthquakeInsuranceDeduction)
        assertEquals(1_040_000, r.basicDeduction)
        assertEquals(2_250_000, r.subtotalDeductions)
        assertEquals(48_000, r.donationDeduction)
        assertEquals(2_298_000, r.totalDeductions)
        assertEquals(2_052_000, r.taxableIncome)
        assertEquals(107_700, r.incomeTax)
        assertEquals(2_261, r.reconstructionTax)
        assertEquals(109_961, r.totalIncomeTax)
        assertEquals(9_900, r.declaredTax)
        assertEquals(9_900, r.taxDue)
        assertEquals(0, r.refund)
    }

    @Test
    fun `源泉徴収が多ければ還付になり、予定納税も差し引く`() {
        val r = IncomeTaxCalculator.calculate(2026, 3_000_000, 2_000_000, 306_300, IncomeTaxInputs(prepaidTax = 10_000))
        // 2,000,000 - 650,000 = 1,350,000、基礎控除 1,040,000 → 課税 310,000 → 15,500
        assertEquals(310_000, r.taxableIncome)
        assertEquals(15_500, r.incomeTax)
        assertEquals(325, r.reconstructionTax)
        assertEquals(15_825 - 306_300, r.declaredTax)
        assertEquals(0, r.taxDue)
        assertEquals(306_300 - 15_825 + 10_000, r.refund)
    }

    @Test
    fun `赤字なら税額は0で源泉徴収税額がそのまま戻る`() {
        val r = IncomeTaxCalculator.calculate(2026, 500_000, -200_000, 51_050, IncomeTaxInputs())
        assertEquals(0, r.blueDeduction)
        assertEquals(-200_000, r.businessIncome)
        assertEquals(0, r.totalIncome)
        assertEquals(0, r.taxableIncome)
        assertEquals(0, r.totalIncomeTax)
        assertEquals(-51_050, r.declaredTax)
        assertEquals(51_050, r.refund)
    }

    @Test
    fun `速算表の境目`() {
        assertEquals(97_450, IncomeTaxCalculator.taxOn(1_949_000))
        assertEquals(232_400, IncomeTaxCalculator.taxOn(3_299_000))
        assertEquals(962_300, IncomeTaxCalculator.taxOn(6_949_000))
        assertEquals(1_433_770, IncomeTaxCalculator.taxOn(8_999_000))
        assertEquals(4_403_670, IncomeTaxCalculator.taxOn(17_999_000))
        assertEquals(13_203_600, IncomeTaxCalculator.taxOn(39_999_000))
        assertEquals(13_204_000, IncomeTaxCalculator.taxOn(40_000_000))
    }

    @Test
    fun `基礎控除は年分と合計所得で変わる`() {
        assertEquals(1_040_000, IncomeTaxCalculator.basicDeduction(2026, 4_890_000))
        assertEquals(670_000, IncomeTaxCalculator.basicDeduction(2026, 4_890_001))
        assertEquals(620_000, IncomeTaxCalculator.basicDeduction(2026, 6_550_001))
        assertEquals(480_000, IncomeTaxCalculator.basicDeduction(2026, 23_500_001))
        assertEquals(0, IncomeTaxCalculator.basicDeduction(2026, 25_000_001))
        assertEquals(950_000, IncomeTaxCalculator.basicDeduction(2025, 1_320_000))
        assertEquals(880_000, IncomeTaxCalculator.basicDeduction(2025, 1_320_001))
        assertFailsWith<IllegalArgumentException> { IncomeTaxCalculator.basicDeduction(2024, 1_000_000) }
    }

    @Test
    fun `生命保険料控除は新旧の組み合わせと上限`() {
        assertEquals(20_000, IncomeTaxCalculator.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 20_000)))
        // 30,001 / 2 = 15,000.5 → 切上げ 15,001 + 10,000
        assertEquals(25_001, IncomeTaxCalculator.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 30_001)))
        assertEquals(50_000, IncomeTaxCalculator.lifeInsuranceDeduction(LifeInsurancePremiums(oldGeneral = 200_000)))
        // 新旧両方: 旧だけ(50,000)の方が有利
        assertEquals(50_000, IncomeTaxCalculator.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 100_000, oldGeneral = 200_000)))
        // 新旧両方: 合計は4万円まで
        assertEquals(40_000, IncomeTaxCalculator.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 30_000, oldGeneral = 30_000)))
        assertEquals(120_000, IncomeTaxCalculator.lifeInsuranceDeduction(
            LifeInsurancePremiums(oldGeneral = 200_000, oldPension = 200_000, careMedical = 100_000),
        ))
    }

    @Test
    fun `23歳未満の扶養親族がいると一般の生命保険料控除は令和8・9年分だけ最高6万円`() {
        val c = IncomeTaxCalculator
        assertEquals(30_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 30_000), childRaise = true))
        assertEquals(45_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 60_000), childRaise = true))
        assertEquals(60_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 150_000, oldGeneral = 200_000), childRaise = true))
        // 旧契約だけなら上乗せはない。全体の上限は12万円のまま
        assertEquals(50_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(oldGeneral = 200_000), childRaise = true))
        assertEquals(120_000, c.lifeInsuranceDeduction(LifeInsurancePremiums(newGeneral = 150_000, newPension = 100_000, careMedical = 100_000), childRaise = true))

        fun life(year: Int, birthDate: String) = c.calculate(
            year, 5_000_000, 5_000_000, 0,
            IncomeTaxInputs(lifeInsurance = LifeInsurancePremiums(newGeneral = 150_000), dependents = listOf(Dependent("子", "子", birthDate))),
        ).lifeInsuranceDeduction
        assertEquals(60_000, life(2026, "2015-05-01"))
        assertEquals(40_000, life(2025, "2015-05-01"))
        assertEquals(40_000, life(2026, "2003-05-01"))
    }

    @Test
    fun `地震保険料控除と寄附金控除`() {
        assertEquals(50_000, IncomeTaxCalculator.earthquakeDeduction(EarthquakePremiums(earthquake = 80_000)))
        assertEquals(12_500, IncomeTaxCalculator.earthquakeDeduction(EarthquakePremiums(oldLongTerm = 15_000)))
        assertEquals(50_000, IncomeTaxCalculator.earthquakeDeduction(EarthquakePremiums(earthquake = 40_000, oldLongTerm = 30_000)))
        assertEquals(0, IncomeTaxCalculator.donationDeduction(1_500, 3_000_000))
        // 総所得金額等の40%が上限
        assertEquals(398_000, IncomeTaxCalculator.donationDeduction(1_000_000, 1_000_000))
    }

    @Test
    fun `入力の検証`() {
        assertFailsWith<IllegalArgumentException> { IncomeTaxInputs(socialInsurance = listOf(PremiumItem("", 1))).validate() }
        assertFailsWith<IllegalArgumentException> { IncomeTaxInputs(prepaidTax = -1).validate() }
        assertFailsWith<IllegalArgumentException> { IncomeTaxInputs(blueDeductionMaximum = 1).validate() }
        IncomeTaxInputs().validate()
    }

    @Test
    fun `55万円控除は令和8年分まで`() {
        assertEquals(550_000, BlueDeduction.amount(1_000_000, 550_000, 2026))
        assertFailsWith<IllegalArgumentException> { BlueDeduction.amount(1_000_000, 550_000, 2027) }
    }

    @Test
    fun `給与所得控除（令和8年分は最低74万円、660万円未満は4,000円刻み）`() {
        val c = IncomeTaxCalculator
        assertEquals(0, c.salaryIncome(2026, 690_000))
        assertEquals(0, c.salaryIncome(2026, 700_000))
        assertEquals(1_000, c.salaryIncome(2026, 741_000))
        assertEquals(260_000, c.salaryIncome(2026, 1_000_000))
        assertEquals(1_450_000, c.salaryIncome(2026, 2_190_000))
        assertEquals(1_451_000, c.salaryIncome(2026, 2_192_000))
        assertEquals(1_456_000, c.salaryIncome(2026, 2_199_999))
        assertEquals(1_460_000, c.salaryIncome(2026, 2_200_000))
        assertEquals(2_020_000, c.salaryIncome(2026, 3_000_000))
        assertEquals(2_020_000, c.salaryIncome(2026, 3_003_999))
        assertEquals(3_560_000, c.salaryIncome(2026, 5_000_000))
        assertEquals(6_100_000, c.salaryIncome(2026, 8_000_000))
        assertEquals(23_050_000, c.salaryIncome(2026, 25_000_000))
        // 令和7年分（国税庁の手引きの例: 1,920,500円 → 1,264,000円）
        assertEquals(1_264_000, c.salaryIncome(2025, 1_920_500))
        assertEquals(1_150_000, c.salaryIncome(2025, 1_800_000))
    }

    @Test
    fun `所得金額調整控除は850万円超の部分の10%（15万円まで）`() {
        assertEquals(0, IncomeTaxCalculator.incomeAdjustmentDeduction(8_500_000))
        assertEquals(50_001, IncomeTaxCalculator.incomeAdjustmentDeduction(9_000_005))
        assertEquals(150_000, IncomeTaxCalculator.incomeAdjustmentDeduction(25_000_000))
    }

    @Test
    fun `副業モード 年末調整なしの高い給与と事業所得を合算する`() {
        val inputs = IncomeTaxInputs(
            salaries = listOf(SalarySlip("本業株式会社", "東京都", 25_000_000, 5_000_000, 1_500_000, yearEndAdjusted = false)),
            donations = listOf(DonationItem("ふるさと町", amount = 500_000)),
            spouse = SpouseInfo("配偶者", "1987-06-01", income = 0),
            dependents = listOf(Dependent("子", "子", "2009-04-01")),
        )
        val r = IncomeTaxCalculator.calculate(2026, 5_000_000, 3_000_000, 100_000, inputs)
        assertEquals(2_350_000, r.businessIncome)
        assertEquals(150_000, r.incomeAdjustmentDeduction) // 17歳の子がいる
        assertEquals(22_900_000, r.salaryIncome)
        assertEquals(25_250_000, r.totalIncome)
        assertEquals(0, r.basicDeduction) // 合計所得2,500万円超
        assertEquals(0, r.spouseDeduction) // 合計所得1,000万円超
        assertEquals(380_000, r.dependentDeduction)
        assertEquals(498_000, r.donationDeduction)
        assertEquals(1_500_000, r.socialInsuranceDeduction)
        assertEquals(22_872_000, r.taxableIncome)
        assertEquals(6_352_800, r.incomeTax)
        assertEquals(133_408, r.reconstructionTax)
        assertEquals(5_100_000, r.withholdingTax)
        assertEquals(5_000_000, r.salaryWithholdingTax)
        assertEquals(1_386_200, r.declaredTax)
    }

    @Test
    fun `事業の赤字は給与と差し引きできる`() {
        val inputs = IncomeTaxInputs(salaries = listOf(SalarySlip("会社", "", 5_000_000, 100_000)))
        val r = IncomeTaxCalculator.calculate(2026, 500_000, -1_000_000, 0, inputs)
        assertEquals(-1_000_000, r.businessIncome)
        assertEquals(3_560_000, r.salaryIncome)
        assertEquals(2_560_000, r.totalIncome)
    }

    @Test
    fun `配偶者控除と配偶者特別控除`() {
        fun f(income: Long, birth: String = "1980-01-02") = FamilyDeductions(2026, SpouseInfo("配偶者", birth, income), emptyList())
        assertEquals(380_000, f(620_000).spouseDeduction(5_000_000))
        assertEquals(480_000, f(0, "1955-05-05").spouseDeduction(5_000_000)) // 70歳以上
        assertEquals(380_000, f(620_001).spouseDeduction(5_000_000)) // 特別控除 62万超95万以下
        assertEquals(360_000, f(1_000_000).spouseDeduction(5_000_000))
        assertEquals(10_000, f(1_330_000).spouseDeduction(9_800_000))
        assertEquals(0, f(1_330_001).spouseDeduction(5_000_000))
        assertEquals(130_000, f(0).spouseDeduction(10_000_000))
        assertEquals(0, f(0).spouseDeduction(10_000_001))
        // 令和7年分は58万円が境目
        assertEquals(380_000, FamilyDeductions(2025, SpouseInfo("配偶者", "1980-01-02", 600_000), emptyList()).spouseDeduction(5_000_000))
        assertEquals(false, FamilyDeductions(2025, SpouseInfo("配偶者", "1980-01-02", 600_000), emptyList()).spouseIsDependent)
    }

    @Test
    fun `扶養控除と障害者控除`() {
        val f = FamilyDeductions(2026, null, listOf(
            Dependent("A", "子", "2015-06-01"), // 11歳: 0
            Dependent("B", "子", "2010-06-01"), // 16歳: 38万
            Dependent("C", "子", "2004-01-02"), // 22歳: 63万
            Dependent("D", "子", "2004-01-01"), // 1月1日生まれは23歳: 38万
            Dependent("E", "父", "1950-03-03"), // 同居老親: 58万
            Dependent("F", "祖母", "1950-03-03", livingTogether = false), // 老人: 48万
            Dependent("G", "子", "2008-06-01", income = 700_000), // 所得超過: 0
            Dependent("H", "子", "2018-06-01", disability = Disability.SPECIAL), // 同居特別障害者: 75万
        ))
        assertEquals(380_000 + 630_000 + 380_000 + 580_000 + 480_000, f.dependentDeduction())
        assertEquals(750_000, f.disabilityDeduction())
        assertEquals(true, f.incomeAdjustmentEligible)
        assertEquals(22, f.age("2004-01-02"))
        assertEquals(23, f.age("2004-01-01"))
    }
}

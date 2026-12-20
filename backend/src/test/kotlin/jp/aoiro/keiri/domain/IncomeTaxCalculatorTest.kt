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
}

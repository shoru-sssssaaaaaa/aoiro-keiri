package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

/** 翌年度に払う住民税（森林環境税を含む）の見込み */
@Serializable
data class ResidentTaxResult(
    /** 住民税の所得控除の合計 */
    val totalDeductions: Long,
    /** 課税総所得金額（千円未満切捨） */
    val taxableIncome: Long,
    /** 調整控除 */
    val adjustmentCredit: Long,
    /** 寄附金税額控除（ふるさと納税） */
    val donationCredit: Long,
    /** 所得割（税額控除後、百円未満切捨） */
    val incomeLevy: Long,
    /** 均等割と森林環境税 */
    val flatLevy: Long,
    val total: Long,
    /** ふるさと納税の自己負担が2,000円で済む寄附額の目安（千円未満切捨） */
    val hometownLimit: Long,
)

/**
 * 個人住民税の見込み計算（標準税率: 市区町村民税6%＋道府県民税4%、均等割4,000円＋森林環境税1,000円）。
 * 市区町村と道府県で別々に端数処理をしないので、実際の通知とは数百円ずれることがある。
 * 自治体独自の超過税率、都道府県・市区町村以外への寄附の税額控除、税額控除（住宅ローンなど）は対象外。
 */
object ResidentTaxCalculator {
    private const val FLAT_LEVY = 5_000L

    /** 特例控除額の上限（令和10年度分 = 2027年の所得から。道府県民税と市区町村民税の合計） */
    private const val SPECIAL_CREDIT_CAP = 1_930_000L

    fun calculate(year: Int, inputs: IncomeTaxInputs, income: IncomeTaxResult): ResidentTaxResult {
        val total = income.totalIncome
        val family = FamilyDeductions(year, inputs.spouse, inputs.dependents)
        val human = residentPersonalDeductions(family, inputs.spouse, total)
        val deductions = income.socialInsuranceDeduction + income.smallBusinessMutualAidDeduction +
            lifeInsuranceDeduction(inputs.lifeInsurance) + earthquakeDeduction(inputs.earthquakeInsurance) +
            human.deduction + basicDeduction(total)
        val taxable = (total - deductions).coerceAtLeast(0) / 1000 * 1000

        val relatives = family.qualifiedDependents.size + if (family.spouseIsDependent) 1 else 0
        val levyExempt = total <= exemptLimit(relatives, 320_000)
        val flatExempt = total <= exemptLimit(relatives, 210_000)

        // 所得税との人的控除の差。基礎控除の差は、所得税の基礎控除が引き上げられた後も5万円で計算する
        val gap = human.gap + 50_000
        val gross = if (levyExempt) 0 else taxable / 10
        val adjustment = minOf(adjustmentCredit(total, taxable, gap), gross)
        val levy = gross - adjustment

        val ratio = specialCreditRatio(taxable - gap)
        val cap = (levy * 20 / 100).let { if (year >= 2027) minOf(it, SPECIAL_CREDIT_CAP) else it }
        val hometown = inputs.donations.filter { it.hometown }.sumOf { it.amount }
        val basicCredit = (minOf(hometown, total * 30 / 100) - 2_000).coerceAtLeast(0) / 10
        val specialCredit = minOf((hometown - 2_000).coerceAtLeast(0) * ratio / 100_000, cap)
        val donationCredit = minOf(basicCredit + specialCredit, levy)

        val incomeLevy = (levy - donationCredit) / 100 * 100
        val flat = if (flatExempt) 0 else FLAT_LEVY
        return ResidentTaxResult(
            totalDeductions = deductions,
            taxableIncome = taxable,
            adjustmentCredit = adjustment,
            donationCredit = donationCredit,
            incomeLevy = incomeLevy,
            flatLevy = flat,
            total = incomeLevy + flat,
            hometownLimit = if (cap <= 0) 0 else (cap * 100_000 / ratio + 2_000) / 1000 * 1000,
        )
    }

    /** 非課税になる所得の上限。扶養している人がいなければ45万円 */
    private fun exemptLimit(relatives: Int, addition: Long): Long =
        if (relatives == 0) 450_000 else 350_000L * (relatives + 1) + 100_000 + addition

    fun basicDeduction(totalIncome: Long): Long = when {
        totalIncome <= 24_000_000 -> 430_000
        totalIncome <= 24_500_000 -> 290_000
        totalIncome <= 25_000_000 -> 150_000
        else -> 0
    }

    /** 調整控除（市区町村3%＋道府県2%）。合計所得金額が2,500万円を超えると0 */
    fun adjustmentCredit(totalIncome: Long, taxable: Long, gap: Long): Long = when {
        totalIncome > 25_000_000 -> 0
        taxable <= 2_000_000 -> minOf(gap, taxable) * 5 / 100
        else -> maxOf(gap - (taxable - 2_000_000), 50_000) * 5 / 100
    }

    /** ふるさと納税の特例控除の割合（×100,000）= 90% − 所得税率 × 1.021 */
    fun specialCreditRatio(base: Long): Long = when {
        base < 0 -> 90_000
        base <= 1_950_000 -> 84_895
        base <= 3_300_000 -> 79_790
        base <= 6_950_000 -> 69_580
        base <= 9_000_000 -> 66_517
        base <= 18_000_000 -> 56_307
        base <= 40_000_000 -> 49_160
        else -> 44_055
    }

    /** 生命保険料控除（住民税）。新契約は各2.8万円、旧契約は各3.5万円、合計7万円まで */
    fun lifeInsuranceDeduction(p: LifeInsurancePremiums): Long {
        fun new(x: Long): Long = when {
            x <= 0 -> 0
            x <= 12_000 -> x
            x <= 32_000 -> ceilDiv(x, 2) + 6_000
            x <= 56_000 -> ceilDiv(x, 4) + 14_000
            else -> 28_000
        }
        fun old(x: Long): Long = when {
            x <= 0 -> 0
            x <= 15_000 -> x
            x <= 40_000 -> ceilDiv(x, 2) + 7_500
            x <= 70_000 -> ceilDiv(x, 4) + 17_500
            else -> 35_000
        }
        fun category(n: Long, o: Long) = maxOf(new(n), old(o), minOf(new(n) + old(o), 28_000))
        return minOf(category(p.newGeneral, p.oldGeneral) + category(p.newPension, p.oldPension) + new(p.careMedical), 70_000)
    }

    /** 地震保険料控除（住民税）。支払額の半分、合計2.5万円まで */
    fun earthquakeDeduction(p: EarthquakePremiums): Long {
        val quake = minOf(ceilDiv(p.earthquake.coerceAtLeast(0), 2), 25_000)
        val old = when {
            p.oldLongTerm <= 0 -> 0
            p.oldLongTerm <= 5_000 -> p.oldLongTerm
            p.oldLongTerm <= 15_000 -> ceilDiv(p.oldLongTerm, 2) + 2_500
            else -> 10_000
        }
        return minOf(quake + old, 25_000)
    }

    /** 配偶者・扶養・障害者の控除（住民税の額）と、所得税との差（調整控除に使う） */
    private data class Personal(val deduction: Long, val gap: Long)

    private fun residentPersonalDeductions(family: FamilyDeductions, spouse: SpouseInfo?, taxpayerIncome: Long): Personal {
        var deduction = 0L
        var gap = 0L
        fun add(manYen: Int, gapManYen: Int) {
            deduction += manYen * 10_000L
            gap += gapManYen * 10_000L
        }
        fun disability(kind: Int, together: Boolean) {
            when (kind) {
                Disability.ORDINARY -> add(26, 1)
                Disability.SPECIAL -> if (together) add(53, 22) else add(30, 10)
            }
        }
        for (d in family.qualifiedDependents) {
            disability(d.disability, d.livingTogether)
            val age = family.age(d.birthDate)
            when {
                age < 16 -> {}
                age in 19..22 -> add(45, 18)
                age >= 70 -> if (d.livingTogether && d.relation.trim() in FamilyDeductions.LINEAL_ASCENDANTS) add(45, 13) else add(38, 10)
                else -> add(33, 5)
            }
        }
        if (spouse != null) {
            if (family.spouseIsDependent) disability(spouse.disability, spouse.livingTogether)
            val tier = when {
                taxpayerIncome <= 9_000_000 -> 0
                taxpayerIncome <= 9_500_000 -> 1
                taxpayerIncome <= 10_000_000 -> 2
                else -> null
            }
            if (tier != null && family.spouseIsDependent) {
                if (family.age(spouse.birthDate) >= 70) add(listOf(38, 26, 13)[tier], listOf(10, 6, 3)[tier])
                else add(listOf(33, 22, 11)[tier], listOf(5, 4, 2)[tier])
            } else if (tier != null) {
                // 配偶者の所得が今の扶養の上限を超えるときは、調整控除の差はない
                SPOUSE_SPECIAL.firstOrNull { spouse.income <= it.first }?.let { add(it.second[tier], 0) }
            }
        }
        return Personal(deduction, gap)
    }

    /** 配偶者特別控除（住民税）: 配偶者の合計所得金額の上限 → 本人の所得区分ごとの控除額（万円） */
    private val SPOUSE_SPECIAL = listOf(
        1_000_000L to listOf(33, 22, 11), 1_050_000L to listOf(31, 21, 11), 1_100_000L to listOf(26, 18, 9),
        1_150_000L to listOf(21, 14, 7), 1_200_000L to listOf(16, 11, 6), 1_250_000L to listOf(11, 8, 4),
        1_300_000L to listOf(6, 4, 2), 1_330_000L to listOf(3, 2, 1),
    )

    private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b
}

/** 個人事業税の見込み */
object BusinessTaxCalculator {
    /** 事業主控除（1年分）。年の途中で開業・廃業した年の月割りは対象外 */
    const val OWNER_DEDUCTION = 2_900_000L

    /** 青色申告特別控除は引けない。税率は多くの業種で5% */
    fun calculate(incomeBeforeBlueDeduction: Long): Long =
        (incomeBeforeBlueDeduction - OWNER_DEDUCTION).coerceAtLeast(0) / 1000 * 1000 * 5 / 100 / 100 * 100
}

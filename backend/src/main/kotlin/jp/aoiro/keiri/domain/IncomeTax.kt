package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

/** 社会保険料・小規模企業共済等掛金の1行（種類と支払額） */
@Serializable
data class PremiumItem(val kind: String, val amount: Long)

/** 寄附金（ふるさと納税を含む）の1行 */
@Serializable
data class DonationItem(
    val name: String,
    val address: String = "",
    val amount: Long,
    /** 都道府県・市区町村への寄附（ふるさと納税）。住民税の欄にも載せる */
    val hometown: Boolean = true,
)

/** 生命保険料（1年間に支払った額。新・旧の区分は保険会社の控除証明書に書いてある） */
@Serializable
data class LifeInsurancePremiums(
    val newGeneral: Long = 0,
    val oldGeneral: Long = 0,
    val newPension: Long = 0,
    val oldPension: Long = 0,
    val careMedical: Long = 0,
)

@Serializable
data class EarthquakePremiums(val earthquake: Long = 0, val oldLongTerm: Long = 0)

/**
 * 本業などの給与（源泉徴収票1枚分）。副業として事業をしている人が、給与と合算して申告するときに入れる。
 */
@Serializable
data class SalarySlip(
    /** 支払者（会社）の名称 */
    val payer: String = "",
    /** 支払者の法人番号または所在地（第二表「所得の内訳」に必要） */
    val payerLocation: String = "",
    /** 支払金額 */
    val revenue: Long = 0,
    /** 源泉徴収税額 */
    val withheld: Long = 0,
    /** 給与から差し引かれた社会保険料（健康保険・厚生年金・雇用保険など） */
    val socialInsurance: Long = 0,
    /** 会社で年末調整を受けたか（給与が2,000万円を超えると受けられない） */
    val yearEndAdjusted: Boolean = true,
)

/** 障害者の区分: 0 = なし、1 = 障害者、2 = 特別障害者 */
object Disability {
    const val NONE = 0
    const val ORDINARY = 1
    const val SPECIAL = 2
}

/** 配偶者（生計を一にしている人）。所得は1年間の合計所得金額の見積額 */
@Serializable
data class SpouseInfo(
    val name: String = "",
    /** 生年月日（yyyy-MM-dd） */
    val birthDate: String = "",
    /** 合計所得金額（給与だけなら給与所得控除後の金額） */
    val income: Long = 0,
    val disability: Int = Disability.NONE,
    val livingTogether: Boolean = true,
    /** 別居のときの住所（第二表の住民税の欄） */
    val address: String = "",
)

/** 扶養親族の候補（配偶者以外の、生計を一にしている親族）。16歳未満の子も住民税のために入れる */
@Serializable
data class Dependent(
    val name: String = "",
    /** 続柄（子・父・母など） */
    val relation: String = "",
    val birthDate: String = "",
    val income: Long = 0,
    val disability: Int = Disability.NONE,
    val livingTogether: Boolean = true,
    val address: String = "",
)

/** 確定申告で決算書の外から入れる数字（年ごとに保存する） */
@Serializable
data class IncomeTaxInputs(
    /** 国民年金・国民健康保険・国民年金基金など */
    val socialInsurance: List<PremiumItem> = emptyList(),
    /** 小規模企業共済・iDeCo など */
    val smallBusinessMutualAid: List<PremiumItem> = emptyList(),
    val lifeInsurance: LifeInsurancePremiums = LifeInsurancePremiums(),
    val earthquakeInsurance: EarthquakePremiums = EarthquakePremiums(),
    val donations: List<DonationItem> = emptyList(),
    /** 予定納税額（第1期・第2期の合計） */
    val prepaidTax: Long = 0,
    /** 青色申告特別控除の上限（65万円は e-Tax で提出する場合） */
    val blueDeductionMaximum: Long = 650_000,
    /** 住民税の徴収方法: 1 = 特別徴収（給与から差引き）、2 = 自分で納付 */
    val residentTaxCollection: Int = 2,
    /** 副業モード: 本業などの給与（源泉徴収票）。空なら事業所得だけで申告する */
    val salaries: List<SalarySlip> = emptyList(),
    /** 配偶者（いなければ null） */
    val spouse: SpouseInfo? = null,
    /** 扶養親族（16歳未満の子も含める） */
    val dependents: List<Dependent> = emptyList(),
    /** 源泉徴収された報酬の支払者 → 法人番号または所在地（第二表「所得の内訳」に必要） */
    val payerLocations: Map<String, String> = emptyMap(),
) {
    fun validate() {
        val errors = buildList {
            (socialInsurance + smallBusinessMutualAid).forEach {
                if (it.kind.isBlank()) add("保険料等の種類を入力してください")
                if (it.amount < 0) add("「${it.kind}」の金額がマイナスです")
            }
            if (socialInsurance.size > 3) add("社会保険料は3行までにしてください（同じ種類はまとめて入力）")
            if (smallBusinessMutualAid.size > 3) add("小規模企業共済等掛金は3行までにしてください")
            with(lifeInsurance) {
                if (listOf(newGeneral, oldGeneral, newPension, oldPension, careMedical).any { it < 0 }) add("生命保険料にマイナスの金額があります")
            }
            if (earthquakeInsurance.earthquake < 0 || earthquakeInsurance.oldLongTerm < 0) add("地震保険料にマイナスの金額があります")
            donations.forEach {
                if (it.name.isBlank()) add("寄附先の名称を入力してください")
                if (it.amount <= 0) add("寄附金「${it.name}」の金額を入力してください")
            }
            if (prepaidTax < 0) add("予定納税額がマイナスです")
            if (blueDeductionMaximum !in BlueDeduction.allowedMaximums) add("青色申告特別控除の上限が不正です")
            if (residentTaxCollection !in 1..2) add("住民税の徴収方法が不正です")
            if (salaries.size > 3) add("源泉徴収票は3枚までにしてください")
            salaries.forEachIndexed { i, s ->
                val label = s.payer.ifBlank { "${i + 1}枚目" }
                if (s.payer.isBlank()) add("給与の支払者（会社名）を入力してください")
                if (s.revenue <= 0) add("給与「$label」の支払金額を入力してください")
                if (s.withheld < 0 || s.socialInsurance < 0) add("給与「$label」にマイナスの金額があります")
                if (s.withheld > s.revenue || s.socialInsurance > s.revenue) add("給与「$label」の源泉徴収税額・社会保険料が支払金額を超えています")
                if (s.payerLocation.length > 100) add("給与「$label」の支払者の所在地は100文字までにしてください")
            }
            if (payerLocations.values.any { it.length > 100 }) add("支払者の所在地は100文字までにしてください")
            spouse?.let { sp ->
                if (sp.name.isBlank()) add("配偶者の氏名を入力してください")
                if (!isDate(sp.birthDate)) add("配偶者の生年月日を入力してください")
                if (sp.income < 0) add("配偶者の所得がマイナスです")
                if (sp.disability !in 0..2) add("配偶者の障害者の区分が不正です")
            }
            if (dependents.size > 4) add("扶養親族は4人までにしてください（申告書第二表の欄が4行です）")
            dependents.forEach { d ->
                val label = d.name.ifBlank { "扶養親族" }
                if (d.name.isBlank()) add("扶養親族の氏名を入力してください")
                if (d.relation.isBlank()) add("「$label」の続柄を入力してください")
                if (d.relation.length > 5) add("「$label」の続柄は5文字までにしてください")
                if (!isDate(d.birthDate)) add("「$label」の生年月日を入力してください")
                if (d.income < 0) add("「$label」の所得がマイナスです")
                if (d.disability !in 0..2) add("「$label」の障害者の区分が不正です")
            }
        }
        if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("\n"))
    }

    private fun isDate(s: String) = runCatching { java.time.LocalDate.parse(s) }.isSuccess
}

/** 第二表「所得の内訳」の1行（源泉徴収された報酬の支払者ごと） */
@Serializable
data class WithholdingRow(val payer: String, val revenue: Long, val withheld: Long, val location: String = "")

/**
 * 確定申告書 第一表の計算結果。番号は申告書の欄の番号（令和8年分の様式）。
 */
@Serializable
data class IncomeTaxResult(
    val year: Int,
    /** ア 事業・営業等の収入金額 */
    val businessRevenue: Long,
    /** ① 事業・営業等の所得金額（青色申告特別控除後） */
    val businessIncome: Long,
    /** カ 給与の収入金額（源泉徴収票の支払金額の合計） */
    val salaryRevenue: Long = 0,
    /** 給与所得控除額 */
    val salaryDeduction: Long = 0,
    /** 所得金額調整控除額 */
    val incomeAdjustmentDeduction: Long = 0,
    /** ⑥ 給与の所得金額（給与所得控除・所得金額調整控除の後） */
    val salaryIncome: Long = 0,
    /** ⑫ 合計（総所得金額） */
    val totalIncome: Long,
    /** ⑬ 社会保険料控除 */
    val socialInsuranceDeduction: Long,
    /** ⑭ 小規模企業共済等掛金控除 */
    val smallBusinessMutualAidDeduction: Long,
    /** ⑮ 生命保険料控除 */
    val lifeInsuranceDeduction: Long,
    /** ⑯ 地震保険料控除 */
    val earthquakeInsuranceDeduction: Long,
    /** ⑲⑳ 勤労学生、障害者控除 */
    val disabilityDeduction: Long = 0,
    /** ㉑㉒ 配偶者（特別）控除 */
    val spouseDeduction: Long = 0,
    /** 配偶者特別控除なら true（第一表の区分1） */
    val spouseSpecial: Boolean = false,
    /** ㉓ 扶養控除 */
    val dependentDeduction: Long = 0,
    /** ㉕ 基礎控除 */
    val basicDeduction: Long,
    /** ㉖ ⑬から㉕までの計 */
    val subtotalDeductions: Long,
    /** ㉙ 寄附金控除 */
    val donationDeduction: Long,
    /** ㉚ 所得から差し引かれる金額の合計 */
    val totalDeductions: Long,
    /** ㉛ 課税される所得金額（千円未満切捨） */
    val taxableIncome: Long,
    /** ㉜ 上の㉛に対する税額 */
    val incomeTax: Long,
    /** ㊷ 差引所得税額 / ㊹ 再差引所得税額（税額控除がないので同じ） */
    val incomeTaxAfterCredits: Long,
    /** ㊺ 復興特別所得税額 */
    val reconstructionTax: Long,
    /** ㊻ 所得税及び復興特別所得税の額 */
    val totalIncomeTax: Long,
    /** ㊾ 源泉徴収税額（事業の報酬分と給与分の合計） */
    val withholdingTax: Long,
    /** うち給与分 */
    val salaryWithholdingTax: Long = 0,
    /** ㊿ 申告納税額（黒字なら百円未満切捨、還付ならマイナス） */
    val declaredTax: Long,
    /** 51 予定納税額 */
    val prepaidTax: Long,
    /** 52 第3期分の税額: 納める税金 */
    val taxDue: Long,
    /** 53 第3期分の税額: 還付される税金 */
    val refund: Long,
    /** 59 青色申告特別控除額 */
    val blueDeduction: Long,
)

/**
 * 所得税（事業所得＋給与所得の個人向け）の計算。
 * 年金・譲渡などほかの所得、医療費控除・配偶者控除・扶養控除などは対象外（画面で案内する）。
 */
object IncomeTaxCalculator {
    /** この計算に対応している年分 */
    val supportedYears = 2025..2027

    fun calculate(
        year: Int,
        businessRevenue: Long,
        incomeBeforeBlueDeduction: Long,
        withholdingTax: Long,
        inputs: IncomeTaxInputs,
    ): IncomeTaxResult {
        require(year in supportedYears) { "${year}年分の税額計算には対応していません" }
        val blue = BlueDeduction.amount(incomeBeforeBlueDeduction, inputs.blueDeductionMaximum, year)
        val businessIncome = incomeBeforeBlueDeduction - blue
        val salaryRevenue = inputs.salaries.sumOf { it.revenue }
        val salaryAfterDeduction = salaryIncome(year, salaryRevenue)
        val family = FamilyDeductions(year, inputs.spouse, inputs.dependents)
        val adjustment = if (family.incomeAdjustmentEligible) incomeAdjustmentDeduction(salaryRevenue).coerceAtMost(salaryAfterDeduction) else 0
        val salaryIncome = salaryAfterDeduction - adjustment
        val salaryWithheld = inputs.salaries.sumOf { it.withheld }
        // 事業の赤字は給与と差し引きできる（損益通算）。引ききれない分は0（損失の繰越は対象外）
        val totalIncome = (businessIncome + salaryIncome).coerceAtLeast(0)

        val social = inputs.salaries.sumOf { it.socialInsurance } + inputs.socialInsurance.sumOf { it.amount }
        val smallBiz = inputs.smallBusinessMutualAid.sumOf { it.amount }
        val life = lifeInsuranceDeduction(inputs.lifeInsurance, childRaise = year in 2026..2027 && family.hasDependentUnder23)
        val quake = earthquakeDeduction(inputs.earthquakeInsurance)
        val basic = basicDeduction(year, totalIncome)
        val disability = family.disabilityDeduction()
        val spouse = family.spouseDeduction(totalIncome)
        val dependents = family.dependentDeduction()
        val subtotal = social + smallBiz + life + quake + disability + spouse + dependents + basic
        val donation = donationDeduction(inputs.donations.sumOf { it.amount }, totalIncome)
        val totalDeductions = subtotal + donation

        val taxable = floorTo((totalIncome - totalDeductions).coerceAtLeast(0), 1000)
        val tax = taxOn(taxable)
        val reconstruction = tax * 21 / 1000
        val totalTax = tax + reconstruction
        val allWithheld = withholdingTax + salaryWithheld
        val net = totalTax - allWithheld
        val declared = if (net > 0) floorTo(net, 100) else net
        val third = declared - inputs.prepaidTax
        return IncomeTaxResult(
            year = year,
            businessRevenue = businessRevenue,
            businessIncome = businessIncome,
            salaryRevenue = salaryRevenue,
            salaryDeduction = salaryRevenue - salaryAfterDeduction,
            incomeAdjustmentDeduction = adjustment,
            salaryIncome = salaryIncome,
            totalIncome = totalIncome,
            socialInsuranceDeduction = social,
            smallBusinessMutualAidDeduction = smallBiz,
            lifeInsuranceDeduction = life,
            earthquakeInsuranceDeduction = quake,
            disabilityDeduction = disability,
            spouseDeduction = spouse,
            spouseSpecial = spouse > 0 && !family.spouseIsDependent,
            dependentDeduction = dependents,
            basicDeduction = basic,
            subtotalDeductions = subtotal,
            donationDeduction = donation,
            totalDeductions = totalDeductions,
            taxableIncome = taxable,
            incomeTax = tax,
            incomeTaxAfterCredits = tax,
            reconstructionTax = reconstruction,
            totalIncomeTax = totalTax,
            withholdingTax = allWithheld,
            salaryWithholdingTax = salaryWithheld,
            declaredTax = declared,
            prepaidTax = inputs.prepaidTax,
            taxDue = if (third > 0) floorTo(third, 100) else 0,
            refund = if (third < 0) -third else 0,
            blueDeduction = blue,
        )
    }

    /**
     * 給与所得の金額（給与所得控除後）。国税庁 タックスアンサー No.1410。
     * 660万円未満は所得税法別表第五（4,000円刻み）と同じ結果になるよう、収入を4,000円単位に切り捨てて計算する。
     */
    fun salaryIncome(year: Int, revenue: Long): Long {
        if (revenue <= 0) return 0
        val b = revenue / 4_000 * 4_000
        when (year) {
            2025 -> when {
                revenue < 651_000 -> return 0
                revenue < 1_900_000 -> return revenue - 650_000
            }
            2026, 2027 -> when {
                // 令和8年分・令和9年分は最低74万円（令和8年度改正）。220万円未満は別表の金額
                revenue < 741_000 -> return 0
                revenue < 2_191_000 -> return revenue - 740_000
                revenue < 2_193_000 -> return 1_451_000
                revenue < 2_196_000 -> return 1_453_000
                revenue < 2_200_000 -> return 1_456_000
            }
            else -> throw IllegalArgumentException("${year}年分の給与所得控除には対応していません")
        }
        return when {
            revenue < 3_600_000 -> b * 7 / 10 - 80_000
            revenue < 6_600_000 -> b * 8 / 10 - 440_000
            revenue < 8_500_000 -> revenue * 9 / 10 - 1_100_000
            else -> revenue - 1_950_000
        }
    }

    /** 所得金額調整控除（子ども・特別障害者等）: (給与収入（1,000万円が上限）− 850万円) × 10%。1円未満切上げ */
    fun incomeAdjustmentDeduction(salaryRevenue: Long): Long {
        if (salaryRevenue <= 8_500_000) return 0
        return ceilDiv(minOf(salaryRevenue, 10_000_000) - 8_500_000, 10)
    }

    /** 所得税の速算表（課税される所得金額は千円未満切捨て済み） */
    fun taxOn(taxable: Long): Long = when {
        taxable <= 0 -> 0
        taxable <= 1_949_000 -> taxable * 5 / 100
        taxable <= 3_299_000 -> taxable * 10 / 100 - 97_500
        taxable <= 6_949_000 -> taxable * 20 / 100 - 427_500
        taxable <= 8_999_000 -> taxable * 23 / 100 - 636_000
        taxable <= 17_999_000 -> taxable * 33 / 100 - 1_536_000
        taxable <= 39_999_000 -> taxable * 40 / 100 - 2_796_000
        else -> taxable * 45 / 100 - 4_796_000
    }

    /** 基礎控除（国税庁 タックスアンサー No.1199。令和8年度改正後） */
    fun basicDeduction(year: Int, totalIncome: Long): Long {
        val high = when {
            totalIncome > 25_000_000 -> return 0
            totalIncome > 24_500_000 -> return 160_000
            totalIncome > 24_000_000 -> return 320_000
            totalIncome > 23_500_000 -> return 480_000
            else -> totalIncome
        }
        return when (year) {
            2025 -> when {
                high <= 1_320_000 -> 950_000
                high <= 3_360_000 -> 880_000
                high <= 4_890_000 -> 680_000
                high <= 6_550_000 -> 630_000
                else -> 580_000
            }
            2026, 2027 -> when {
                high <= 4_890_000 -> 1_040_000
                high <= 6_550_000 -> 670_000
                else -> 620_000
            }
            else -> throw IllegalArgumentException("${year}年分の基礎控除には対応していません")
        }
    }

    /**
     * 生命保険料控除（新制度・旧制度。1円未満の端数は切上げ）。国税庁 No.1140。
     * @param childRaise 23歳未満の扶養親族がいる人の上乗せ（令和8・9年分）。一般の新契約が最高6万円になる
     */
    fun lifeInsuranceDeduction(p: LifeInsurancePremiums, childRaise: Boolean = false): Long {
        fun category(new: Long, old: Long): Long {
            val n = newSystem(new)
            val o = oldSystem(old)
            return when {
                new > 0 && old > 0 -> maxOf(o, minOf(n + o, 40_000))
                old > 0 -> o
                else -> n
            }
        }
        val general = if (childRaise && p.newGeneral > 0) minOf(newSystemWithChild(p.newGeneral) + oldSystem(p.oldGeneral), 60_000)
        else category(p.newGeneral, p.oldGeneral)
        val total = general + category(p.newPension, p.oldPension) + newSystem(p.careMedical)
        return minOf(total, 120_000)
    }

    private fun newSystem(x: Long): Long = when {
        x <= 0 -> 0
        x <= 20_000 -> x
        x <= 40_000 -> ceilDiv(x, 2) + 10_000
        x <= 80_000 -> ceilDiv(x, 4) + 20_000
        else -> 40_000
    }

    private fun newSystemWithChild(x: Long): Long = when {
        x <= 30_000 -> x
        x <= 60_000 -> ceilDiv(x, 2) + 15_000
        x <= 120_000 -> ceilDiv(x, 4) + 30_000
        else -> 60_000
    }

    private fun oldSystem(x: Long): Long = when {
        x <= 0 -> 0
        x <= 25_000 -> x
        x <= 50_000 -> ceilDiv(x, 2) + 12_500
        x <= 100_000 -> ceilDiv(x, 4) + 25_000
        else -> 50_000
    }

    /** 地震保険料控除（旧長期損害保険料を含む。合計の上限5万円） */
    fun earthquakeDeduction(p: EarthquakePremiums): Long {
        val quake = p.earthquake.coerceIn(0, 50_000)
        val old = when {
            p.oldLongTerm <= 0 -> 0
            p.oldLongTerm <= 10_000 -> p.oldLongTerm
            p.oldLongTerm <= 20_000 -> ceilDiv(p.oldLongTerm, 2) + 5_000
            else -> 15_000
        }
        return minOf(quake + old, 50_000)
    }

    /** 寄附金控除 = 寄附金（総所得金額等の40%が上限）− 2,000円 */
    fun donationDeduction(donations: Long, totalIncome: Long): Long {
        if (donations <= 0) return 0
        val capped = minOf(donations, totalIncome * 40 / 100)
        return (capped - 2_000).coerceAtLeast(0)
    }

    private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b
    private fun floorTo(value: Long, unit: Long): Long = if (value <= 0) 0 else value / unit * unit
}

/**
 * 配偶者控除・配偶者特別控除・扶養控除・障害者控除（国税庁 No.1191・1195・1180・1160）。
 * 年齢はその年の12月31日の現況。国外居住の親族・特定親族特別控除・本人の障害者控除は対象外。
 */
class FamilyDeductions(private val year: Int, private val spouse: SpouseInfo?, dependents: List<Dependent>) {
    /** 扶養親族・同一生計配偶者になれる合計所得金額の上限 */
    val incomeLimit: Long = when (year) {
        2025 -> 580_000
        2026, 2027 -> 620_000
        else -> throw IllegalArgumentException("${year}年分の扶養の計算には対応していません")
    }

    /** 扶養親族（所得の条件を満たす人。16歳未満を含む） */
    val qualifiedDependents: List<Dependent> = dependents.filter { it.income <= incomeLimit }

    /** 同一生計配偶者（所得が上限以下の配偶者） */
    val spouseIsDependent: Boolean = spouse != null && spouse.income <= incomeLimit

    fun age(birthDate: String): Int = ageAtYearEnd(year, birthDate)

    /** 障害者控除: 障害者27万円、特別障害者40万円、同居特別障害者75万円 */
    fun disabilityDeduction(): Long {
        val people = qualifiedDependents.map { it.disability to it.livingTogether } +
            listOfNotNull(spouse?.takeIf { spouseIsDependent }?.let { it.disability to it.livingTogether })
        return people.sumOf { (d, together) ->
            when (d) {
                Disability.ORDINARY -> 270_000L
                Disability.SPECIAL -> if (together) 750_000L else 400_000L
                else -> 0L
            }
        }
    }

    /** 配偶者控除または配偶者特別控除。本人の合計所得金額が1,000万円を超えると0 */
    fun spouseDeduction(taxpayerIncome: Long): Long {
        val sp = spouse ?: return 0
        val tier = when {
            taxpayerIncome <= 9_000_000 -> 0
            taxpayerIncome <= 9_500_000 -> 1
            taxpayerIncome <= 10_000_000 -> 2
            else -> return 0
        }
        if (spouseIsDependent) {
            val elderly = age(sp.birthDate) >= 70
            return (if (elderly) listOf(480_000L, 320_000, 160_000) else listOf(380_000L, 260_000, 130_000))[tier]
        }
        val row = SPECIAL_TABLE.firstOrNull { sp.income <= it.first } ?: return 0
        return row.second[tier] * 10_000L
    }

    /** 扶養控除: 一般38万円、特定（19〜22歳）63万円、老人（70歳以上）48万円、同居老親等58万円。16歳未満は0 */
    fun dependentDeduction(): Long = qualifiedDependents.sumOf { d ->
        val age = age(d.birthDate)
        when {
            age < 16 -> 0L
            age in 19..22 -> 630_000L
            age >= 70 -> if (d.livingTogether && d.relation.trim() in LINEAL_ASCENDANTS) 580_000L else 480_000L
            else -> 380_000L
        }
    }

    /** 所得金額調整控除（子ども・特別障害者等）の対象か: 23歳未満の扶養親族、または特別障害者の扶養親族・同一生計配偶者がいる */
    val incomeAdjustmentEligible: Boolean =
        qualifiedDependents.any { age(it.birthDate) < 23 || it.disability == Disability.SPECIAL } ||
            (spouseIsDependent && spouse?.disability == Disability.SPECIAL)

    /** 23歳未満の扶養親族がいるか（生命保険料控除の上乗せの条件） */
    val hasDependentUnder23: Boolean = qualifiedDependents.any { age(it.birthDate) < 23 }

    /** 特定親族特別控除の対象かもしれない（19〜22歳で所得が上限を超え123万円以下）。このアプリでは計算しない */
    val possibleSpecificRelatives: List<Dependent> = dependents.filter { it.income > incomeLimit && it.income <= 1_230_000 && age(it.birthDate) in 19..22 }

    companion object {
        /** 同居老親等になる続柄（本人または配偶者の直系尊属） */
        val LINEAL_ASCENDANTS = setOf("父", "母", "祖父", "祖母", "義父", "義母", "曾祖父", "曾祖母", "養父", "養母")

        /** 配偶者特別控除: 配偶者の合計所得金額の上限 → 本人の所得区分ごとの控除額（万円） */
        private val SPECIAL_TABLE = listOf(
            950_000L to listOf(38, 26, 13), 1_000_000L to listOf(36, 24, 12), 1_050_000L to listOf(31, 21, 11),
            1_100_000L to listOf(26, 18, 9), 1_150_000L to listOf(21, 14, 7), 1_200_000L to listOf(16, 11, 6),
            1_250_000L to listOf(11, 8, 4), 1_300_000L to listOf(6, 4, 2), 1_330_000L to listOf(3, 2, 1),
        )

        /** 12月31日現在の年齢（1月1日生まれは前日の12月31日に1つ年をとる） */
        fun ageAtYearEnd(year: Int, birthDate: String): Int {
            val b = runCatching { java.time.LocalDate.parse(birthDate) }.getOrNull() ?: return 0
            return year - b.year + if (b.monthValue == 1 && b.dayOfMonth == 1) 1 else 0
        }
    }
}

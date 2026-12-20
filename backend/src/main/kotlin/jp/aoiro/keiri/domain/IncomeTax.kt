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
        }
        if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("\n"))
    }
}

/** 第二表「所得の内訳」の1行（源泉徴収された報酬の支払者ごと） */
@Serializable
data class WithholdingRow(val payer: String, val revenue: Long, val withheld: Long)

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
    /** ㊾ 源泉徴収税額 */
    val withholdingTax: Long,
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
 * 所得税（事業所得のみの個人事業主向け）の計算。
 * 給与・年金・譲渡などほかの所得、医療費控除・配偶者控除・扶養控除などは対象外（画面で案内する）。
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
        // 赤字の場合、ほかの所得がないので総所得金額は0（損失の繰越は対象外）
        val totalIncome = businessIncome.coerceAtLeast(0)

        val social = inputs.socialInsurance.sumOf { it.amount }
        val smallBiz = inputs.smallBusinessMutualAid.sumOf { it.amount }
        val life = lifeInsuranceDeduction(inputs.lifeInsurance)
        val quake = earthquakeDeduction(inputs.earthquakeInsurance)
        val basic = basicDeduction(year, totalIncome)
        val subtotal = social + smallBiz + life + quake + basic
        val donation = donationDeduction(inputs.donations.sumOf { it.amount }, totalIncome)
        val totalDeductions = subtotal + donation

        val taxable = floorTo((totalIncome - totalDeductions).coerceAtLeast(0), 1000)
        val tax = taxOn(taxable)
        val reconstruction = tax * 21 / 1000
        val totalTax = tax + reconstruction
        val net = totalTax - withholdingTax
        val declared = if (net > 0) floorTo(net, 100) else net
        val third = declared - inputs.prepaidTax
        return IncomeTaxResult(
            year = year,
            businessRevenue = businessRevenue,
            businessIncome = businessIncome,
            totalIncome = totalIncome,
            socialInsuranceDeduction = social,
            smallBusinessMutualAidDeduction = smallBiz,
            lifeInsuranceDeduction = life,
            earthquakeInsuranceDeduction = quake,
            basicDeduction = basic,
            subtotalDeductions = subtotal,
            donationDeduction = donation,
            totalDeductions = totalDeductions,
            taxableIncome = taxable,
            incomeTax = tax,
            incomeTaxAfterCredits = tax,
            reconstructionTax = reconstruction,
            totalIncomeTax = totalTax,
            withholdingTax = withholdingTax,
            declaredTax = declared,
            prepaidTax = inputs.prepaidTax,
            taxDue = if (third > 0) floorTo(third, 100) else 0,
            refund = if (third < 0) -third else 0,
            blueDeduction = blue,
        )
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

    /** 生命保険料控除（新制度・旧制度。1円未満の端数は切上げ） */
    fun lifeInsuranceDeduction(p: LifeInsurancePremiums): Long {
        fun category(new: Long, old: Long): Long {
            val n = newSystem(new)
            val o = oldSystem(old)
            return when {
                new > 0 && old > 0 -> maxOf(o, minOf(n + o, 40_000))
                old > 0 -> o
                else -> n
            }
        }
        val total = category(p.newGeneral, p.oldGeneral) + category(p.newPension, p.oldPension) + newSystem(p.careMedical)
        return minOf(total, 120_000)
    }

    private fun newSystem(x: Long): Long = when {
        x <= 0 -> 0
        x <= 20_000 -> x
        x <= 40_000 -> ceilDiv(x, 2) + 10_000
        x <= 80_000 -> ceilDiv(x, 4) + 20_000
        else -> 40_000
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

package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

/**
 * 消費税の納付税額の概算（税込経理、売上側の特例計算）。
 *
 * - SPECIAL_20: 2割特例（インボイス登録で課税事業者になった事業者。個人は令和8年分まで）
 * - SPECIAL_30: 3割特例（令和8年度改正。個人事業者の令和9・10年分の見込み）
 *
 * 確定申告書等作成コーナーへ転記する前の確認用。端数処理は申告書の様式に合わせている。
 */
@Serializable
enum class ConsumptionTaxMethod(val payableRatioPercent: Int?) {
    SPECIAL_20(20), SPECIAL_30(30), SIMPLIFIED(null), GENERAL(null)
}

@Serializable
data class ConsumptionTaxResult(
    val method: ConsumptionTaxMethod,
    /** 課税標準額（千円未満切捨）: 10% 分 */
    val taxableBase10: Long,
    /** 課税標準額（千円未満切捨）: 8% 分 */
    val taxableBase8: Long,
    /** 消費税額（国税 7.8% / 6.24%） */
    val nationalTaxOnSales: Long,
    /** 控除対象仕入税額（特例計算によるみなし額） */
    val deemedInputTax: Long,
    /** 差引税額（国税、百円未満切捨） */
    val nationalTaxPayable: Long,
    /** 地方消費税（百円未満切捨） */
    val localTaxPayable: Long,
    /** 納付税額合計 */
    val totalPayable: Long,
)

object ConsumptionTaxCalculator {
    /**
     * @param taxIncludedSales10 10% 課税売上の税込合計
     * @param taxIncludedSales8 8% 課税売上の税込合計
     */
    fun calculate(method: ConsumptionTaxMethod, taxIncludedSales10: Long, taxIncludedSales8: Long): ConsumptionTaxResult {
        val ratio = method.payableRatioPercent
            ?: throw IllegalArgumentException("${method.name} の計算はまだ対応していません")
        val base10 = floorTo(taxIncludedSales10 * 100 / 110, 1000)
        val base8 = floorTo(taxIncludedSales8 * 100 / 108, 1000)
        // 国税: 10% → 7.8%、8% → 6.24%
        val national = base10 * 78 / 1000 + base8 * 624 / 10000
        // 特例: 売上税額の (100 - ratio)% を仕入税額とみなす
        val deemedInput = national * (100 - ratio) / 100
        val nationalPayable = floorTo(national - deemedInput, 100)
        val localPayable = floorTo(nationalPayable * 22 / 78, 100)
        return ConsumptionTaxResult(
            method = method,
            taxableBase10 = base10,
            taxableBase8 = base8,
            nationalTaxOnSales = national,
            deemedInputTax = deemedInput,
            nationalTaxPayable = nationalPayable,
            localTaxPayable = localPayable,
            totalPayable = nationalPayable + localPayable,
        )
    }

    private fun floorTo(value: Long, unit: Long): Long = if (value <= 0) 0 else value / unit * unit
}

/** 消費税の申告で、帳簿の外から入れる数字 */
@Serializable
data class ConsumptionTaxInputs(
    /** 基準期間（2年前）の課税売上高（円）。2割特例は1,000万円以下が条件 */
    val basePeriodSales: Long = 0,
    /** 中間納付税額（国税） */
    val interimNational: Long = 0,
    /** 中間納付譲渡割額（地方消費税） */
    val interimLocal: Long = 0,
) {
    fun validate() {
        require(basePeriodSales >= 0 && interimNational >= 0 && interimLocal >= 0) { "金額は0以上で入力してください" }
    }
}

/**
 * 消費税及び地方消費税の申告書（一般用）第一表・第二表と付表6（2割特例）の数字。
 * 欄の番号はコメントに書いた。税率ごとに計算してから合計する（付表6の順）。
 */
@Serializable
data class ConsumptionTaxReturnFigures(
    val method: ConsumptionTaxMethod,
    /** 課税資産の譲渡等の対価の額（税抜、円未満切捨）6.24% / 7.8% / 合計 */
    val sales8: Long,
    val sales10: Long,
    val salesTotal: Long,
    /** 課税標準額（千円未満切捨）。第一表① */
    val base8: Long,
    val base10: Long,
    val base: Long,
    /** 課税標準額に対する消費税額。第一表② */
    val tax8: Long,
    val tax10: Long,
    val tax: Long,
    /** 控除対象仕入税額（2割特例では特別控除税額）。第一表④ */
    val deduction8: Long,
    val deduction10: Long,
    val deduction: Long,
    /** ⑧ 控除不足還付税額 */
    val shortfallRefund: Long,
    /** ⑨ 差引税額（百円未満切捨） */
    val netTax: Long,
    /** ⑩ 中間納付税額 */
    val interimNational: Long,
    /** ⑪ 納付税額 */
    val nationalPayable: Long,
    /** ⑫ 中間納付還付税額 */
    val nationalInterimRefund: Long,
    /** ⑮ 課税資産の譲渡等の対価の額 / ⑯ 資産の譲渡等の対価の額 */
    val taxableSalesForRatio: Long,
    val allSalesForRatio: Long,
    /** ⑱ 地方消費税の課税標準となる消費税額（差引税額） */
    val localBase: Long,
    /** ⑳ 譲渡割額 納税額 */
    val localTax: Long,
    /** ㉑ 中間納付譲渡割額 */
    val interimLocal: Long,
    /** ㉒ 納付譲渡割額 */
    val localPayable: Long,
    /** ㉓ 中間納付還付譲渡割額 */
    val localInterimRefund: Long,
    /** ㉖ 消費税及び地方消費税の合計（納付又は還付）税額。マイナスは還付 */
    val total: Long,
)

object ConsumptionTaxReturnCalculator {
    /**
     * 2割特例・3割特例の申告書の数字。
     * @param taxIncludedSales10 10% 課税売上の税込合計
     * @param taxIncludedSales8 8% 課税売上の税込合計
     * @param exemptSales 非課税売上（⑯ 資産の譲渡等の対価の額に足す）
     */
    fun special(
        method: ConsumptionTaxMethod,
        taxIncludedSales10: Long,
        taxIncludedSales8: Long,
        exemptSales: Long,
        inputs: ConsumptionTaxInputs,
    ): ConsumptionTaxReturnFigures {
        val ratio = method.payableRatioPercent
            ?: throw IllegalArgumentException("申告書の作成は2割特例・3割特例に対応しています")
        val sales10 = (taxIncludedSales10 * 100 / 110).coerceAtLeast(0)
        val sales8 = (taxIncludedSales8 * 100 / 108).coerceAtLeast(0)
        val base10 = sales10 / 1000 * 1000
        val base8 = sales8 / 1000 * 1000
        val tax10 = base10 * 78 / 1000
        val tax8 = base8 * 624 / 10000
        val tax = tax10 + tax8
        // 特別控除税額 = 消費税額 × (100 − 納付割合)%（税率ごと、円未満切捨）
        val deduction10 = tax10 * (100 - ratio) / 100
        val deduction8 = tax8 * (100 - ratio) / 100
        val deduction = deduction10 + deduction8
        val shortfall = (deduction - tax).coerceAtLeast(0)
        val net = ((tax - deduction).coerceAtLeast(0)) / 100 * 100
        val nationalPayable = ((net - inputs.interimNational).coerceAtLeast(0)) / 100 * 100
        val nationalInterimRefund = ((inputs.interimNational - net).coerceAtLeast(0)) / 100 * 100
        // 地方消費税（譲渡割）= 差引税額 × 22/78（百円未満切捨）
        val localTax = net * 22 / 78 / 100 * 100
        val localRefund = shortfall * 22 / 78
        val localPayable = ((localTax - inputs.interimLocal).coerceAtLeast(0)) / 100 * 100
        val localInterimRefund = ((inputs.interimLocal - localTax).coerceAtLeast(0)) / 100 * 100
        val total = (nationalPayable + localPayable) - (shortfall + nationalInterimRefund + localRefund + localInterimRefund)
        return ConsumptionTaxReturnFigures(
            method = method,
            sales8 = sales8, sales10 = sales10, salesTotal = sales8 + sales10,
            base8 = base8, base10 = base10, base = base8 + base10,
            tax8 = tax8, tax10 = tax10, tax = tax,
            deduction8 = deduction8, deduction10 = deduction10, deduction = deduction,
            shortfallRefund = shortfall,
            netTax = net,
            interimNational = inputs.interimNational,
            nationalPayable = nationalPayable,
            nationalInterimRefund = nationalInterimRefund,
            taxableSalesForRatio = sales8 + sales10,
            allSalesForRatio = sales8 + sales10 + exemptSales.coerceAtLeast(0),
            localBase = net,
            localTax = localTax,
            interimLocal = inputs.interimLocal,
            localPayable = localPayable,
            localInterimRefund = localInterimRefund,
            total = total,
        )
    }
}

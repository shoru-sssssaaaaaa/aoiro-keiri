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

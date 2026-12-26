package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
enum class DepreciationMethod { STRAIGHT_LINE, LUMP_SUM_3Y, SMALL_AMOUNT }

data class AssetForDepreciation(
    val cost: Long,
    val usefulLife: Int,
    val serviceStart: LocalDate,
    val method: DepreciationMethod,
    /** 事業割合 % */
    val businessRatio: Int = 100,
    val disposedOn: LocalDate? = null,
)

@Serializable
data class DepreciationForYear(
    val year: Int,
    val openingBookValue: Long,
    /** 本年分の償却費（按分前） */
    val depreciation: Long,
    /** 必要経費算入額（事業割合を掛けた後） */
    val deductible: Long,
    val closingBookValue: Long,
)

/** 少額減価償却資産の特例（措法28の2） */
object SmallAmountAsset {
    private val RAISED_FROM: LocalDate = LocalDate.of(2026, 4, 1)

    /** 対象になる取得価額の上限（この額未満）。使用開始日ではなく取得日で決まる（国税庁 No.2100 注3） */
    fun costLimit(acquiredOn: LocalDate): Long = if (acquiredOn.isBefore(RAISED_FROM)) 300_000 else 400_000
}

/**
 * 個人事業の減価償却（平成19年4月1日以後取得資産）。
 * - STRAIGHT_LINE: 定額法。償却率 = 1/耐用年数を小数第3位に切上げ、月割、備忘価額1円
 * - LUMP_SUM_3Y: 一括償却資産（20万円未満）を3年均等
 * - SMALL_AMOUNT: 少額減価償却資産の特例（上限は [SmallAmountAsset]）で使用開始年に全額
 */
object DepreciationCalculator {
    fun forYear(asset: AssetForDepreciation, year: Int): DepreciationForYear {
        if (year < asset.serviceStart.year) return DepreciationForYear(year, asset.cost, 0, 0, asset.cost)
        var bookValue = asset.cost
        for (y in asset.serviceStart.year until year) bookValue -= yearly(asset, y, bookValue)
        val dep = yearly(asset, year, bookValue)
        return DepreciationForYear(
            year = year,
            openingBookValue = bookValue,
            depreciation = dep,
            deductible = dep * asset.businessRatio / 100,
            closingBookValue = bookValue - dep,
        )
    }

    private fun yearly(asset: AssetForDepreciation, year: Int, bookValue: Long): Long {
        if (year < asset.serviceStart.year) return 0
        if (asset.disposedOn != null && year > asset.disposedOn.year) return 0
        return when (asset.method) {
            DepreciationMethod.SMALL_AMOUNT -> if (year == asset.serviceStart.year) bookValue else 0
            DepreciationMethod.LUMP_SUM_3Y -> when (year - asset.serviceStart.year) {
                0, 1 -> asset.cost / 3
                2 -> bookValue
                else -> 0
            }
            DepreciationMethod.STRAIGHT_LINE -> {
                val annual = ceilDiv(asset.cost * straightLineRate1000(asset.usefulLife), 1000)
                val amount = ceilDiv(annual * monthsInService(asset, year), 12)
                // 備忘価額 1 円を残す
                minOf(amount, bookValue - 1).coerceAtLeast(0)
            }
        }
    }

    /** 定額法の償却率（×1000）。国税庁の償却率表と一致（例: 4年=250, 7年=143, 15年=67） */
    fun straightLineRate1000(usefulLife: Int): Long = ceilDiv(1000, usefulLife.toLong())

    private fun monthsInService(asset: AssetForDepreciation, year: Int): Long {
        val startMonth = if (year == asset.serviceStart.year) asset.serviceStart.monthValue else 1
        val endMonth = if (asset.disposedOn != null && year == asset.disposedOn.year) asset.disposedOn.monthValue else 12
        return (endMonth - startMonth + 1).coerceAtLeast(0).toLong()
    }

    private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b
}

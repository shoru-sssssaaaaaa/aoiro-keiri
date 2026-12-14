package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

@Serializable
data class HouseholdAdjustment(
    val accountId: Int,
    val accountName: String,
    val total: Long,
    val businessRatio: Double,
    /** 事業主貸へ振り替える家事分 */
    val privatePortion: Long,
)

/** 家事按分: 経費科目の年間合計のうち事業割合以外を事業主貸へ振り替える（事業分は円未満切捨） */
object HouseholdAllocator {
    fun privatePortion(total: Long, businessRatioPercent: Double): Long {
        require(businessRatioPercent in 0.0..100.0) { "事業割合は 0〜100% で指定してください" }
        val business = Math.floor(total * businessRatioPercent / 100.0).toLong()
        return total - business
    }
}

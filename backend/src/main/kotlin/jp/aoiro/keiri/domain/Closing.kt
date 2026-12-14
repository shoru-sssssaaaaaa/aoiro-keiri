package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable

/** 青色申告特別控除額: 上限額と控除前所得の小さい方（所得が0以下なら0） */
object BlueDeduction {
    val allowedMaximums = listOf(750_000L, 650_000L, 550_000L, 100_000L)

    fun amount(incomeBeforeDeduction: Long, maximum: Long): Long {
        require(maximum in allowedMaximums) { "青色申告特別控除の上限は ${allowedMaximums.joinToString("・")} 円のいずれかです" }
        return incomeBeforeDeduction.coerceIn(0, maximum)
    }
}

data class ClosingBalance(val accountId: Int, val code: String, val category: String, val balance: Long)

@Serializable
data class OpeningBalance(val accountId: Int, val amount: Long)

/**
 * 翌年の期首残高（個人事業の繰越）。
 * - 資産・負債は前年末残高をそのまま引き継ぐ（事業主貸・事業主借は 0 に戻す）
 * - 元入金 = 期首の資産合計 − 負債合計（= 前年元入金 + 控除前所得 + 事業主借 − 事業主貸）
 */
object OpeningCarryForward {
    const val OWNER_DRAW_CODE = "190"
    const val OWNER_CONTRIBUTION_CODE = "290"
    const val CAPITAL_CODE = "301"

    fun fromClosing(closing: List<ClosingBalance>): List<OpeningBalance> = closing
        .filter { it.category == "ASSET" || it.category == "LIABILITY" }
        .filter { it.code != OWNER_DRAW_CODE && it.code != OWNER_CONTRIBUTION_CODE }
        .filter { it.balance != 0L }
        .map { OpeningBalance(it.accountId, it.balance) }

    /** 期首残高から元入金を求める */
    fun capital(balances: List<OpeningBalance>, categoryOf: (Int) -> String): Long =
        balances.sumOf { if (categoryOf(it.accountId) == "ASSET") it.amount else -it.amount }
}

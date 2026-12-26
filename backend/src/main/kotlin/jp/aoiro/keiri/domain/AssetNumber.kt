package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.text.Normalizer

/** 仕訳の登録と一緒に資産管理番号を付けるときの指定 */
@Serializable
data class EquipmentIssue(
    /** 同じ物をいくつ買ったか。1つずつ番号を付ける */
    val quantity: Int = 1,
    /** 自分で決めた番号。空なら自動で付ける（1つのときだけ指定できる） */
    val assetNo: String? = null,
)

/** 資産管理番号。自動の番号は A-0001 からの連番（テープに書きやすい短い形） */
object AssetNumber {
    const val MAX_QUANTITY = 50
    private const val MAX_LENGTH = 30
    private val auto = Regex("^A-([0-9]+)$")
    // 日本語入力で「-」のつもりで入る記号。長音はカタカナに続くときはそのまま（「モニター1」など）
    private val hyphens = Regex("[\u2010-\u2015\u2212]|(?<![\u3040-\u30ff])\u30fc")

    /** 全角・小文字のちがいで同じ番号が2つできないようにそろえる */
    fun normalize(value: String): String {
        val v = Normalizer.normalize(value, Normalizer.Form.NFKC).replace(hyphens, "-").trim().uppercase()
        require(v.isNotEmpty()) { "資産管理番号を入力してください" }
        require(v.length <= MAX_LENGTH) { "資産管理番号は${MAX_LENGTH}文字までにしてください" }
        return v
    }

    /** いちばん大きい自動の番号の次から count 個。途中の欠番は埋めない */
    fun next(existing: Collection<String>, count: Int = 1): List<String> {
        val last = existing.mapNotNull { auto.matchEntire(it)?.groupValues?.get(1)?.toBigInteger() }.maxOrNull() ?: BigInteger.ZERO
        return (1..count).map { "A-" + (last + it.toBigInteger()).toString().padStart(4, '0') }
    }

    /** 合計額を個数で分ける。割り切れない分は先頭から1円ずつ */
    fun splitCost(total: Long, count: Int): List<Long> =
        (0 until count).map { total / count + if (it < total % count) 1 else 0 }
}

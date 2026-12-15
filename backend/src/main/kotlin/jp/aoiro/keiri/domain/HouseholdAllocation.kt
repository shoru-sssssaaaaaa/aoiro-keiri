package jp.aoiro.keiri.domain

import kotlinx.serialization.Serializable
import java.text.Normalizer

@Serializable
data class HouseholdAdjustment(
    val ruleId: Int,
    val ruleName: String,
    val accountId: Int,
    val accountName: String,
    /** ルールに当てはまった明細の年間合計 */
    val total: Long,
    val businessRatio: Double,
    /** 事業主貸へ振り替える家事分 */
    val privatePortion: Long,
)

/** 按分の判定に使うルール（keyword が null なら科目全体） */
data class AllocationRule(val id: Int, val name: String, val accountId: Int, val keyword: String?, val businessRatio: Double)

/** 経費の明細1行。amount は借方をプラス、貸方（返金など）をマイナスにした額 */
data class ExpenseLine(val accountId: Int, val amount: Long, val text: String)

/** 家事按分: 経費の年間合計のうち事業割合以外を事業主貸へ振り替える（事業分は円未満切捨） */
object HouseholdAllocator {
    fun privatePortion(total: Long, businessRatioPercent: Double): Long {
        require(businessRatioPercent in 0.0..100.0) { "事業割合は 0〜100% で指定してください" }
        val business = Math.floor(total * businessRatioPercent / 100.0).toLong()
        return total - business
    }

    /** 全角・半角や大文字・小文字の違いを無視して比べる */
    fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().replace(Regex("\\s+"), "")

    /**
     * 明細ごとに当てはまるルールを1つ選ぶ。
     * 同じ科目のキーワード付きルールのうち、取引先・摘要・メモに含まれる最も長いキーワードを優先し、
     * どれにも当たらなければ科目全体のルールを使う。どのルールにも当たらない明細は按分しない。
     */
    fun matchRule(line: ExpenseLine, rules: List<AllocationRule>): AllocationRule? {
        val own = rules.filter { it.accountId == line.accountId }
        val text = normalize(line.text)
        return own.filter { it.keyword != null && normalize(it.keyword).let { k -> k.isNotEmpty() && text.contains(k) } }
            .maxByOrNull { normalize(it.keyword!!).length }
            ?: own.firstOrNull { it.keyword == null }
    }

    /** ルールごとの合計と家事分。家事分が出ないルールも返す（画面で「対象の支払いがない」と分かるように） */
    fun allocate(rules: List<AllocationRule>, lines: List<ExpenseLine>, accountName: (Int) -> String): List<HouseholdAdjustment> {
        val totals = mutableMapOf<Int, Long>()
        for (line in lines) {
            val rule = matchRule(line, rules) ?: continue
            totals[rule.id] = (totals[rule.id] ?: 0L) + line.amount
        }
        return rules.map { rule ->
            val total = totals[rule.id] ?: 0L
            HouseholdAdjustment(
                ruleId = rule.id,
                ruleName = rule.name,
                accountId = rule.accountId,
                accountName = accountName(rule.accountId),
                total = total,
                businessRatio = rule.businessRatio,
                privatePortion = if (total > 0) privatePortion(total, rule.businessRatio) else 0,
            )
        }
    }
}

/**
 * 地代家賃の内訳（支払先ごとの必要経費算入額）。
 * 実際に記帳した家事分（householdCredit）を、各支払先の明細に当てはまるルールの家事割合で重み付けして配る。
 * こうすると「家賃 30%・管理費 50%」のように割合が違っても支払先ごとの経費が正しくなり、
 * 合計は損益計算書の地代家賃と一致する（端数は最後の支払先で調整）。
 */
object RentBreakdown {
    data class Row(val partner: String, val total: Long, val deductible: Long)

    fun distribute(lines: List<Pair<String, ExpenseLine>>, rules: List<AllocationRule>, householdCredit: Long): List<Row> {
        val partners = lines.map { it.first }.distinct().sorted()
        val totals = partners.associateWith { p -> lines.filter { it.first == p }.sumOf { it.second.amount } }
        val active = partners.filter { totals.getValue(it) != 0L }
        if (active.isEmpty()) return emptyList()
        // 家事分の重み: 明細ごとに（100 − 事業割合）%
        val weights = active.associateWith { p ->
            lines.filter { it.first == p }.sumOf { (_, line) ->
                val ratio = HouseholdAllocator.matchRule(line, rules)?.businessRatio ?: 100.0
                line.amount * (100.0 - ratio) / 100.0
            }.coerceAtLeast(0.0)
        }
        val weightSum = weights.values.sum()
        val grand = active.sumOf { totals.getValue(it) }
        var allocated = 0L
        return active.mapIndexed { i, p ->
            val private = when {
                i == active.lastIndex -> householdCredit - allocated
                weightSum > 0 -> Math.round(householdCredit * weights.getValue(p) / weightSum)
                // ルールを消したあとなど重みが取れないときは、支払額の比で配る
                grand != 0L -> householdCredit * totals.getValue(p) / grand
                else -> 0
            }
            allocated += private
            Row(p, totals.getValue(p), totals.getValue(p) - private)
        }
    }
}

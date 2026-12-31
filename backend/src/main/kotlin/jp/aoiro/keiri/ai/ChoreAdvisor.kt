package jp.aoiro.keiri.ai

import com.anthropic.models.beta.messages.BetaContentBlockParam
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 面倒な作業の減らし方の案。needsApproval は、お金や契約など、頼んだ人の OK がいるもの */
@Serializable
data class ChoreProposal(
    val title: String,
    val benefit: String,
    val steps: List<String> = emptyList(),
    val needsApproval: Boolean = false,
)

interface ChoreAdvisor {
    /** 書かれた作業を減らす案を、効き目の大きい順に返す。seen は前に出した案の名前。内容が足りないときは IllegalArgumentException */
    fun propose(chore: String, seen: List<String>): List<ChoreProposal>
}

@Serializable
data class RawChoreProposal(
    val title: String? = null,
    val benefit: String? = null,
    val steps: List<String> = emptyList(),
    val needs_approval: Boolean = false,
)

@Serializable
data class RawChoreAdvice(val proposals: List<RawChoreProposal> = emptyList(), val question: String? = null)

object ChoreAdviceNormalizer {
    private const val MAX_PROPOSALS = 3
    private const val MAX_STEPS = 4

    fun normalize(raw: RawChoreAdvice): List<ChoreProposal> {
        val proposals = raw.proposals.mapNotNull { p ->
            val title = p.title.clean(60) ?: return@mapNotNull null
            val benefit = p.benefit.clean(120) ?: return@mapNotNull null
            ChoreProposal(title, benefit, p.steps.mapNotNull { it.clean(200) }.take(MAX_STEPS), p.needs_approval)
        }.distinctBy { it.title }.take(MAX_PROPOSALS)
        if (proposals.isNotEmpty()) return proposals
        val question = raw.question.clean(200) ?: throw AiFailedException("AIから案が返ってきませんでした。もう一度お試しください")
        throw IllegalArgumentException(question)
    }

    private fun String?.clean(max: Int): String? = this?.trim()?.replace(Regex("\\s+"), " ")?.ifEmpty { null }?.take(max)
}

/** Claude API で、面倒な作業の減らし方を考える */
class ClaudeChoreAdvisor(private val claude: ClaudeStructured) : ChoreAdvisor {
    private val json = Json { ignoreUnknownKeys = true }

    override fun propose(chore: String, seen: List<String>): List<ChoreProposal> {
        val message = "面倒だった作業:\n$chore" +
            if (seen.isEmpty()) "" else "\n\n次の案は前に出したので、これらとは違うやり方だけを出してください:\n" + seen.joinToString("\n") { "- $it" }
        val text = claude.call(SYSTEM_PROMPT, listOf(BetaContentBlockParam.ofText(message)), schema(), "減らし方を考えること")
        val raw = try {
            json.decodeFromString<RawChoreAdvice>(text)
        } catch (e: Exception) {
            throw AiFailedException("AIの応答を読み取れませんでした", e)
        }
        return ChoreAdviceNormalizer.normalize(raw)
    }

    private fun schema() = ClaudeStructured.schema(
        linkedMapOf(
            "proposals" to mapOf(
                "type" to "array",
                "description" to "減らし方の案を2つか3つ。効き目が大きく、始めるのが簡単なものから順に。作業の内容が分からず案を出せないときだけ空配列",
                "items" to ClaudeStructured.objectSchema(
                    linkedMapOf(
                        "title" to mapOf("type" to "string", "description" to "方法を20字以内で、「〜する」の形で（例: 定期便に切り替える）"),
                        "benefit" to mapOf("type" to "string", "description" to "何をしなくてよくなるかを40字以内の1文で（例: 毎月注文しなくてよくなります）"),
                        "steps" to mapOf(
                            "type" to "array",
                            "description" to "切り替えるために最初に1回だけやること。1〜4個。それぞれ50字以内",
                            "items" to mapOf("type" to "string"),
                        ),
                        "needs_approval" to mapOf(
                            "type" to "boolean",
                            "description" to "新しい支払いや契約、アカウントの共有、取引先への連絡、仕事の範囲の変更など、始める前に頼んだ人の OK がいるなら true",
                        ),
                    ),
                ),
            ),
            "question" to ClaudeStructured.nullable("string", "案を出せないときだけ、何を書き足せばよいかを1文で。案を出したら null"),
        ),
    )

    companion object {
        private const val SYSTEM_PROMPT =
            "あなたは、小さな事業の事務を1人で手伝っている人の相談相手です。" +
                "その人の仕事は、レシートの登録、毎月の請求書の下書き、備品の買い物、期限のある用事を事業主に知らせることです。" +
                "報酬は毎月決まった額なので、作業が減った分は自由な時間になります。渡された「面倒だった作業」を減らす方法を考えてください。\n" +
                "- まず、その作業をなくせないかを考えます。次に、回数を減らす、まとめる、自動にする、の順に考えます。\n" +
                "- 事業主やほかの人に作業を移すだけの案や、がんばって早くやるという案は出しません。\n" +
                "- この人が今日から1人で始められる方法を、少なくとも1つ入れます。\n" +
                "- 経理の言葉やITの言葉を知らない人にも分かる、やさしい言葉で書きます。\n" +
                "- 確かでない値段・割引・サービスの機能は書きません。実際にあるか分からないときは「〜があるか確かめる」と書きます。\n" +
                "- 領収書や帳簿の保存など、法律で必要なことをやめる案は出しません。\n" +
                "使っている経理アプリでできること: レシートを撮って送ると品名と金額が自動で入る。何枚も続けて撮れる。まとめてOKで登録できる。" +
                "前の月と同じ請求書の下書きが毎月自動で出る。買う物は、リンクとメモをつけて一覧に入れておける。期限のある用事は30日前に出る。" +
                "毎月の支払いの登録もれを知らせる。ここにない機能を、あるように書かないでください。"
    }
}

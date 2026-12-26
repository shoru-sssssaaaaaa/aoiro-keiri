package jp.aoiro.keiri.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
enum class ChatRole {
    @SerialName("user") USER,
    @SerialName("assistant") ASSISTANT,
}

@Serializable
data class ChatMessage(val role: ChatRole, val text: String)

/** screen は今開いている画面の名前（「この画面」と聞かれたときのため） */
@Serializable
data class ChatRequest(val messages: List<ChatMessage>, val screen: String? = null)

@Serializable
data class WebRef(val url: String, val title: String)

/** 画面に1行ずつ送る途中経過 */
@Serializable
sealed interface ChatEvent {
    /** 何をしているか */
    @Serializable @SerialName("status")
    data class Status(val text: String) : ChatEvent

    /** 答えの続き */
    @Serializable @SerialName("delta")
    data class Delta(val text: String) : ChatEvent

    /** ここまでの文は答えではなかったので消す（調べる前の前置きなど） */
    @Serializable @SerialName("clear")
    data object Clear : ChatEvent

    /** 完成した答え（Markdown）と、もとにした情報 */
    @Serializable @SerialName("done")
    data class Done(val text: String, val manual: List<ManualRef>, val web: List<WebRef>) : ChatEvent

    @Serializable @SerialName("error")
    data class Failed(val message: String) : ChatEvent

    /** 待っている間に接続が切れないように送る */
    @Serializable @SerialName("ping")
    data object Ping : ChatEvent
}

interface ChatAssistant {
    /** 答えができるまでブロックする。emit が例外を投げたら（画面が閉じられた）そこで止める */
    fun answer(request: ChatRequest, today: LocalDate, emit: (ChatEvent) -> Unit)
}

object ChatLimits {
    const val MAX_QUESTION = 2000
    const val MAX_ANSWER = 20_000
    const val MAX_SCREEN = 40
    /** AI に渡す会話の長さ。古いやりとりから落とす */
    const val MAX_MESSAGES = 21
    const val MAX_TOTAL = 30_000

    /** 形を確かめ、長い会話は新しいほうだけを残す（必ず質問で始まり質問で終わる） */
    fun check(request: ChatRequest): ChatRequest {
        val all = request.messages
        require(all.isNotEmpty() && all.last().role == ChatRole.USER) { "質問がありません" }
        require(all.all { it.text.isNotBlank() }) { "質問を入力してください" }
        require(all.all { it.role == ChatRole.ASSISTANT || it.text.length <= MAX_QUESTION }) { "質問は${MAX_QUESTION}文字までにしてください" }
        require(all.zipWithNext().all { (a, b) -> a.role != b.role }) { "会話の形式が正しくありません" }
        require((request.screen?.length ?: 0) <= MAX_SCREEN) { "画面の名前が長すぎます" }
        var total = 0
        // 前の答えが長いときは、質問を断らずに、答えの後ろを省いて渡す
        val recent = all.map { if (it.text.length > MAX_ANSWER) it.copy(text = it.text.take(MAX_ANSWER) + "…（以下略）") else it }
            .takeLast(MAX_MESSAGES).takeLastWhile { total += it.text.length; total <= MAX_TOTAL }
        return request.copy(messages = recent.dropWhile { it.role != ChatRole.USER })
    }
}

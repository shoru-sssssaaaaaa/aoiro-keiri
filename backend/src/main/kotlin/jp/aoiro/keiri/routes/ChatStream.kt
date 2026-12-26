package jp.aoiro.keiri.routes

import io.ktor.http.ContentType
import io.ktor.server.application.log
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.application
import io.ktor.utils.io.writeStringUtf8
import jp.aoiro.keiri.ai.AiFailedException
import jp.aoiro.keiri.ai.ChatAssistant
import jp.aoiro.keiri.ai.ChatEvent
import jp.aoiro.keiri.ai.ChatRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.getOrElse
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

// nginx は60秒なにも届かないと切るので、それより短くする
private const val PING_MILLIS = 15_000L

internal suspend fun RoutingContext.respondChat(request: ChatRequest, assistant: ChatAssistant) = try {
    streamChat(request, assistant)
} catch (e: IOException) {
    // 「止める」や画面を閉じて接続が切れた。もう返す先がない
    call.application.log.info("AI chat was stopped by the client")
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun RoutingContext.streamChat(request: ChatRequest, assistant: ChatAssistant) {
    val log = call.application.log
    // nginx にためさせず、届いた分からすぐ画面に出す
    call.response.header("X-Accel-Buffering", "no")
    call.response.header("Cache-Control", "no-store")
    call.respondBytesWriter(ContentType.parse("application/x-ndjson")) {
        val out = this
        val events = Channel<ChatEvent>(Channel.UNLIMITED)
        coroutineScope {
            launch(Dispatchers.IO) {
                // 画面が閉じられて events が止まったら、AI の応答の受信もやめる
                val emit = { e: ChatEvent -> events.trySend(e).getOrElse { throw CancellationException("画面が閉じられました") } }
                try {
                    assistant.answer(request, LocalDate.now(ZoneId.of("Asia/Tokyo")), emit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AiFailedException) {
                    log.warn("AI chat failed: ${e.message}", e.cause)
                    events.trySend(ChatEvent.Failed(e.message!!))
                } catch (e: Exception) {
                    log.error("AI chat failed", e)
                    events.trySend(ChatEvent.Failed("サーバーエラーが発生しました"))
                } finally {
                    events.close()
                }
            }
            try {
                while (true) {
                    // withTimeoutOrNull だと、時間切れと同時に届いたものを落とすことがある
                    val event = select<ChatEvent?> {
                        events.onReceiveCatching { it.getOrNull() }
                        onTimeout(PING_MILLIS) { ChatEvent.Ping }
                    } ?: break
                    out.writeStringUtf8(Json.encodeToString(ChatEvent.serializer(), event) + "\n")
                    out.flush()
                }
            } finally {
                events.cancel()
            }
        }
    }
}

package jp.aoiro.keiri.ai

import jp.aoiro.keiri.db.Database
import jp.aoiro.keiri.db.FileStorage
import jp.aoiro.keiri.db.query
import jp.aoiro.keiri.db.update
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 受信箱のレシートを裏で AI に読ませる。撮った人が画面を閉じても読み取りは続く。
 * 読み取り待ち（PENDING）を1件ずつ取り出し、結果を保存して確認待ち（READY）にする。
 */
class InboxWorker(
    private val db: Database,
    private val storage: FileStorage,
    private val analyzer: ReceiptAnalyzer,
    private val accounts: () -> List<AccountChoice>,
    private val parallelism: Int = 3,
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(InboxWorker::class.java)
    private val json = Json { encodeDefaults = true }
    private val counter = AtomicInteger()
    private val executor: ScheduledExecutorService = Executors.newScheduledThreadPool(parallelism) { r ->
        Thread(r, "inbox-worker-${counter.incrementAndGet()}").apply { isDaemon = true }
    }

    /** 起動時: 前回の途中で止まった読み取りをやり直す。取りこぼしに備えて1分ごとにも見る */
    fun start() {
        db.tx { update("update receipt_inbox set status = 'PENDING' where status = 'ANALYZING'") }
        executor.scheduleWithFixedDelay({ sweep(); drain() }, 0, 60, TimeUnit.SECONDS)
    }

    /** 結果を書けずに「読み取り中」のまま残ったものを、もう一度読み取る（3回目で失敗にする） */
    private fun sweep() {
        try {
            db.tx {
                update(
                    """update receipt_inbox
                       set status = case when attempts >= $MAX_ATTEMPTS then 'FAILED' else 'PENDING' end,
                           error = case when attempts >= $MAX_ATTEMPTS then '読み取れませんでした' else error end,
                           updated_at = now()
                       where status = 'ANALYZING' and updated_at < now() - interval '$STALE_MINUTES minutes'""",
                )
            }
        } catch (e: Exception) {
            log.error("受信箱の見直しに失敗", e)
        }
    }

    /** 新しいレシートが届いたら呼ぶ */
    fun wake() {
        repeat(parallelism) { executor.execute { drain() } }
    }

    private fun drain() {
        try {
            while (true) {
                val job = claim() ?: return
                process(job)
            }
        } catch (e: Exception) {
            log.error("受信箱の読み取りで予期しないエラー", e)
        }
    }

    private class Job(val id: Long, val storageKey: String, val contentType: String, val aiImage: ByteArray?, val aiImageType: String?)

    private fun claim(): Job? = db.tx {
        query(
            """update receipt_inbox i set status = 'ANALYZING', attempts = attempts + 1, updated_at = now()
               from receipts r
               where i.id = (select p.id from receipt_inbox p join receipts pr on pr.id = p.receipt_id
                             where p.status = 'PENDING' and pr.deleted_at is null order by p.id limit 1 for update of p skip locked)
                 and r.id = i.receipt_id
               returning i.id, r.storage_key, r.content_type, i.ai_image, i.ai_image_type""",
        ) { Job(it.getLong(1), it.getString(2), it.getString(3), it.getBytes(4), it.getString(5)) }.singleOrNull()
    }

    private fun process(job: Job) {
        val result = runCatching {
            val (bytes, type) = when {
                job.aiImage != null && job.aiImageType != null -> job.aiImage to job.aiImageType
                else -> (storage.get(job.storageKey) ?: throw IllegalStateException("証憑のファイルがありません")) to job.contentType
            }
            if (type != "application/pdf" && (bytes.size + 2L) / 3 * 4 > MAX_AI_IMAGE_BYTES) {
                throw IllegalArgumentException("画像が大きすぎてAIで読み取れません。内容を手で入力してください")
            }
            if (type != "application/pdf" && type !in ClaudeStructured.IMAGE_TYPES) {
                throw IllegalArgumentException("この形式はAIで読み取れません。内容を手で入力してください")
            }
            analyzer.analyze(bytes, type, accounts(), LocalDate.now(ZoneId.of("Asia/Tokyo")))
        }
        // 停止（デプロイ・再起動）で中断したときは何も書かない。起動時に読み取り待ちへ戻る
        if (result.exceptionOrNull()?.let(::interrupted) == true || Thread.currentThread().isInterrupted) return
        result.fold(
            onSuccess = { suggestion ->
                db.tx {
                    update(
                        """update receipt_inbox set status = 'READY', suggestion = ?::jsonb, error = null, ai_image = null, updated_at = now()
                           where id = ? and status = 'ANALYZING'""",
                        json.encodeToString(ReceiptSuggestion.serializer(), suggestion), job.id,
                    )
                }
            },
            onFailure = { e ->
                val message = when (e) {
                    is IllegalArgumentException, is AiFailedException -> e.message ?: "読み取れませんでした"
                    else -> "読み取れませんでした"
                }
                if (e !is IllegalArgumentException) log.warn("受信箱 {} の読み取りに失敗: {}", job.id, e.message, e)
                // 読み取りに失敗しても、内容を手で入れれば登録できる。縮小画像は「もう一度読み取る」のために残す
                db.tx {
                    update(
                        "update receipt_inbox set status = 'FAILED', error = ?, updated_at = now() where id = ? and status = 'ANALYZING'",
                        message, job.id,
                    )
                }
            },
        )
    }

    private fun interrupted(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any { it is InterruptedException || it is java.io.InterruptedIOException }

    override fun close() {
        executor.shutdownNow()
    }

    companion object {
        /** Claude API の画像1枚あたりの上限（Base64 にした後） */
        const val MAX_AI_IMAGE_BYTES = 5 * 1024 * 1024
        private const val MAX_ATTEMPTS = 3
        private const val STALE_MINUTES = 10
    }
}

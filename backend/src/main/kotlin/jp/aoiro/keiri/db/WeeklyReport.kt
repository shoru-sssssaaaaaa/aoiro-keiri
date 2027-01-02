package jp.aoiro.keiri.db

import kotlinx.serialization.Serializable

/** この7日間の結果。かかった時間や、いつ作業したかは入れない */
@Serializable
data class WeeklyReport(
    /** 仕訳にしたレシートの数 */
    val receiptsDone: Int,
    /** 確認待ちのレシートの数 */
    val receiptsWaiting: Int,
    /** 買い終わった物の名前 */
    val bought: List<String>,
    /** まだ買っていない物の名前 */
    val toBuy: List<String>,
    /** 30日以内か過ぎた期限のうち、済ませていないもの */
    val deadlines: List<Errand>,
)

class WeeklyReportRepository(private val db: Database, private val errands: ErrandRepository, private val companyId: Int) {
    fun report(): WeeklyReport {
        val (done, waiting) = db.read {
            query(
                """select count(*) filter (where status = 'DONE' and updated_at > now() - interval '7 days'),
                          count(*) filter (where status in ('PENDING', 'ANALYZING', 'READY', 'FAILED'))
                   from receipt_inbox i where company_id = ?
                     and not exists (select 1 from receipts r where r.id = i.receipt_id and r.deleted_at is not null)""",
                companyId,
            ) { it.getInt(1) to it.getInt(2) }.single()
        }
        return WeeklyReport(done, waiting, errands.recentlyBought(), errands.open().filter { it.kind == "BUY" }.map { it.title }, errands.unsettledDeadlines())
    }
}

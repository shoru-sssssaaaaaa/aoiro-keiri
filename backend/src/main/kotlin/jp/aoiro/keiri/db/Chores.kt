package jp.aoiro.keiri.db

import jp.aoiro.keiri.ai.ChoreProposal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp

/** 面倒だった作業。proposals が null なら案はまだない。chosen は選んだ案の番号（0から）。thinking は AI が考えている間 true */
@Serializable
data class Chore(
    val id: Long,
    val body: String,
    val proposals: List<ChoreProposal>?,
    val chosen: Int?,
    val doneAt: String?,
    val thinking: Boolean,
    /** OK がいる方法に、頼んだ人が OK と答えた */
    val approved: Boolean,
    /** 案が出なかった理由 */
    val error: String?,
)

@Serializable
data class ChoreInput(val body: String)

/** title は選ぶ案の名前。null なら選ぶ前に戻す（番号だと、案を出し直した後に別の案を選んでしまう） */
@Serializable
data class ChoreChoice(val title: String? = null)

/** title は聞かれている方法の名前。答える前に別の方法に替わっていたら受け付けない */
@Serializable
data class ChoreAnswer(val title: String, val ok: Boolean)

@Serializable
data class MonthlyReward(val amount: Int? = null)

class ChoreRepository(private val db: Database, private val companyId: Int) {
    /** 新しい順 */
    fun list(): List<Chore> = db.read { query("$SELECT where company_id = ? order by id desc", companyId, map = ::map) }

    fun create(input: ChoreInput, userId: Int): Chore = db.tx {
        load(insertReturningId("insert into chores (company_id, body, created_by) values (?, ?, ?)", companyId, input.checked(), userId))
    }

    /** 書き直す。前の文に合わせた案は消える */
    fun rewrite(id: Long, input: ChoreInput): Chore = db.tx {
        val body = input.checked()
        lock(id).requireOpen()
        update("update chores set body = ?, proposals = null, asked_at = null, error = null where id = ?", body, id)
        load(id)
    }

    private fun ChoreInput.checked(): String {
        val text = body.trim()
        require(text.isNotEmpty()) { "面倒だったことを書いてください" }
        require(text.length <= 500) { "長すぎます（500文字まで）" }
        return text
    }

    private fun Chore.requireOpen() {
        if (chosen != null) throw ConflictException("もう方法を選んであります")
        if (thinking) throw ConflictException("AIが考えています。少し待ってください")
    }

    /** AI に聞き始める印を付ける。二重に聞かない。返した日時は、答えを保存するときに渡す */
    fun startAsking(id: Long): Pair<Chore, Timestamp> = db.tx {
        val current = lock(id)
        current.requireOpen()
        if (current.proposals.orEmpty().size >= MAX_PROPOSALS) throw ConflictException("案はこれ以上出せません。書き直すと、新しい案を出せます")
        update("update chores set asked_at = now(), error = null where id = ?", id)
        load(id) to query("select asked_at from chores where id = ?", id) { it.getTimestamp(1) }.single()
    }

    fun failAsking(id: Long, askedAt: Timestamp, message: String) = db.tx {
        update("update chores set asked_at = null, error = ? where id = ? and company_id = ? and asked_at = ?", message, id, companyId, askedAt)
        Unit
    }

    /** 新しい案を前に足す。考えている間にほかの画面で方法が選ばれていたら足さない（選んだ番号がずれるため） */
    fun saveProposals(id: Long, askedAt: Timestamp, proposals: List<ChoreProposal>) = db.tx {
        val current = lock(id)
        // 遅すぎて聞き直されたときの古い答えは捨てる
        if (query("select 1 from chores where id = ? and asked_at = ?", id, askedAt) { true }.isEmpty()) return@tx
        val all = if (current.chosen != null) current.proposals.orEmpty() else (proposals + current.proposals.orEmpty()).distinctBy { it.title }
        update("update chores set proposals = ?::jsonb, asked_at = null, error = null where id = ?", Json.encodeToString(all), id)
        Unit
    }

    /** byAdmin なら本人が決める人なので、OK は聞かない */
    fun choose(id: Long, title: String?, byAdmin: Boolean): Chore = db.tx {
        val current = lock(id)
        if (current.doneAt != null) throw ConflictException("もう切り替え終わっています")
        val index = title?.let { t ->
            current.proposals.orEmpty().indexOfFirst { it.title == t }.takeIf { it >= 0 }
                ?: throw ConflictException("その案は、書き直されてなくなりました")
        }
        if (index != null && current.chosen != null && current.chosen != index) throw ConflictException("ほかの方法がもう選んであります")
        update(
            "update chores set chosen = ?, error = null, approved_at = case when ? then coalesce(approved_at, now()) when chosen is not distinct from ? then approved_at end where id = ?",
            index, index != null && byAdmin, index, id,
        )
        load(id)
    }

    /** 頼んだ人の答え。見送りなら、選ぶ前に戻して理由を出す */
    fun answer(id: Long, answer: ChoreAnswer): Chore = db.tx {
        val current = lock(id)
        if (current.chosenProposal()?.title != answer.title) throw ConflictException("ほかの方法に替わっています。画面を開き直してください")
        if (current.doneAt != null) throw ConflictException("もう切り替え終わっています")
        if (answer.ok) update("update chores set approved_at = now() where id = ?", id)
        else update("update chores set chosen = null, approved_at = null, error = ? where id = ?", "「${answer.title}」は、今回は見送ることになりました。ほかの案を選んでください", id)
        load(id)
    }

    private fun Chore.chosenProposal() = chosen?.let { proposals?.getOrNull(it) }

    fun done(id: Long): Chore = db.tx {
        val current = lock(id)
        if (current.chosen == null) throw ConflictException("先に方法を選んでください")
        if (current.doneAt != null) throw ConflictException("もう切り替え終わっています")
        if (current.chosenProposal()?.needsApproval == true && !current.approved) throw ConflictException("頼んだ人の返事を待っています")
        update("update chores set done_at = now() where id = ?", id)
        load(id)
    }

    fun reopen(id: Long): Chore = db.tx {
        lock(id)
        update("update chores set done_at = null where id = ?", id)
        load(id)
    }

    fun delete(id: Long) = db.tx {
        lock(id)
        update("delete from chores where id = ?", id)
        Unit
    }

    fun reward(): MonthlyReward = db.read {
        MonthlyReward(query("select monthly_reward from companies where id = ?", companyId) { rs -> rs.getInt(1).takeUnless { rs.wasNull() } }.single())
    }

    fun saveReward(input: MonthlyReward): MonthlyReward {
        require(input.amount == null || input.amount in 1..99_999_999) { "金額は1円以上で入れてください" }
        db.tx { update("update companies set monthly_reward = ? where id = ?", input.amount, companyId) }
        return reward()
    }

    private fun Connection.lock(id: Long): Chore = query("$SELECT_ONE for update", id, companyId, map = ::map).singleOrNull() ?: throw notFound()

    private fun Connection.load(id: Long): Chore = query(SELECT_ONE, id, companyId, map = ::map).single()

    private fun map(rs: ResultSet) = Chore(
        id = rs.getLong("id"),
        body = rs.getString("body"),
        proposals = rs.getString("proposals")?.let { Json.decodeFromString(it) },
        chosen = rs.getInt("chosen").takeUnless { rs.wasNull() },
        doneAt = rs.getTimestamp("done_at")?.toInstant()?.toString(),
        thinking = rs.getBoolean("thinking"),
        approved = rs.getTimestamp("approved_at") != null,
        error = rs.getString("error"),
    )

    private companion object {
        const val MAX_PROPOSALS = 9
        const val SELECT = "select *, coalesce(asked_at > now() - interval '10 minutes', false) as thinking from chores"
        const val SELECT_ONE = "$SELECT where id = ? and company_id = ?"
        fun notFound() = NotFoundException("見つかりません（消されたかもしれません）")
    }
}

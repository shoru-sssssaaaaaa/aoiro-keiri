package jp.aoiro.keiri.db

import jp.aoiro.keiri.ai.ChoreProposal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.ResultSet

/** 面倒だった作業。proposals が null なら案はまだない。chosen は選んだ案の番号（0から） */
@Serializable
data class Chore(
    val id: Long,
    val body: String,
    val proposals: List<ChoreProposal>?,
    val chosen: Int?,
    val doneAt: String?,
)

@Serializable
data class ChoreInput(val body: String)

/** title は選ぶ案の名前。null なら選ぶ前に戻す（番号だと、案を出し直した後に別の案を選んでしまう） */
@Serializable
data class ChoreChoice(val title: String? = null)

@Serializable
data class MonthlyReward(val amount: Int? = null)

class ChoreRepository(private val db: Database, private val companyId: Int) {
    /** 新しい順 */
    fun list(): List<Chore> = db.read { query("select * from chores where company_id = ? order by id desc", companyId, map = ::map) }

    fun get(id: Long): Chore = db.read { query(SELECT_ONE, id, companyId, map = ::map).singleOrNull() } ?: throw notFound()

    fun create(input: ChoreInput, userId: Int): Chore = db.tx {
        val body = input.body.trim()
        require(body.isNotEmpty()) { "面倒だったことを書いてください" }
        require(body.length <= 500) { "長すぎます（500文字まで）" }
        load(insertReturningId("insert into chores (company_id, body, created_by) values (?, ?, ?)", companyId, body, userId))
    }

    /** AI が考えている間にほかの画面で方法が選ばれていたら、その案を消さない */
    fun saveProposals(id: Long, proposals: List<ChoreProposal>): Chore = db.tx {
        if (lock(id).chosen != null) throw ConflictException("もう方法を選んであります")
        update("update chores set proposals = ?::jsonb where id = ?", Json.encodeToString(proposals), id)
        load(id)
    }

    fun choose(id: Long, title: String?): Chore = db.tx {
        val current = lock(id)
        if (current.doneAt != null) throw ConflictException("もう切り替え終わっています")
        val index = title?.let { t ->
            current.proposals.orEmpty().indexOfFirst { it.title == t }.takeIf { it >= 0 }
                ?: throw ConflictException("その案は新しい案に替わっています。画面を開き直してください")
        }
        update("update chores set chosen = ? where id = ?", index, id)
        load(id)
    }

    fun done(id: Long): Chore = db.tx {
        val current = lock(id)
        if (current.chosen == null) throw ConflictException("先に方法を選んでください")
        if (current.doneAt != null) throw ConflictException("もう切り替え終わっています")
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
    )

    private companion object {
        const val SELECT_ONE = "select * from chores where id = ? and company_id = ?"
        fun notFound() = NotFoundException("見つかりません（消されたかもしれません）")
    }
}

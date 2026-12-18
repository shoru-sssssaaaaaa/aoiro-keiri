package jp.aoiro.keiri.auth

import jp.aoiro.keiri.db.*
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.ResultSet
import java.time.Duration

/** 会社の中での権限 */
@Serializable
enum class Role {
    /** 会社管理者: 経理作業すべて＋メンバー（経理担当）の管理・会社の設定 */
    ADMIN,

    /** 経理担当: 経理作業すべて。メンバーの管理はできない */
    ACCOUNTANT,
}

@Serializable
data class User(
    val id: Int,
    val loginId: String,
    val displayName: String,
    val superAdmin: Boolean,
    val active: Boolean,
)

/** ログイン中のユーザーが開ける会社。role はその会社での権限（システム管理者はメンバーでなくても ADMIN 扱い） */
@Serializable
data class CompanyAccess(val id: Int, val name: String, val role: Role, val member: Boolean)

@Serializable
data class Me(val user: User, val companies: List<CompanyAccess>)

@Serializable
data class Company(val id: Int, val name: String, val consumptionTaxMethod: String, val memberCount: Int, val adminCount: Int)

@Serializable
data class Member(val userId: Int, val loginId: String, val displayName: String, val role: Role, val active: Boolean)

@Serializable
data class LoginRequest(val loginId: String, val password: String)

@Serializable
data class NewUserInput(
    val loginId: String,
    val displayName: String,
    val password: String,
    val superAdmin: Boolean = false,
)

@Serializable
data class UserUpdate(
    val displayName: String? = null,
    val superAdmin: Boolean? = null,
    val active: Boolean? = null,
    /** システム管理者によるパスワードの再設定 */
    val password: String? = null,
)

@Serializable
data class PasswordChange(val currentPassword: String, val newPassword: String)

@Serializable
data class CompanyInput(val name: String, val consumptionTaxMethod: String? = null)

@Serializable
data class NewCompanyInput(val name: String, val consumptionTaxMethod: String? = null, val adminUserId: Int? = null)

/**
 * 会社にメンバーを加える。loginId のユーザーがいればそのユーザーを、
 * いなければ displayName・password で新しく作って加える。
 */
@Serializable
data class AddMemberInput(
    val loginId: String,
    val role: Role,
    val displayName: String? = null,
    val password: String? = null,
)

@Serializable
data class RoleUpdate(val role: Role)

private val LOGIN_ID = Regex("^[a-z0-9._@+-]{3,100}$")
private val TAX_METHODS = setOf("SPECIAL_20", "SPECIAL_30", "SIMPLIFIED", "GENERAL")

fun normalizeLoginId(loginId: String) = loginId.trim().lowercase()

class UserRepository(private val db: Database, private val sessionIdle: Duration = Duration.ofDays(14)) {
    fun count(): Int = db.read { query("select count(*) from users") { it.getInt(1) }.single() }

    fun get(id: Int): User? = db.read { query("select * from users where id = ?", id, map = ::map).singleOrNull() }

    fun findByLoginId(loginId: String): User? = db.read {
        query("select * from users where login_id = ?", normalizeLoginId(loginId), map = ::map).singleOrNull()
    }

    fun list(): List<User> = db.read { query("select * from users order by is_super_admin desc, login_id", map = ::map) }

    /** ID・パスワードが正しく、有効なユーザーなら返す */
    fun authenticate(loginId: String, password: String): User? {
        val row = db.read {
            query("select * from users where login_id = ?", normalizeLoginId(loginId)) { map(it) to it.getString("password_hash") }.singleOrNull()
        }
        val ok = Passwords.verify(password, row?.second ?: Passwords.DUMMY_HASH)
        return row?.first?.takeIf { ok && it.active }
    }

    fun create(input: NewUserInput): User {
        val loginId = normalizeLoginId(input.loginId)
        require(LOGIN_ID.matches(loginId)) { "ログインIDは3〜100文字の半角英数字と . _ @ + - で入力してください" }
        val name = input.displayName.trim()
        require(name.isNotEmpty()) { "名前を入力してください" }
        Passwords.requireStrong(input.password)
        val id = db.tx {
            if (query("select 1 from users where login_id = ?", loginId) { true }.isNotEmpty()) {
                throw ConflictException("ログインID「$loginId」は既に使われています")
            }
            insertReturningId(
                "insert into users (login_id, display_name, password_hash, is_super_admin) values (?, ?, ?, ?)",
                loginId, name.take(100), Passwords.hash(input.password), input.superAdmin,
            ).toInt()
        }
        return get(id)!!
    }

    /** 最初のシステム管理者。既存の会社（これまでの帳簿）の会社管理者にもする */
    fun createBootstrapAdmin(loginId: String, password: String): User {
        require(LOGIN_ID.matches(normalizeLoginId(loginId))) { "APP_USERNAME は3〜100文字の半角英数字と . _ @ + - にしてください" }
        Passwords.requireStrong(password)
        val id = db.tx {
            val id = insertReturningId(
                "insert into users (login_id, display_name, password_hash, is_super_admin) values (?, ?, ?, true)",
                normalizeLoginId(loginId), loginId.trim(), Passwords.hash(password),
            ).toInt()
            update("insert into company_members (company_id, user_id, role) select id, ?, 'ADMIN' from companies", id)
            id
        }
        return get(id)!!
    }

    /** システム管理者による変更。最後の（有効な）システム管理者を外すことはできない */
    fun update(id: Int, change: UserUpdate): User {
        change.password?.let(Passwords::requireStrong)
        db.tx {
            lockUsers()
            val current = query("select * from users where id = ?", id, map = ::map).singleOrNull() ?: throw NotFoundException("ユーザーがいません")
            val superAdmin = change.superAdmin ?: current.superAdmin
            val active = change.active ?: current.active
            if (current.superAdmin && current.active && !(superAdmin && active)) {
                val others = query("select count(*) from users where is_super_admin and active and id <> ?", id) { it.getInt(1) }.single()
                if (others == 0) throw ConflictException("システム管理者が1人もいなくなるため変更できません")
            }
            if (current.active && !active) {
                val orphaned = query(
                    """select c.name from company_members m join companies c on c.id = m.company_id
                       where m.user_id = ? and m.role = 'ADMIN'
                         and not exists (select 1 from company_members o join users u on u.id = o.user_id
                                         where o.company_id = m.company_id and o.role = 'ADMIN' and o.user_id <> m.user_id and u.active)
                       order by c.id""",
                    id,
                ) { it.getString(1) }
                if (orphaned.isNotEmpty()) {
                    throw ConflictException("「${orphaned.joinToString("」「")}」の会社管理者がいなくなるため無効にできません。先に別の人を会社管理者にしてください")
                }
            }
            val name = change.displayName?.trim()?.also { require(it.isNotEmpty()) { "名前を入力してください" } } ?: current.displayName
            update(
                "update users set display_name = ?, is_super_admin = ?, active = ? where id = ?",
                name.take(100), superAdmin, active, id,
            )
            if (change.password != null) {
                update("update users set password_hash = ? where id = ?", Passwords.hash(change.password), id)
            }
            // 無効にした・パスワードを変えたときは、ログイン中の端末をすべてログアウトさせる
            if (!active || change.password != null) update("delete from user_sessions where user_id = ?", id)
        }
        return get(id)!!
    }

    fun changePassword(userId: Int, change: PasswordChange, keepToken: String?) {
        Passwords.requireStrong(change.newPassword)
        val hash = db.read { query("select password_hash from users where id = ?", userId) { it.getString(1) }.single() }
        require(Passwords.verify(change.currentPassword, hash)) { "今のパスワードが正しくありません" }
        db.tx {
            update("update users set password_hash = ? where id = ?", Passwords.hash(change.newPassword), userId)
            // この端末以外はログアウト
            update("delete from user_sessions where user_id = ? and token_hash <> ?", userId, keepToken?.let(Passwords::sha256) ?: "")
        }
    }

    // ---- セッション ----

    fun createSession(userId: Int): String {
        val token = Passwords.newToken()
        db.tx {
            update("delete from user_sessions where expires_at < now()")
            update(
                "insert into user_sessions (token_hash, user_id, expires_at) values (?, ?, now() + make_interval(secs => ?))",
                Passwords.sha256(token), userId, sessionIdle.seconds.toDouble(),
            )
        }
        return token
    }

    /** 有効なセッションのユーザー。使うたびに期限を延ばす（1時間に1回まで書き込む） */
    fun userForSession(token: String): User? = db.tx {
        val hash = Passwords.sha256(token)
        val user = query(
            """select u.* from user_sessions s join users u on u.id = s.user_id
               where s.token_hash = ? and s.expires_at > now() and u.active""",
            hash, map = ::map,
        ).singleOrNull() ?: return@tx null
        update(
            """update user_sessions set expires_at = now() + make_interval(secs => ?)
               where token_hash = ? and expires_at < now() + make_interval(secs => ?) - interval '1 hour'""",
            sessionIdle.seconds.toDouble(), hash, sessionIdle.seconds.toDouble(),
        )
        user
    }

    fun deleteSession(token: String) = db.tx { update("delete from user_sessions where token_hash = ?", Passwords.sha256(token)) }

    // ---- 会社と権限 ----

    fun companiesFor(user: User): List<CompanyAccess> = db.read {
        if (user.superAdmin) {
            query(
                """select c.id, c.name, m.role from companies c
                   left join company_members m on m.company_id = c.id and m.user_id = ? order by c.id""",
                user.id,
            ) { CompanyAccess(it.getInt(1), it.getString(2), Role.ADMIN, it.getString(3) != null) }
        } else {
            query(
                """select c.id, c.name, m.role from companies c
                   join company_members m on m.company_id = c.id where m.user_id = ? order by c.id""",
                user.id,
            ) { CompanyAccess(it.getInt(1), it.getString(2), Role.valueOf(it.getString(3)), true) }
        }
    }

    /** その会社での権限。開けない会社なら null。システム管理者はメンバーとしての権限に関係なく会社管理者として扱う */
    fun roleIn(user: User, companyId: Int): Role? = db.read {
        val exists = query("select 1 from companies where id = ?", companyId) { true }.isNotEmpty()
        if (!exists) return@read null
        if (user.superAdmin) return@read Role.ADMIN
        val role = query("select role from company_members where company_id = ? and user_id = ?", companyId, user.id) {
            Role.valueOf(it.getString(1))
        }.singleOrNull()
        role
    }

    /**
     * 管理者の人数に関わる変更（システム管理者・有効/無効・会社メンバーの権限や削除）はすべてこのロックを先に取る。
     * ユーザーを無効にする処理と、別の会社管理者を外す処理が会社ごとの別ロックだけで動くと、
     * 互いに「もう1人いる」と判断して同時に通り、会社管理者が0人になることがあったため。
     * 取る順序は常に「このロック → 会社のロック」にしてデッドロックを防ぐ。
     */
    private fun Connection.lockUsers() {
        query("select pg_advisory_xact_lock(4810100)") { }
    }

    private fun map(rs: ResultSet) = User(
        id = rs.getInt("id"),
        loginId = rs.getString("login_id"),
        displayName = rs.getString("display_name"),
        superAdmin = rs.getBoolean("is_super_admin"),
        active = rs.getBoolean("active"),
    )
}

class CompanyRepository(private val db: Database, private val users: UserRepository) {
    fun list(): List<Company> = db.read { query("$SELECT group by c.id order by c.id", map = ::map) }

    fun get(id: Int): Company? = db.read { query("$SELECT where c.id = ? group by c.id", id, map = ::map).singleOrNull() }

    fun create(input: NewCompanyInput): Company {
        val name = cleanName(input.name)
        val method = cleanMethod(input.consumptionTaxMethod)
        input.adminUserId?.let { users.get(it) ?: throw NotFoundException("管理者にするユーザーがいません") }
        val id = db.tx {
            val id = insertReturningId("insert into companies (name, consumption_tax_method) values (?, ?)", name, method).toInt()
            input.adminUserId?.let { update("insert into company_members (company_id, user_id, role) values (?, ?, 'ADMIN')", id, it) }
            id
        }
        return get(id)!!
    }

    fun update(id: Int, input: CompanyInput): Company {
        val name = cleanName(input.name)
        val method = input.consumptionTaxMethod?.let(::cleanMethod)
        db.tx {
            if (update("update companies set name = ?, consumption_tax_method = coalesce(cast(? as text), consumption_tax_method) where id = ?", name, method, id) == 0) {
                throw NotFoundException("会社がありません")
            }
        }
        return get(id)!!
    }

    fun members(companyId: Int): List<Member> = db.read {
        query(
            """select u.id, u.login_id, u.display_name, m.role, u.active from company_members m
               join users u on u.id = m.user_id where m.company_id = ? order by m.role, u.login_id""",
            companyId,
        ) { Member(it.getInt(1), it.getString(2), it.getString(3), Role.valueOf(it.getString(4)), it.getBoolean(5)) }
    }

    /**
     * メンバーを追加（既にメンバーなら権限を変える）。ユーザーがいなければ作る。
     * 既存のユーザーを加えられるのは、システム管理者か、そのユーザーが自分が会社管理者を務める別の会社のメンバーのとき
     * （他社の人を勝手に加えたり、ログインIDの有無を調べたりできないように）
     */
    fun addMember(companyId: Int, input: AddMemberInput, actor: User): Member {
        val existing = users.findByLoginId(input.loginId)?.takeIf { it.active && canAttach(actor, it) }
        val user = existing ?: run {
            require(!input.displayName.isNullOrBlank() && !input.password.isNullOrEmpty()) {
                "ログインID「${normalizeLoginId(input.loginId)}」の人は追加できません。新しく作るときは名前と初期パスワードも入力してください"
            }
            users.create(NewUserInput(input.loginId, input.displayName, input.password))
        }
        db.tx {
            lockCompany(companyId)
            val current = currentRole(companyId, user.id)
            if (current == Role.ADMIN && input.role != Role.ADMIN) requireAnotherAdmin(companyId, user.id)
            update(
                """insert into company_members (company_id, user_id, role) values (?, ?, ?)
                   on conflict (company_id, user_id) do update set role = excluded.role""",
                companyId, user.id, input.role.name,
            )
        }
        return members(companyId).first { it.userId == user.id }
    }

    fun setRole(companyId: Int, userId: Int, role: Role): Member {
        db.tx {
            lockCompany(companyId)
            val current = currentRole(companyId, userId) ?: throw NotFoundException("この会社のメンバーではありません")
            if (current == Role.ADMIN && role != Role.ADMIN) requireAnotherAdmin(companyId, userId)
            update("update company_members set role = ? where company_id = ? and user_id = ?", role.name, companyId, userId)
        }
        return members(companyId).first { it.userId == userId }
    }

    fun removeMember(companyId: Int, userId: Int) = db.tx {
        lockCompany(companyId)
        val current = currentRole(companyId, userId) ?: throw NotFoundException("この会社のメンバーではありません")
        if (current == Role.ADMIN) requireAnotherAdmin(companyId, userId)
        update("delete from company_members where company_id = ? and user_id = ?", companyId, userId)
    }

    private fun canAttach(actor: User, user: User): Boolean = actor.superAdmin || db.read {
        query(
            """select 1 from company_members mine join company_members theirs on theirs.company_id = mine.company_id
               where mine.user_id = ? and mine.role = 'ADMIN' and theirs.user_id = ? limit 1""",
            actor.id, user.id,
        ) { true }.isNotEmpty()
    }

    private fun Connection.currentRole(companyId: Int, userId: Int): Role? =
        query("select role from company_members where company_id = ? and user_id = ?", companyId, userId) { Role.valueOf(it.getString(1)) }.singleOrNull()

    /** 会社管理者が1人もいなくなる変更は止める（システム管理者がいなくても会社を管理できるように） */
    private fun Connection.requireAnotherAdmin(companyId: Int, userId: Int) {
        val others = query(
            """select count(*) from company_members m join users u on u.id = m.user_id
               where m.company_id = ? and m.role = 'ADMIN' and m.user_id <> ? and u.active""",
            companyId, userId,
        ) { it.getInt(1) }.single()
        if (others == 0) throw ConflictException("会社管理者が1人もいなくなるため変更できません。先に別の人を会社管理者にしてください")
    }

    /** ユーザー全体のロック（UserRepository.lockUsers と同じキー）を取ってから会社のロックを取る */
    private fun Connection.lockCompany(companyId: Int) {
        query("select pg_advisory_xact_lock(4810100)") { }
        query("select pg_advisory_xact_lock(4810101, ?)", companyId) { }
    }

    private fun cleanName(name: String): String {
        val n = name.trim()
        require(n.isNotEmpty()) { "会社（事業）の名前を入力してください" }
        require(n.length <= 100) { "名前は100文字までにしてください" }
        return n
    }

    private fun cleanMethod(method: String?): String {
        val m = method ?: "SPECIAL_20"
        require(m in TAX_METHODS) { "消費税の計算方法が不正です" }
        return m
    }

    private fun map(rs: ResultSet) = Company(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5))

    private companion object {
        const val SELECT = """select c.id, c.name, c.consumption_tax_method, count(m.user_id),
                                     count(m.user_id) filter (where m.role = 'ADMIN')
                              from companies c left join company_members m on m.company_id = c.id"""
    }
}

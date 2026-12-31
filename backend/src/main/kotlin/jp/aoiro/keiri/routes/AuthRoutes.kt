package jp.aoiro.keiri.routes

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.util.*
import jp.aoiro.keiri.AppConfig
import jp.aoiro.keiri.CompanyServices
import jp.aoiro.keiri.Services
import jp.aoiro.keiri.auth.*
import jp.aoiro.keiri.db.ForbiddenException
import jp.aoiro.keiri.db.NotFoundException
import jp.aoiro.keiri.db.UnauthorizedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val SESSION_COOKIE = "keiri_session"

/** 画面（api.ts）が書き込みのリクエストに必ず付けるヘッダー。他のサイトのフォームからは付けられない */
const val CSRF_HEADER = "X-Requested-With"
const val CSRF_VALUE = "aoiro-keiri"

private val UserKey = AttributeKey<User>("keiri.user")
private val CompanyKey = AttributeKey<CompanyContext>("keiri.company")

class CompanyContext(val id: Int, val role: Role, val services: CompanyServices)

val ApplicationCall.user: User get() = attributes[UserKey]
val ApplicationCall.company: CompanyContext get() = attributes[CompanyKey]

val CsrfHeaderCheck = createApplicationPlugin("CsrfHeaderCheck") {
    onCall { call ->
        val safe = call.request.httpMethod in setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)
        if (!safe && call.request.path().startsWith("/api/") && call.request.header(CSRF_HEADER) != CSRF_VALUE) {
            throw ForbiddenException("不正なリクエストです（画面から操作してください）")
        }
    }
}

class RequireLoginConfig {
    lateinit var users: UserRepository
}

private val RequireLogin = createRouteScopedPlugin("RequireLogin", ::RequireLoginConfig) {
    val users = pluginConfig.users
    onCall { call ->
        val token = call.request.cookies[SESSION_COOKIE] ?: throw UnauthorizedException()
        val user = withContext(Dispatchers.IO) { users.userForSession(token) } ?: throw UnauthorizedException()
        call.attributes.put(UserKey, user)
    }
}

private val RequireSuperAdmin = createRouteScopedPlugin("RequireSuperAdmin") {
    onCall { call ->
        if (!call.user.superAdmin) throw ForbiddenException("システム管理者だけが使える機能です")
    }
}

class CompanyAccessConfig {
    lateinit var services: Services
}

private val RequireCompanyAccess = createRouteScopedPlugin("RequireCompanyAccess", ::CompanyAccessConfig) {
    val services = pluginConfig.services
    onCall { call ->
        val id = call.parameters["companyId"]?.toIntOrNull() ?: throw NotFoundException("会社がありません")
        val role = withContext(Dispatchers.IO) { services.users.roleIn(call.user, id) }
            ?: throw ForbiddenException("この会社の帳簿を開く権限がありません")
        call.attributes.put(CompanyKey, CompanyContext(id, role, services.forCompany(id)))
    }
}

private val RequireCompanyAdmin = createRouteScopedPlugin("RequireCompanyAdmin") {
    onCall { call ->
        if (call.company.role != Role.ADMIN) throw ForbiddenException("会社管理者だけが使える機能です")
    }
}

/** パスを増やさずに、子のルートだけにプラグインを付けるための透過セレクター（Ktor の authenticate と同じ方式） */
private class PluginScopeSelector(private val name: String) : RouteSelector() {
    override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int) = RouteSelectorEvaluation.Transparent
    override fun toString() = "($name)"
}

fun Route.requireLogin(users: UserRepository, build: Route.() -> Unit): Route =
    createChild(PluginScopeSelector("login")).apply {
        install(RequireLogin) { this.users = users }
        build()
    }

fun Route.superAdminOnly(build: Route.() -> Unit): Route =
    createChild(PluginScopeSelector("super-admin")).apply {
        install(RequireSuperAdmin)
        build()
    }

fun Route.companyScope(services: Services, build: Route.() -> Unit): Route =
    route("/companies/{companyId}") {
        install(RequireCompanyAccess) { this.services = services }
        build()
    }

fun Route.companyAdminOnly(build: Route.() -> Unit): Route =
    createChild(PluginScopeSelector("company-admin")).apply {
        install(RequireCompanyAdmin)
        build()
    }

private val throttle = LoginThrottle()

/** 接続元。nginx が付ける X-Real-IP（クライアントからの値は nginx が上書きする）、なければ直接の接続元 */
private fun ApplicationCall.clientAddress(): String =
    request.header("X-Real-IP")?.takeIf { it.isNotBlank() } ?: request.local.remoteAddress

fun Route.authRoutes(s: Services, config: AppConfig) {
    post("/auth/login") {
        val req = call.receive<LoginRequest>()
        // 接続元ごとに数える（ほかの場所からの失敗で本人が締め出されないように）
        val key = "${call.clientAddress()}|${normalizeLoginId(req.loginId)}"
        if (!throttle.tryAcquire(key)) {
            call.respond(HttpStatusCode.TooManyRequests, jp.aoiro.keiri.ErrorResponse(listOf("ログインの失敗が続いたため、しばらく待ってからやり直してください")))
            return@post
        }
        val user = withContext(Dispatchers.IO) { s.users.authenticate(req.loginId, req.password) }
        if (user == null) throw UnauthorizedException("ログインIDかパスワードが違います")
        throttle.succeed(key)
        val token = withContext(Dispatchers.IO) { s.users.createSession(user.id) }
        call.response.cookies.append(sessionCookie(token, config, maxAge = 180L * 24 * 3600))
        call.respond(Me(user, s.users.companiesFor(user)))
    }
    post("/auth/logout") {
        call.request.cookies[SESSION_COOKIE]?.let { s.users.deleteSession(it) }
        call.response.cookies.append(sessionCookie("", config, maxAge = 0))
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun sessionCookie(value: String, config: AppConfig, maxAge: Long) = Cookie(
    name = SESSION_COOKIE,
    value = value,
    encoding = CookieEncoding.RAW,
    maxAge = maxAge.toInt(),
    path = "/",
    secure = config.secureCookie,
    httpOnly = true,
    extensions = mapOf("SameSite" to "Strict"),
)

fun Route.meRoutes(s: Services) {
    get("/me") { call.respond(Me(call.user, s.users.companiesFor(call.user))) }
    put("/me/password") {
        val key = "password|${call.user.id}"
        if (!throttle.tryAcquire(key)) {
            call.respond(HttpStatusCode.TooManyRequests, jp.aoiro.keiri.ErrorResponse(listOf("失敗が続いたため、しばらく待ってからやり直してください")))
            return@put
        }
        s.users.changePassword(call.user.id, call.receive(), call.request.cookies[SESSION_COOKIE])
        throttle.succeed(key)
        call.respond(HttpStatusCode.NoContent)
    }
}

/** システム管理者: 会社の登録、すべてのユーザーの管理 */
fun Route.adminRoutes(s: Services) {
    route("/companies") {
        get { call.respond(s.companies.list()) }
        post { call.respond(HttpStatusCode.Created, s.companies.create(call.receive())) }
    }
    route("/users") {
        get { call.respond(s.users.list()) }
        post { call.respond(HttpStatusCode.Created, s.users.create(call.receive())) }
        put("/{id}") {
            val id = call.parameters["id"]?.toIntOrNull() ?: throw IllegalArgumentException("id が不正です")
            val change = call.receive<UserUpdate>()
            if (id == call.user.id && change.active == false) throw IllegalArgumentException("自分自身は無効にできません")
            call.respond(s.users.update(id, change))
        }
    }
}

/** 会社の設定とメンバー。見るのはメンバー全員、変えるのは会社管理者（とシステム管理者） */
fun Route.companyAdminRoutes(s: Services) {
    get("/settings") { call.respond(s.companies.get(call.company.id) ?: throw NotFoundException("会社がありません")) }
    // 請求書の発行元（正式名称・住所・登録番号・振込先）。すべての請求書にこれが入る
    get("/invoice-issuer") { call.respond(call.company.services.invoices.issuer()) }
    get("/monthly-reward") { call.respond(call.company.services.chores.reward()) }
    companyAdminOnly {
        put("/monthly-reward") { call.respond(call.company.services.chores.saveReward(call.receive())) }
        put("/settings") { call.respond(s.companies.update(call.company.id, call.receive())) }
        put("/invoice-issuer") { call.respond(call.company.services.invoices.saveIssuer(call.receive<jp.aoiro.keiri.domain.InvoiceIssuer>())) }
        route("/members") {
            get { call.respond(s.companies.members(call.company.id)) }
            post { call.respond(HttpStatusCode.Created, s.companies.addMember(call.company.id, call.receive(), call.user)) }
            put("/{userId}") {
                call.respond(s.companies.setRole(call.company.id, call.userIdParam(), call.receive<RoleUpdate>().role))
            }
            delete("/{userId}") {
                s.companies.removeMember(call.company.id, call.userIdParam())
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private fun ApplicationCall.userIdParam(): Int = parameters["userId"]?.toIntOrNull() ?: throw IllegalArgumentException("userId が不正です")

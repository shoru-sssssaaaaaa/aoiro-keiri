package jp.aoiro.keiri.auth

import com.zaxxer.hikari.HikariDataSource
import jp.aoiro.keiri.db.Database
import org.flywaydb.core.Flyway
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 会社管理者が2人いるときに「Aを無効にする」と「Bを会社から外す／経理担当に変える」を同時に行っても、
 * 有効な会社管理者が必ず1人は残ることを確かめる（PostgreSQL が必要。TEST_DB_URL は ApiIntegrationTest と同じ）。
 */
class CompanyAdminConcurrencyTest {
    private val url = System.getenv("TEST_DB_URL") ?: "jdbc:postgresql://localhost:5432/keiri_test"
    private val dbUser = System.getenv("TEST_DB_USER") ?: "keiri"
    private val dbPassword = System.getenv("TEST_DB_PASSWORD") ?: "keiri"
    private lateinit var db: Database
    private lateinit var users: UserRepository
    private lateinit var companies: CompanyRepository

    @BeforeTest
    fun setUp() {
        Flyway.configure().dataSource(url, dbUser, dbPassword).cleanDisabled(false).load().clean()
        db = Database.connect(url, dbUser, dbPassword)
        users = UserRepository(db)
        companies = CompanyRepository(db, users)
    }

    @AfterTest
    fun tearDown() {
        (db.dataSource as HikariDataSource).close()
    }

    private fun activeAdmins(companyId: Int) = companies.members(companyId).count { it.role == Role.ADMIN && it.active }

    private fun race(rounds: Int, second: (companyId: Int, adminB: Int) -> Unit) {
        val root = users.createBootstrapAdmin("root", "root-password-123")
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(rounds) { i ->
                val company = companies.create(NewCompanyInput("会社$i"))
                val a = users.create(NewUserInput("user-a$i", "A$i", "password-a-123"))
                val b = users.create(NewUserInput("user-b$i", "B$i", "password-b-123"))
                companies.addMember(company.id, AddMemberInput(a.loginId, Role.ADMIN), root)
                companies.addMember(company.id, AddMemberInput(b.loginId, Role.ADMIN), root)
                val start = CountDownLatch(1)
                val jobs = listOf(
                    pool.submit { start.await(); runCatching { users.update(a.id, UserUpdate(active = false)) } },
                    pool.submit { start.await(); runCatching { second(company.id, b.id) } },
                )
                start.countDown()
                jobs.forEach { it.get(10, TimeUnit.SECONDS) }
                assertTrue(activeAdmins(company.id) >= 1, "${i + 1}回目で会社管理者が0人になった")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `無効化と会社からの削除が同時でも会社管理者が残る`() =
        race(40) { companyId, b -> companies.removeMember(companyId, b) }

    @Test
    fun `無効化と経理担当への変更が同時でも会社管理者が残る`() =
        race(40) { companyId, b -> companies.setRole(companyId, b, Role.ACCOUNTANT) }
}

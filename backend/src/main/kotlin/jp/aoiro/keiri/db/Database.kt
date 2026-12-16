package jp.aoiro.keiri.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import javax.sql.DataSource

class Database(val dataSource: DataSource) {
    fun <T> tx(block: Connection.() -> T): T = dataSource.connection.use { conn ->
        conn.autoCommit = false
        try {
            val result = conn.block()
            conn.commit()
            result
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        }
    }

    fun <T> read(block: Connection.() -> T): T = dataSource.connection.use { it.block() }

    companion object {
        fun connect(url: String, user: String, password: String): Database {
            val ds = HikariDataSource(HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = 5
            })
            Flyway.configure().dataSource(ds).load().migrate()
            return Database(ds)
        }
    }
}

fun Connection.prepare(sql: String, vararg params: Any?): PreparedStatement {
    val st = prepareStatement(sql)
    params.forEachIndexed { i, p -> st.setObject(i + 1, p) }
    return st
}

fun <T> Connection.query(sql: String, vararg params: Any?, map: (ResultSet) -> T): List<T> =
    prepare(sql, *params).use { st ->
        st.executeQuery().use { rs ->
            val out = mutableListOf<T>()
            while (rs.next()) out += map(rs)
            out
        }
    }

fun Connection.update(sql: String, vararg params: Any?): Int = prepare(sql, *params).use { it.executeUpdate() }

fun Connection.insertReturningId(sql: String, vararg params: Any?): Long =
    query("$sql returning id", *params) { it.getLong(1) }.single()

fun ResultSet.getLongOrNull(col: String): Long? = getLong(col).let { if (wasNull()) null else it }

class ConflictException(message: String) : RuntimeException(message)
class NotFoundException(message: String) : RuntimeException(message)
class ForbiddenException(message: String) : RuntimeException(message)
class UnauthorizedException(message: String = "ログインしてください") : RuntimeException(message)

/** 会社・年ごとの処理（家事按分・減価償却などの自動仕訳）を直列にするための advisory lock の2つ目のキー */
internal fun companyYearLockKey(companyId: Int, year: Int): Int = companyId * 10_000 + year

package jp.aoiro.keiri.db

import kotlinx.serialization.Serializable

@Serializable
data class Account(
    val id: Int,
    val code: String,
    val name: String,
    val category: String,
    val statementLine: String?,
    val defaultTaxCode: String?,
    val active: Boolean,
)

@Serializable
data class TaxCategory(val code: String, val name: String, val kind: String, val rate: Double)

class AccountRepository(private val db: Database) {
    fun list(): List<Account> = db.read {
        query("select * from accounts order by sort_order, code") { rs ->
            Account(
                id = rs.getInt("id"),
                code = rs.getString("code"),
                name = rs.getString("name"),
                category = rs.getString("category"),
                statementLine = rs.getString("statement_line"),
                defaultTaxCode = rs.getString("default_tax_code"),
                active = rs.getBoolean("active"),
            )
        }
    }

    fun taxCategories(): List<TaxCategory> = db.read {
        query("select * from tax_categories order by code") { rs ->
            TaxCategory(rs.getString("code"), rs.getString("name"), rs.getString("kind"), rs.getBigDecimal("rate").toDouble())
        }
    }
}

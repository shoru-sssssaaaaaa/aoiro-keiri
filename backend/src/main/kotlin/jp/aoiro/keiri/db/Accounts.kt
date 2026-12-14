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
    val businessRatio: Double?,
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
                businessRatio = rs.getBigDecimal("business_ratio")?.toDouble(),
                active = rs.getBoolean("active"),
            )
        }
    }

    fun setBusinessRatio(id: Int, ratio: Double?) {
        require(ratio == null || ratio in 0.0..100.0) { "事業割合は 0〜100% で指定してください" }
        db.tx {
            val code = query("select code from accounts where id = ?", id) { it.getString(1) }.singleOrNull()
            // 減価償却費は資産ごとの事業割合で計算済みなので、科目での按分はしない
            require(code != "511" || ratio == null) { "減価償却費の事業割合は固定資産ごとに設定してください" }
            if (update("update accounts set business_ratio = ? where id = ?", ratio?.toBigDecimal(), id) == 0) {
                throw NotFoundException("勘定科目がありません")
            }
        }
    }

    fun taxCategories(): List<TaxCategory> = db.read {
        query("select * from tax_categories order by code") { rs ->
            TaxCategory(rs.getString("code"), rs.getString("name"), rs.getString("kind"), rs.getBigDecimal("rate").toDouble())
        }
    }
}

package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import kotlinx.serialization.Serializable
import java.sql.Date
import java.time.LocalDate

@Serializable
data class FixedAssetInput(
    val name: String,
    val accountId: Int,
    val acquiredOn: String,
    val serviceStart: String,
    val cost: Long,
    val usefulLife: Int,
    val method: DepreciationMethod = DepreciationMethod.STRAIGHT_LINE,
    val businessRatio: Int = 100,
    val memo: String? = null,
)

@Serializable
data class FixedAsset(
    val id: Int,
    val name: String,
    val accountId: Int,
    val acquiredOn: String,
    val serviceStart: String,
    val cost: Long,
    val usefulLife: Int,
    val method: DepreciationMethod,
    val businessRatio: Int,
    val disposedOn: String?,
    val memo: String?,
)

/** その年に事業で使っていた（償却表に載せる）資産か */
fun FixedAsset.inServiceDuring(year: Int): Boolean {
    val start = LocalDate.parse(serviceStart).year
    val disposed = disposedOn?.let { LocalDate.parse(it).year }
    return start <= year && (disposed == null || disposed >= year)
}

@Serializable
data class DepreciationRow(val asset: FixedAsset, val result: DepreciationForYear)

class FixedAssetRepository(private val db: Database, private val companyId: Int) {
    fun list(): List<FixedAsset> = db.read {
        query("select * from fixed_assets where company_id = ? order by acquired_on, id", companyId) { rs ->
            FixedAsset(
                id = rs.getInt("id"),
                name = rs.getString("name"),
                accountId = rs.getInt("account_id"),
                acquiredOn = rs.getDate("acquired_on").toString(),
                serviceStart = rs.getDate("service_start").toString(),
                cost = rs.getLong("cost"),
                usefulLife = rs.getInt("useful_life"),
                method = DepreciationMethod.valueOf(rs.getString("method")),
                businessRatio = rs.getBigDecimal("business_ratio").toInt(),
                disposedOn = rs.getDate("disposed_on")?.toString(),
                memo = rs.getString("memo"),
            )
        }
    }

    fun create(input: FixedAssetInput): FixedAsset {
        require(input.cost > 0) { "取得価額は1円以上で入力してください" }
        require(input.usefulLife > 0) { "耐用年数は1年以上で入力してください" }
        require(input.businessRatio in 0..100) { "事業割合は 0〜100% で指定してください" }
        if (input.method == DepreciationMethod.LUMP_SUM_3Y) require(input.cost < 200_000) { "一括償却資産は20万円未満が対象です" }
        val acquiredOn = parseDate(input.acquiredOn, "取得日")
        val serviceStart = parseDate(input.serviceStart, "使用開始日")
        if (input.method == DepreciationMethod.SMALL_AMOUNT) {
            require(input.cost < SmallAmountAsset.costLimit(acquiredOn)) {
                "少額減価償却資産の特例の対象は、取得日が2026年3月31日までなら30万円未満、2026年4月1日以後なら40万円未満です"
            }
        }
        require(!serviceStart.isBefore(acquiredOn)) { "使用開始日は取得日以降にしてください" }
        val id = db.tx {
            insertReturningId(
                """insert into fixed_assets (company_id, name, account_id, acquired_on, service_start, cost, useful_life, method, business_ratio, memo)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                companyId, input.name, input.accountId, Date.valueOf(acquiredOn), Date.valueOf(serviceStart),
                input.cost, input.usefulLife, input.method.name, input.businessRatio.toBigDecimal(), input.memo,
            )
        }
        return list().first { it.id.toLong() == id }
    }

    fun depreciation(year: Int): List<DepreciationRow> = list().map { a ->
        DepreciationRow(
            a,
            DepreciationCalculator.forYear(
                AssetForDepreciation(
                    cost = a.cost,
                    usefulLife = a.usefulLife,
                    serviceStart = LocalDate.parse(a.serviceStart),
                    method = a.method,
                    businessRatio = a.businessRatio,
                    disposedOn = a.disposedOn?.let(LocalDate::parse),
                ),
                year,
            ),
        )
    }
}

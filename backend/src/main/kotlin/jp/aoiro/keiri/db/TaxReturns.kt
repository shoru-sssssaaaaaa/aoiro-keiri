package jp.aoiro.keiri.db

import jp.aoiro.keiri.domain.*
import jp.aoiro.keiri.etax.CertifiedDonation
import jp.aoiro.keiri.etax.ConsumptionTaxXtx
import jp.aoiro.keiri.etax.DonationCertificates
import jp.aoiro.keiri.etax.ParsedDonationCertificate
import jp.aoiro.keiri.etax.IncomeTaxXtx
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Date
import java.time.LocalDate

/** 還付金の振込先。ゆうちょ銀行は記号・番号で指定する */
@Serializable
data class RefundAccount(
    val bankName: String = "",
    /** 1 銀行, 2 金庫, 3 組合, 4 農協, 5 漁協 */
    val bankKind: Int = 1,
    val branchName: String = "",
    /** 1 本店, 2 支店, 3 本所, 4 支所, 5 出張所 */
    val branchKind: Int = 2,
    /** 1 普通, 2 当座, 3 納税準備, 6 貯蓄 */
    val accountType: Int = 1,
    val accountNumber: String = "",
    val yuchoSymbol: String = "",
    val yuchoNumber: String = "",
) {
    val isYucho get() = yuchoSymbol.isNotEmpty() || yuchoNumber.isNotEmpty()
    val isEmpty get() = bankName.isEmpty() && accountNumber.isEmpty() && !isYucho

    fun normalized() = copy(
        bankName = stripSuffix(bankName, BANK_SUFFIXES[bankKind].orEmpty()),
        branchName = stripSuffix(branchName, BRANCH_SUFFIXES[branchKind].orEmpty()),
        accountNumber = accountNumber.filter { it.isDigit() },
        yuchoSymbol = yuchoSymbol.filter { it.isDigit() },
        yuchoNumber = yuchoNumber.filter { it.isDigit() },
    )

    companion object {
        /** 種類で表す部分は名前から外す（「本店」だけのように外すと空になるときはそのまま） */
        private val BANK_SUFFIXES = mapOf(1 to listOf("銀行"), 2 to listOf("信用金庫", "金庫"), 3 to listOf("信用組合", "組合"), 4 to listOf("農業協同組合", "農協"), 5 to listOf("漁業協同組合", "漁協"))
        private val BRANCH_SUFFIXES = mapOf(1 to listOf("本店"), 2 to listOf("支店"), 3 to listOf("本所"), 4 to listOf("支所"), 5 to listOf("出張所"))

        private fun stripSuffix(name: String, suffixes: List<String>): String {
            val t = name.trim()
            val suffix = suffixes.firstOrNull { t.endsWith(it) && t.length > it.length } ?: return t
            return t.removeSuffix(suffix).trim()
        }
    }

    fun errors(): List<String> = buildList {
        if (isEmpty) return@buildList
        if (isYucho) {
            if (!yuchoSymbol.matches(Regex("\\d{5}"))) add("ゆうちょ銀行の記号は5桁の数字です")
            if (!yuchoNumber.matches(Regex("\\d{1,8}"))) add("ゆうちょ銀行の番号は8桁までの数字です")
        } else {
            if (bankName.isEmpty() || bankName.length > 15) add("金融機関名を15文字以内で入力してください")
            if (branchName.isEmpty() || branchName.length > 15) add("支店名を15文字以内で入力してください")
            if (bankKind !in 1..5) add("金融機関の種類を選んでください")
            if (branchKind !in 1..5) add("本店・支店の種類を選んでください")
            if (accountType !in listOf(1, 2, 3, 6)) add("預金の種類を選んでください")
            if (!accountNumber.matches(Regex("\\d{1,10}"))) add("口座番号は10桁までの数字です")
        }
    }
}

/** 申告者の情報。e-Tax の申告書と決算書の頭に入る */
@Serializable
data class TaxFiler(
    val name: String = "",
    /** フリガナ（全角カタカナ） */
    val nameKana: String = "",
    val birthDate: String? = null,
    val phone: String = "",
    val zipCode: String = "",
    val address: String = "",
    /** 1月1日の住所（空なら住所と同じ） */
    val jan1Address: String = "",
    val businessAddress: String = "",
    val occupation: String = "",
    val tradeName: String = "",
    val taxOfficeCode: String = "",
    val taxOfficeName: String = "",
    /** e-Tax の利用者識別番号（16桁） */
    val etaxUserId: String = "",
    val refundAccount: RefundAccount = RefundAccount(),
) {
    fun normalized(): TaxFiler = copy(
        name = name.trim(),
        nameKana = nameKana.trim().replace(' ', '　'),
        birthDate = birthDate?.trim()?.takeIf { it.isNotEmpty() },
        phone = phone.trim().replace('－', '-').replace('ー', '-'),
        zipCode = zipCode.trim().replace("-", "").replace("－", ""),
        address = address.trim(),
        jan1Address = jan1Address.trim(),
        businessAddress = businessAddress.trim(),
        occupation = occupation.trim(),
        tradeName = tradeName.trim(),
        taxOfficeCode = taxOfficeCode.trim(),
        taxOfficeName = taxOfficeName.trim(),
        etaxUserId = etaxUserId.trim().replace("-", "").replace(" ", ""),
        refundAccount = refundAccount.normalized(),
    )

    fun validate() {
        val errors = buildList {
            if (nameKana.isNotEmpty() && !nameKana.matches(Regex("[ァ-ヶー　]+"))) add("フリガナは全角カタカナで入力してください")
            if (birthDate != null && runCatching { LocalDate.parse(birthDate) }.isFailure) add("生年月日が不正です")
            if (phone.isNotEmpty() && !phone.matches(Regex("\\d{2,6}-\\d{1,4}-\\d{3,4}"))) add("電話番号は 03-1234-5678 のようにハイフンで区切って入力してください")
            if (zipCode.isNotEmpty() && !zipCode.matches(Regex("\\d{7}"))) add("郵便番号は7桁の数字で入力してください")
            if (taxOfficeCode.isNotEmpty() && !taxOfficeCode.matches(Regex("\\d{5}"))) add("税務署を選び直してください")
            if (etaxUserId.isNotEmpty() && !etaxUserId.matches(Regex("\\d{16}"))) add("利用者識別番号は16桁の数字です")
            if (occupation.length > 20) add("職業は20文字までです")
            if (tradeName.length > 30) add("屋号は30文字までです")
            addAll(refundAccount.errors())
        }
        if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("\n"))
    }

    /** e-Tax の書き出しに足りない項目 */
    fun missingForEtax(): List<String> = buildList {
        if (name.isEmpty()) add("氏名")
        if (nameKana.isEmpty()) add("フリガナ")
        if (address.isEmpty()) add("住所")
        if (birthDate == null) add("生年月日")
        if (taxOfficeCode.isEmpty()) add("税務署")
        if (etaxUserId.isEmpty()) add("利用者識別番号")
    }
}

@Serializable
enum class CheckLevel { OK, WARN, ERROR, INFO }

/** 提出前チェックの1項目 */
@Serializable
data class ReturnCheck(val level: CheckLevel, val title: String, val detail: String = "", val link: String? = null)

@Serializable
data class XtxRequest(
    val myNumber: String? = null,
    /** 家族のマイナンバー（"spouse" と "dependent-0" など）。保存しない */
    val familyNumbers: Map<String, String> = emptyMap(),
)

/** 消費税の申告の画面に出すもの一式。figures は2割特例・3割特例のときだけ */
@Serializable
data class ConsumptionTaxReturn(
    val year: Int,
    val method: ConsumptionTaxMethod,
    val inputs: ConsumptionTaxInputs,
    val figures: ConsumptionTaxReturnFigures?,
    /** e-Tax 用ファイルを書き出せる年分・計算方法か */
    val xtxSupported: Boolean,
    val checks: List<ReturnCheck>,
)

@Serializable
data class CertificateUpload(val fileName: String = "", val xml: String)

/** 読み込んだ寄附金控除の証明書（XML） */
@Serializable
data class DonationCertificateSummary(
    val id: Long,
    val fileName: String,
    val formId: String,
    val donorName: String,
    val issuer: String,
    val donations: List<CertifiedDonation>,
    val total: Long,
    val signatureValid: Boolean?,
)

/** 確定申告（所得税）の画面に出すもの一式 */
@Serializable
data class IncomeTaxReturn(
    val year: Int,
    val filer: TaxFiler,
    val inputs: IncomeTaxInputs,
    val withholding: List<WithholdingRow>,
    /** 読み込んだ寄附金控除の証明書。寄附金は inputs.donations（手入力）と合わせて計算する */
    val certificates: List<DonationCertificateSummary> = emptyList(),
    val result: IncomeTaxResult,
    /** 寄附金のうち都道府県・市区町村分（住民税の欄） */
    val hometownDonations: Long,
    val checks: List<ReturnCheck>,
) {
    /** 証明書の分（都道府県・市区町村ごとに1行）を手入力の寄附に足したもの */
    val allDonations: List<DonationItem>
        get() = inputs.donations + certificateDonations(certificates)
}

/** 証明書の寄附を寄附先ごとにまとめる */
fun certificateDonations(certs: List<DonationCertificateSummary>): List<DonationItem> =
    certs.flatMap { it.donations }.groupBy { it.name to it.hometown }
        .map { (k, v) -> DonationItem(name = k.first.ifBlank { "寄附先" }, amount = v.sumOf { it.amount }, hometown = k.second) }
        .filter { it.amount > 0 }

class TaxReturnRepository(
    private val db: Database,
    private val statements: StatementRepository,
    private val reports: ReportRepository,
    private val fixedAssets: FixedAssetRepository,
    private val household: HouseholdRepository,
    private val companyId: Int,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun filer(): TaxFiler = db.read {
        query("select * from tax_filers where company_id = ?", companyId) { rs ->
            TaxFiler(
                name = rs.getString("name"),
                nameKana = rs.getString("name_kana"),
                birthDate = rs.getDate("birth_date")?.toLocalDate()?.toString(),
                phone = rs.getString("phone"),
                zipCode = rs.getString("zip_code"),
                address = rs.getString("address"),
                jan1Address = rs.getString("jan1_address"),
                businessAddress = rs.getString("business_address"),
                occupation = rs.getString("occupation"),
                tradeName = rs.getString("trade_name"),
                taxOfficeCode = rs.getString("tax_office_code"),
                taxOfficeName = rs.getString("tax_office_name"),
                etaxUserId = rs.getString("etax_user_id"),
                refundAccount = json.decodeFromString(RefundAccount.serializer(), rs.getString("refund_account")),
            )
        }.singleOrNull() ?: TaxFiler()
    }

    fun saveFiler(input: TaxFiler): TaxFiler {
        val f = input.normalized()
        f.validate()
        db.tx {
            update(
                """insert into tax_filers (company_id, name, name_kana, birth_date, phone, zip_code, address, jan1_address,
                                          business_address, occupation, trade_name, tax_office_code, tax_office_name, etax_user_id, refund_account)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                   on conflict (company_id) do update set
                     name = excluded.name, name_kana = excluded.name_kana, birth_date = excluded.birth_date,
                     phone = excluded.phone, zip_code = excluded.zip_code, address = excluded.address,
                     jan1_address = excluded.jan1_address, business_address = excluded.business_address,
                     occupation = excluded.occupation, trade_name = excluded.trade_name,
                     tax_office_code = excluded.tax_office_code, tax_office_name = excluded.tax_office_name,
                     etax_user_id = excluded.etax_user_id, refund_account = excluded.refund_account, updated_at = now()""",
                companyId, f.name, f.nameKana, f.birthDate?.let { Date.valueOf(LocalDate.parse(it)) }, f.phone, f.zipCode,
                f.address, f.jan1Address, f.businessAddress, f.occupation, f.tradeName, f.taxOfficeCode, f.taxOfficeName, f.etaxUserId,
                json.encodeToString(RefundAccount.serializer(), f.refundAccount),
            )
        }
        return f
    }

    fun inputs(year: Int): IncomeTaxInputs = savedInputs(year) ?: IncomeTaxInputs()

    private fun savedInputs(year: Int): IncomeTaxInputs? = db.read {
        query("select data::text from income_tax_inputs where company_id = ? and year = ?", companyId, year) {
            json.decodeFromString(IncomeTaxInputs.serializer(), it.getString(1))
        }.singleOrNull()
    }

    fun saveInputs(year: Int, inputs: IncomeTaxInputs): IncomeTaxInputs {
        require(year in IncomeTaxCalculator.supportedYears) { "${year}年分には対応していません" }
        val cleaned = inputs.copy(
            socialInsurance = inputs.socialInsurance.map { it.copy(kind = it.kind.trim()) }.filter { it.kind.isNotEmpty() || it.amount != 0L },
            smallBusinessMutualAid = inputs.smallBusinessMutualAid.map { it.copy(kind = it.kind.trim()) }.filter { it.kind.isNotEmpty() || it.amount != 0L },
            donations = inputs.donations.map { it.copy(name = it.name.trim(), address = it.address.trim()) }.filter { it.name.isNotEmpty() || it.amount != 0L },
            salaries = inputs.salaries.map { it.copy(payer = it.payer.trim(), payerLocation = it.payerLocation.trim()) }
                .filter { it.payer.isNotEmpty() || it.revenue != 0L },
            payerLocations = inputs.payerLocations.mapKeys { it.key.trim() }.mapValues { it.value.trim() }.filter { it.key.isNotEmpty() && it.value.isNotEmpty() },
        )
        cleaned.validate()
        // 計算できる組み合わせか（55万円は令和8年分までなど）を先に確かめる
        BlueDeduction.amount(0, cleaned.blueDeductionMaximum, year)
        db.tx {
            update(
                """insert into income_tax_inputs (company_id, year, data) values (?, ?, ?::jsonb)
                   on conflict (company_id, year) do update set data = excluded.data, updated_at = now()""",
                companyId, year, json.encodeToString(IncomeTaxInputs.serializer(), cleaned),
            )
        }
        return cleaned
    }

    /**
     * 第二表「所得の内訳」: 源泉所得税（192）を記帳した取引先ごとに、その年の売上と源泉徴収税額を集計する。
     * 売上は入金時に源泉を記帳する場合もあるので、同じ取引先の年間の収入（売上・雑収入など収益の科目）を合計する。
     */
    fun withholding(year: Int): List<WithholdingRow> = db.read {
        val from = Date.valueOf(LocalDate.of(year, 1, 1))
        val to = Date.valueOf(LocalDate.of(year, 12, 31))
        val withheld = query(
            """select coalesce(nullif(trim(e.partner), ''), '（取引先未入力）'),
                      sum(case when l.side = 'D' then l.amount else -l.amount end)
               from journal_lines l
               join journal_entries e on e.id = l.entry_id
               join accounts a on a.id = l.account_id
               where e.company_id = ? and e.deleted_at is null and e.entry_date between ? and ? and a.code = ?
               group by 1 order by 1""",
            companyId, from, to, OpeningCarryForward.WITHHOLDING_CODE,
        ) { it.getString(1) to it.getLong(2) }
        val sales = query(
            """select coalesce(nullif(trim(e.partner), ''), '（取引先未入力）'),
                      sum(case when l.side = 'C' then l.amount else -l.amount end)
               from journal_lines l
               join journal_entries e on e.id = l.entry_id
               join accounts a on a.id = l.account_id
               where e.company_id = ? and e.deleted_at is null and e.entry_date between ? and ? and a.category = 'REVENUE'
               group by 1""",
            companyId, from, to,
        ) { it.getString(1) to it.getLong(2) }.toMap()
        withheld.filter { it.second != 0L }.map { (payer, amount) -> WithholdingRow(payer, sales[payer] ?: 0, amount) }
    }

    fun incomeTaxReturn(year: Int): IncomeTaxReturn {
        val filer = filer()
        val inputs = inputs(year)
        val blue = statements.blueReturn(year, inputs.blueDeductionMaximum)
        val withholding = withholding(year).map { it.copy(location = inputs.payerLocations[it.payer].orEmpty()) }
        val certificates = certificates(year)
        val certDonations = certificateDonations(certificates)
        val result = IncomeTaxCalculator.calculate(
            year = year,
            businessRevenue = blue.sales + blue.miscIncome,
            incomeBeforeBlueDeduction = blue.incomeBeforeBlueDeduction,
            withholdingTax = withholding.sumOf { it.withheld },
            inputs = inputs.copy(donations = inputs.donations + certDonations),
        )
        return IncomeTaxReturn(
            year = year,
            filer = filer,
            inputs = inputs,
            withholding = withholding,
            certificates = certificates,
            result = result,
            hometownDonations = (inputs.donations + certDonations).filter { it.hometown }.sumOf { it.amount },
            checks = checks(year, filer, inputs, blue, withholding, result) + certificateChecks(filer, inputs, certificates),
        )
    }

    /** e-Tax 用ファイル。提出前チェックにエラーがあれば書き出さない */
    fun incomeTaxXtx(year: Int, myNumber: String?, familyNumbers: Map<String, String> = emptyMap()): String {
        val ret = incomeTaxReturn(year)
        val errors = ret.checks.filter { it.level == CheckLevel.ERROR }
        require(errors.isEmpty()) { errors.joinToString("\n") { "${it.title}: ${it.detail}" } }
        val blue = statements.blueReturn(year, ret.inputs.blueDeductionMaximum)
        val lines = AccountRepository(db).list().associate { it.id to (it.statementLine ?: it.name) }
        val number = myNumber?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        val attachments = db.read {
            query("select xml from donation_certificates where company_id = ? and year = ? order by id", companyId, year) { it.getString(1) }
        }.map { DonationCertificates.parse(it).element }
        val family = familyNumbers.mapValues { (_, v) -> v.filter { it.isDigit() } }.filterValues { it.isNotEmpty() }
        return IncomeTaxXtx.build(ret, blue, lines, number, family, attachments = attachments)
    }

    // ---- 寄附金控除の証明書（XML） ----

    fun certificates(year: Int): List<DonationCertificateSummary> = db.read {
        query("select id, file_name, xml from donation_certificates where company_id = ? and year = ? order by id", companyId, year) {
            Triple(it.getLong(1), it.getString(2), it.getString(3))
        }
    }.map { (id, name, xml) -> summary(id, name, DonationCertificates.parse(xml)) }

    private fun summary(id: Long, fileName: String, c: ParsedDonationCertificate) = DonationCertificateSummary(
        id = id, fileName = fileName, formId = c.formId, donorName = c.donorName, issuer = c.issuer,
        donations = c.donations, total = c.donations.sumOf { it.amount }, signatureValid = c.signatureValid,
    )

    fun addCertificate(year: Int, fileName: String, xml: String): DonationCertificateSummary {
        require(year in IncomeTaxCalculator.supportedYears) { "${year}年分には対応していません" }
        require(xml.length <= 2_000_000) { "ファイルが大きすぎます" }
        val c = DonationCertificates.parse(xml)
        require(c.signed) { "XML 署名のない証明書です。e-Tax で受け付けられないので、発行元のサイトからダウンロードした XML を読み込んでください" }
        require(c.signatureValid != null) { "証明書の署名を確かめられません（署名に鍵が入っていません）。発行元のサイトからダウンロードし直してください" }
        require(c.signatureValid != false) { "証明書の XML 署名が一致しません。発行元のサイトからダウンロードし直してください" }
        if (c.year != null) require(c.year == year) { "${c.year}年分の証明書です。${year}年分には読み込めません" }
        val name = fileName.substringAfterLast('/').substringAfterLast('\\').take(200).ifBlank { "${c.formId}.xml" }
        val id = db.tx {
            val dup = query("select 1 from donation_certificates where company_id = ? and year = ? and cert_id = ?", companyId, year, c.certId) { 1 }
            if (dup.isNotEmpty()) throw ConflictException("この証明書はもう読み込んであります")
            insertReturningId(
                "insert into donation_certificates (company_id, year, form_id, cert_id, file_name, xml) values (?, ?, ?, ?, ?, ?)",
                companyId, year, c.formId, c.certId, name, xml,
            )
        }
        return summary(id, name, c)
    }

    fun certificateXml(year: Int, id: Long): Pair<String, String> = db.read {
        query("select file_name, xml from donation_certificates where company_id = ? and year = ? and id = ?", companyId, year, id) {
            it.getString(1) to it.getString(2)
        }.singleOrNull()
    } ?: throw NotFoundException("証明書が見つかりません")

    fun deleteCertificate(year: Int, id: Long) {
        val n = db.tx { update("delete from donation_certificates where company_id = ? and year = ? and id = ?", companyId, year, id) }
        if (n == 0) throw NotFoundException("証明書が見つかりません")
    }

    private fun certificateChecks(filer: TaxFiler, inputs: IncomeTaxInputs, certs: List<DonationCertificateSummary>): List<ReturnCheck> = buildList {
        if (certs.isEmpty()) return@buildList
        add(ReturnCheck(CheckLevel.OK, "寄附金控除の証明書 ${certs.size}件を e-Tax 用ファイルに添付します", "証明書の寄附（${"%,d".format(certs.sumOf { it.total })}円）は寄附金控除に入っています。紙の受領証明書は不要です"))
        val unsigned = certs.filter { it.signatureValid == null }
        if (unsigned.isNotEmpty()) {
            add(ReturnCheck(CheckLevel.WARN, "署名を確かめられない証明書があります", unsigned.joinToString("、") { it.fileName } + "。e-Tax で受け付けられないときは、発行元のサイトからダウンロードし直してください", "#donations"))
        }
        val myName = filer.name.replace(Regex("[\\s　]"), "")
        val others = certs.filter { myName.isNotEmpty() && it.donorName.replace(Regex("[\\s　]"), "") != myName }
        if (others.isNotEmpty()) {
            add(ReturnCheck(CheckLevel.WARN, "寄附者の名前が申告者と違う証明書があります", others.joinToString("、") { "${it.fileName}（${it.donorName}）" } + "。寄附金控除は寄附した本人しか受けられません", "#donations"))
        }
        // 年間まとめ（TEG830）と自治体の受領証明書の両方を読み込むと、同じ寄附が二重に入る
        val seen = certs.flatMap { c -> c.donations.map { d -> Triple(d.name, d.date, d.amount) to c.fileName } }
            .groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
        if (seen.isNotEmpty()) {
            add(ReturnCheck(CheckLevel.WARN, "同じ寄附が複数の証明書に入っています", seen.entries.take(5).joinToString("、") { (k, files) -> "${k.first} ${k.second} ${"%,d".format(k.third)}円（${files.distinct().joinToString("・")}）" } + "。同じ寄附の証明書は1つだけにしてください（二重に控除されます）", "#donations"))
        }
        if (inputs.donations.any { it.amount > 0 }) {
            add(ReturnCheck(CheckLevel.INFO, "手入力の寄附と証明書の寄附を合計しています", "同じ寄附を二重に入れていないか確かめてください", "#donations"))
        }
    }

    // ---- 税金の見込みと節税シミュレーター ----

    /** 今の帳簿から、所得税・住民税・個人事業税・消費税の見込みと、もしもの条件で変わる額を計算する（保存はしない） */
    fun outlook(year: Int, request: OutlookRequest, today: LocalDate): TaxOutlookReport {
        request.validate()
        require(year in IncomeTaxCalculator.supportedYears) { "${year}年分の税金の見込みには対応していません" }
        val saved = savedInputs(year)
        val lacking = saved == null || OutlookCalculator.lacksProfile(saved)
        val previous = if (lacking) savedInputs(year - 1)?.takeUnless(OutlookCalculator::lacksProfile) else null
        val inputs = previous?.let { OutlookCalculator.provisionalInputs(it, saved, year) } ?: saved ?: IncomeTaxInputs()
        val blue = statements.blueReturn(year, inputs.blueDeductionMaximum)
        val rows = yearRows(year)
        fun booked(kind: String) = rows.filter { it.kind == kind }.sumOf { it.expenses }
        // 年末にまとめて作る仕訳がまだの分を、先に見込んでおく（家賃を全額経費にしたままだと税金が少なく出る）。
        // 仕訳を作ったあとに増えた分も入るよう、仕訳にした額との差で見る
        val privatePortion = household.preview(year).sumOf { it.privatePortion }
        val pendingDepreciation = (fixedAssets.depreciation(year).sumOf { it.result.deductible } - booked("DEPRECIATION")).coerceAtLeast(0)
        val pendingHousehold = (privatePortion + booked("HOUSEHOLD")).coerceAtLeast(0)
        val method = ConsumptionTaxMethod.valueOf(reports.consumptionTaxMethod())
        val taxable = reports.taxableSales(year)
        val books = OutlookBooks(
            year = year,
            sales = blue.sales + blue.miscIncome,
            expenses = blue.purchases + blue.totalExpenses + pendingDepreciation - pendingHousehold,
            withheld = withholding(year).sumOf { it.withheld },
            taxableSales10 = taxable["SALES10"] ?: 0,
            taxableSales8 = taxable["SALES8"] ?: 0,
            consumptionTaxMethod = OutlookCalculator.consumptionTaxMethod(method, year, consumptionInputs(year).basePeriodSales),
        )
        val allInputs = inputs.copy(donations = inputs.donations + certificateDonations(certificates(year)))
        val months = rows.filter { it.kind !in setOf("OPENING", "HOUSEHOLD", "DEPRECIATION") }
            .groupBy { it.month }.mapValues { (_, r) -> MonthTotals(r.sumOf { it.sales }, r.sumOf { it.expenses }) }
        val family = FamilyDeductions(year, inputs.spouse, inputs.dependents)
        return OutlookCalculator.report(books, allInputs, request).copy(
            pendingDepreciation = pendingDepreciation,
            pendingHousehold = pendingHousehold,
            forecast = OutlookCalculator.forecast(year, today, months, privatePortion),
            provisionalFrom = if (previous != null) year - 1 else null,
            inputsMissing = lacking && previous == null,
            uncountedRelatives = family.possibleSpecificRelatives.map { it.name },
        )
    }

    private data class MonthRow(val month: Int, val kind: String, val sales: Long, val expenses: Long)

    private fun yearRows(year: Int): List<MonthRow> = db.read {
        query(
            """select extract(month from e.entry_date)::int, e.kind,
                      coalesce(sum(case when a.category = 'REVENUE' then case when l.side = 'C' then l.amount else -l.amount end end), 0),
                      coalesce(sum(case when a.category = 'EXPENSE' then case when l.side = 'D' then l.amount else -l.amount end end), 0)
               from journal_entries e
               join journal_lines l on l.entry_id = e.id
               join accounts a on a.id = l.account_id
               where e.company_id = ? and e.deleted_at is null and e.entry_date between ? and ?
               group by 1, 2""",
            companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { MonthRow(it.getInt(1), it.getString(2), it.getLong(3), it.getLong(4)) }
    }

    // ---- 消費税 ----

    fun consumptionInputs(year: Int): ConsumptionTaxInputs = db.read {
        query("select data::text from consumption_tax_inputs where company_id = ? and year = ?", companyId, year) {
            json.decodeFromString(ConsumptionTaxInputs.serializer(), it.getString(1))
        }.singleOrNull()
    } ?: ConsumptionTaxInputs()

    fun saveConsumptionInputs(year: Int, inputs: ConsumptionTaxInputs): ConsumptionTaxInputs {
        inputs.validate()
        db.tx {
            update(
                """insert into consumption_tax_inputs (company_id, year, data) values (?, ?, ?::jsonb)
                   on conflict (company_id, year) do update set data = excluded.data, updated_at = now()""",
                companyId, year, json.encodeToString(ConsumptionTaxInputs.serializer(), inputs),
            )
        }
        return inputs
    }

    /** 非課税売上（収益の科目で税区分が非課税のもの）。課税売上割合の分母に入る */
    private fun exemptSales(year: Int): Long = db.read {
        query(
            """select coalesce(sum(case when l.side = 'C' then l.amount else -l.amount end), 0)
               from journal_lines l
               join journal_entries e on e.id = l.entry_id
               join accounts a on a.id = l.account_id
               where e.company_id = ? and e.deleted_at is null and e.entry_date between ? and ?
                 and a.category = 'REVENUE' and l.tax_code = 'NONTAX'""",
            companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
        ) { it.getLong(1) }.single()
    }

    fun consumptionTaxReturn(year: Int): ConsumptionTaxReturn {
        val method = ConsumptionTaxMethod.valueOf(reports.consumptionTaxMethod())
        val inputs = consumptionInputs(year)
        val figures = if (method.payableRatioPercent != null) {
            val sales = reports.taxableSales(year)
            ConsumptionTaxReturnCalculator.special(method, sales["SALES10"] ?: 0, sales["SALES8"] ?: 0, exemptSales(year), inputs)
        } else null
        val supported = year in ConsumptionTaxXtx.supportedYears && method == ConsumptionTaxMethod.SPECIAL_20
        val checks = buildList {
            val missing = filer().missingForEtax()
            add(
                if (missing.isEmpty()) ReturnCheck(CheckLevel.OK, "申告者の情報が入っています")
                else ReturnCheck(CheckLevel.ERROR, "申告者の情報が足りません", "e-Tax で出すには ${missing.joinToString("・")} が必要です。「所得税」のタブの申告者の情報で入力してください"),
            )
            when {
                figures == null -> add(ReturnCheck(
                    CheckLevel.ERROR, "この計算方法の申告書は作れません",
                    "会社の設定が本則課税・簡易課税のときは、確定申告書等作成コーナーで申告してください", "/company",
                ))
                method == ConsumptionTaxMethod.SPECIAL_20 && year > 2026 -> add(ReturnCheck(
                    CheckLevel.ERROR, "2割特例は令和8年分までです",
                    "個人事業者の令和9・10年分は3割特例（見込み）になります。会社の設定で計算方法を変えてください", "/company",
                ))
                method == ConsumptionTaxMethod.SPECIAL_30 && year < 2027 -> add(ReturnCheck(
                    CheckLevel.ERROR, "3割特例は令和9年分からです", "令和8年分は2割特例で計算します。会社の設定で計算方法を変えてください", "/company",
                ))
                !supported -> add(ReturnCheck(
                    CheckLevel.INFO, "この年分の e-Tax 用ファイルはまだ作れません", "数字を確定申告書等作成コーナーに入力して申告してください",
                ))
            }
            if (figures != null && inputs.basePeriodSales > 10_000_000) {
                add(ReturnCheck(CheckLevel.ERROR, "基準期間の課税売上高が1,000万円を超えています", "2年前の課税売上高が1,000万円を超える年は、2割特例・3割特例を使えません"))
            }
            if (figures != null && inputs.basePeriodSales == 0L) {
                add(ReturnCheck(CheckLevel.INFO, "基準期間（2年前）の課税売上高を確かめてください", "2年前に免税事業者だったときは、その年の売上高（税込）です。0円のときはそのままで大丈夫です"))
            }
            if (method == ConsumptionTaxMethod.SPECIAL_20) {
                add(ReturnCheck(CheckLevel.INFO, "2割特例を使えるのは、インボイス登録で課税事業者になった方です", "もともと課税事業者だった方や、簡易課税・本則課税を選んで届け出ている方は対象外です"))
            }
        }
        return ConsumptionTaxReturn(year, method, inputs, figures, supported, checks)
    }

    fun consumptionTaxXtx(year: Int, myNumber: String?): String {
        val ret = consumptionTaxReturn(year)
        val errors = ret.checks.filter { it.level == CheckLevel.ERROR }
        require(errors.isEmpty()) { errors.joinToString("\n") { "${it.title}: ${it.detail}" } }
        val figures = requireNotNull(ret.figures)
        val number = myNumber?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        val attachments = db.read {
            query("select xml from donation_certificates where company_id = ? and year = ? order by id", companyId, year) { it.getString(1) }
        }.map { DonationCertificates.parse(it).element }
        return ConsumptionTaxXtx.build(year, filer(), figures, ret.inputs, number)
    }

    private fun checks(year: Int, filer: TaxFiler, inputs: IncomeTaxInputs, blue: BlueReturnStatement, withholding: List<WithholdingRow>, result: IncomeTaxResult): List<ReturnCheck> = buildList {
        val missing = filer.missingForEtax()
        add(
            if (missing.isEmpty()) ReturnCheck(CheckLevel.OK, "申告者の情報が入っています")
            else ReturnCheck(CheckLevel.ERROR, "申告者の情報が足りません", "e-Tax で出すには ${missing.joinToString("・")} が必要です", "#filer"),
        )

        val bs = blue.balanceSheet
        val balanced = bs.totalAssetsClosing == bs.totalLiabilitiesAndCapitalClosing && bs.totalAssetsOpening == bs.totalLiabilitiesAndCapitalOpening
        add(
            if (balanced) ReturnCheck(CheckLevel.OK, "貸借対照表の左右が一致しています")
            else ReturnCheck(CheckLevel.ERROR, "貸借対照表の左右が一致しません", "期首残高を確かめてください", "/closing"),
        )

        val opening = statements.openingBalances(year).associate { it.accountId to it.amount }
        val carry = statements.carryForward(year).associate { it.accountId to it.amount }
        if (carry.isNotEmpty() && opening != carry) {
            add(ReturnCheck(CheckLevel.WARN, "期首残高が前年の期末残高と違います", "前年の帳簿を直したあと、期首残高を繰り越し直してください", "/closing"))
        } else if (carry.isNotEmpty()) {
            add(ReturnCheck(CheckLevel.OK, "期首残高は前年の期末残高と一致しています"))
        }

        val kinds = db.read {
            query(
                "select kind, count(*) from journal_entries where company_id = ? and deleted_at is null and entry_date between ? and ? group by kind",
                companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
            ) { it.getString(1) to it.getInt(2) }.toMap()
        }
        if (household.rules().isNotEmpty()) {
            add(
                if ((kinds["HOUSEHOLD"] ?: 0) > 0) ReturnCheck(CheckLevel.OK, "家事按分の仕訳を作成済みです")
                else ReturnCheck(CheckLevel.WARN, "家事按分の仕訳がまだありません", "按分ルールがあるので、年末に私用分を差し引く仕訳を作ってください", "/household"),
            )
        }
        if (fixedAssets.depreciation(year).any { it.result.depreciation > 0 }) {
            add(
                if ((kinds["DEPRECIATION"] ?: 0) > 0) ReturnCheck(CheckLevel.OK, "減価償却の仕訳を作成済みです")
                else ReturnCheck(CheckLevel.WARN, "減価償却の仕訳がまだありません", "固定資産台帳の資産を今年の経費にする仕訳を作ってください", "/closing"),
            )
        }

        if (withholding.any { it.payer == "（取引先未入力）" }) {
            add(ReturnCheck(CheckLevel.WARN, "取引先のない源泉所得税があります", "申告書第二表に支払者の名前が必要です。仕訳に取引先を入れてください", "/journal?tab=all"))
        }
        if (withholding.any { it.revenue <= 0 }) {
            add(ReturnCheck(CheckLevel.WARN, "源泉徴収された取引先の売上が見つかりません", "売上の仕訳の取引先名と、源泉所得税の仕訳の取引先名をそろえてください", "/journal?tab=all"))
        }
        if (withholding.any { it.location.isEmpty() } || inputs.salaries.any { it.payerLocation.isEmpty() }) {
            add(ReturnCheck(CheckLevel.WARN, "支払者の法人番号か所在地が入っていません", "申告書第二表「所得の内訳」に、源泉徴収した会社の法人番号（13桁）か所在地が必要です。e-Tax で送信する前のチェックで止まります", "#withholding"))
        }
        if (inputs.salaries.isNotEmpty()) {
            val notAdjusted = inputs.salaries.any { !it.yearEndAdjusted }
            add(ReturnCheck(
                CheckLevel.INFO,
                "給与と合算して計算しています（副業モード）",
                if (notAdjusted) "年末調整を受けていない給与は、給与から差し引かれた社会保険料を給与明細の1年分の合計で入れてください。生命保険料なども下の欄に入れます"
                else "年末調整で受けた生命保険料控除・地震保険料控除なども、源泉徴収票を見て下の欄に入れてください（申告書ではまとめて計算し直します）",
            ))
            if (result.incomeAdjustmentDeduction > 0) {
                add(ReturnCheck(CheckLevel.OK, "所得金額調整控除 ${"%,d".format(result.incomeAdjustmentDeduction)}円を差し引いています", "給与が850万円を超えていて、23歳未満などの扶養親族がいるためです"))
            }
            if (result.salaryIncome + result.businessIncome < 0) {
                add(ReturnCheck(CheckLevel.WARN, "給与と相殺しきれない赤字があります", "純損失の繰越しは申告書第四表が必要で、このアプリでは書き出せません。確定申告書等作成コーナーで申告してください"))
            }
        }
        val family = FamilyDeductions(year, inputs.spouse, inputs.dependents)
        family.possibleSpecificRelatives.forEach {
            add(ReturnCheck(CheckLevel.WARN, "「${it.name}」は特定親族特別控除の対象かもしれません", "19〜22歳で所得が${family.incomeLimit / 10_000}万円を超え123万円以下の親族は、このアプリでは計算しません。確定申告書等作成コーナーで申告してください", "#family"))
        }
        inputs.dependents.filter { it.income > family.incomeLimit && it !in family.possibleSpecificRelatives }.forEach {
            add(ReturnCheck(CheckLevel.INFO, "「${it.name}」は所得が${family.incomeLimit / 10_000}万円を超えるので扶養親族になりません", "", "#family"))
        }
        if (inputs.spouse != null && result.spouseDeduction == 0L && result.totalIncome > 10_000_000) {
            add(ReturnCheck(CheckLevel.INFO, "合計所得金額が1,000万円を超えるので、配偶者控除・配偶者特別控除はありません", "配偶者は住民税のために第二表に書き出します"))
        }
        if (withholding.size + inputs.salaries.size > 4) {
            add(ReturnCheck(CheckLevel.INFO, "源泉徴収の支払者が5件以上あります", "申告書第二表の欄は4行なので、4行目に「〇〇ほかN件」とまとめて書き出します"))
        }

        val noReceipt = db.read {
            query(
                """select count(*) from journal_entries e
                   where e.company_id = ? and e.deleted_at is null and e.kind = 'NORMAL' and e.import_key is null
                     and e.entry_date between ? and ?
                     and exists (select 1 from journal_lines l join accounts a on a.id = l.account_id
                                 where l.entry_id = e.id and a.category = 'EXPENSE' and l.side = 'D')
                     and not exists (select 1 from receipts r where r.entry_id = e.id and r.deleted_at is null)""",
                companyId, Date.valueOf(LocalDate.of(year, 1, 1)), Date.valueOf(LocalDate.of(year, 12, 31)),
            ) { it.getInt(1) }.single()
        }
        if (noReceipt > 0) {
            add(ReturnCheck(CheckLevel.INFO, "証憑のない経費が $noReceipt 件あります", "申告には不要ですが、7年間の保存が必要です。レシートや明細があれば添付しておきましょう", "/journal"))
        }

        if (result.refund > 0 && filer.refundAccount.isEmpty) {
            add(ReturnCheck(CheckLevel.WARN, "還付金の振込先が入っていません", "${"%,d".format(result.refund)}円が戻ってくる見込みです。申告者の情報に振込先の口座を入れてください", "#filer"))
        }
        if (inputs.blueDeductionMaximum == 650_000L) {
            add(ReturnCheck(CheckLevel.INFO, "65万円の青色申告特別控除は e-Tax で出す場合です", "紙で出すと ${if (year >= BlueDeduction.FIRST_YEAR_OF_750K) "10" else "55"}万円になります"))
        }
        add(ReturnCheck(
            CheckLevel.INFO,
            "このアプリで計算しない控除があります",
            "年金・株式・不動産などほかの所得、医療費控除、ひとり親・寡婦控除、本人の障害者控除、国外に住む家族の扶養、住宅ローン控除などがある場合は、確定申告書等作成コーナーで申告してください",
        ))
    }
}

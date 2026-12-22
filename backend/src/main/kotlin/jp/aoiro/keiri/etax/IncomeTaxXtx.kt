package jp.aoiro.keiri.etax

import jp.aoiro.keiri.db.BalanceSheetRow
import jp.aoiro.keiri.db.BlueReturnStatement
import jp.aoiro.keiri.db.DepreciationRow
import jp.aoiro.keiri.db.IncomeTaxReturn
import jp.aoiro.keiri.db.RentRow
import jp.aoiro.keiri.db.TaxFiler
import jp.aoiro.keiri.domain.DepreciationCalculator
import jp.aoiro.keiri.domain.DepreciationMethod
import jp.aoiro.keiri.domain.Disability
import jp.aoiro.keiri.domain.FamilyDeductions
import jp.aoiro.keiri.domain.PremiumItem
import jp.aoiro.keiri.domain.SalarySlip
import jp.aoiro.keiri.domain.WithholdingRow
import java.time.LocalDate

/**
 * 所得税及び復興特別所得税の確定申告（手続 RKO0010）の e-Tax データ（.xtx）を作る。
 * 中身は 申告書第一表・第二表（KOA020）と 青色申告決算書・一般用（KOA210）。
 * e-Taxソフト(WEB版) の「作成済みデータの利用」で読み込み、マイナンバーカードで署名して送信する。
 *
 * 要素の順番・桁数は国税庁の XML スキーマ（令和8年分）に合わせてある。テストでスキーマ検証している。
 */
object IncomeTaxXtx {
    const val PROCEDURE = "RKO0010"
    const val PROCEDURE_VERSION = "26.0.0"
    const val KOA020_VERSION = "24.0"
    const val KOA210_VERSION = "12.0"
    const val IT_VERSION = "1.5"
    const val SOFT_NAME = "aoiro-keiri"

    /** このスキーマが対象とする年分 */
    val supportedYears = 2026..2026

    private const val NS_SHOTOKU = "http://xml.e-tax.nta.go.jp/XSD/shotoku"
    private const val NS_GENERAL = "http://xml.e-tax.nta.go.jp/XSD/general"

    /**
     * @param statementLines 勘定科目 id → 決算書の表示行（貸借対照表の行の振り分けに使う）
     * @param myNumber マイナンバー（12桁）。保存はしないので書き出しのときだけ受け取る
     */
    fun build(
        ret: IncomeTaxReturn,
        blue: BlueReturnStatement,
        statementLines: Map<Int, String>,
        myNumber: String?,
        familyNumbers: Map<String, String> = emptyMap(),
        today: LocalDate = LocalDate.now(),
        /** 第三者作成の証明書（寄附金控除の証明書の XML 要素。署名ごとそのまま入れる） */
        attachments: List<String> = emptyList(),
    ): String {
        require(ret.year in supportedYears) { "e-Tax の書き出しは令和8年分（2026年分）に対応しています" }
        val missing = ret.filer.missingForEtax()
        require(missing.isEmpty()) { "申告者の情報が足りません: ${missing.joinToString("・")}" }
        require(myNumber == null || myNumber.matches(Regex("\\d{12}"))) { "マイナンバーは12桁の数字です" }
        require(familyNumbers.values.all { it.matches(Regex("\\d{12}")) }) { "家族のマイナンバーは12桁の数字です" }
        val f = ret.filer

        val data = El("DATA").attr("xmlns", NS_SHOTOKU).attr("xmlns:gen", NS_GENERAL).attr("id", "DATA")
        data.el(PROCEDURE) {
            attr("VR", PROCEDURE_VERSION)
            attr("id", PROCEDURE)
            catalog(listOf("KOA020-1", "KOA210-1"), attachments.map { attachmentId(it) })
            el("CONTENTS") {
                attr("id", "CONTENTS")
                it(this, f, ret.year, myNumber)
                koa020(this, ret, myNumber != null, familyNumbers, today)
                koa210(this, ret, blue, statementLines, today)
                if (attachments.isNotEmpty()) el("TENPU") {
                    attr("id", "TENPU")
                    attachments.forEach { raw(it) }
                }
            }
        }
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        data.write(sb)
        return sb.append('\n').toString()
    }

    fun fileName(year: Int) = "shotoku_${year}.xtx"

    private fun attachmentId(xml: String): String =
        Regex("""^<[^>]*?\sid="([^"]+)"""").find(xml)?.groupValues?.get(1) ?: error("添付する証明書に id がありません")

    // ---- IT部（納税者の基本情報。帳票からは IDREF で参照する） ----

    private fun it(parent: El, f: TaxFiler, year: Int, myNumber: String?) = parent.el("IT") {
        attr("VR", IT_VERSION)
        attr("id", "IT")
        el("ZEIMUSHO") {
            attr("ID", "ZEIMUSHO")
            text("gen:zeimusho_CD", f.taxOfficeCode)
            text("gen:zeimusho_NM", f.taxOfficeName)
        }
        leaf("NOZEISHA_ID", f.etaxUserId, "ID" to "NOZEISHA_ID")
        if (myNumber != null) el("NOZEISHA_BANGO") { attr("ID", "NOZEISHA_BANGO"); text("gen:kojinbango", myNumber) }
        leaf("NOZEISHA_NM_KN", etaxText(f.nameKana, 60), "ID" to "NOZEISHA_NM_KN")
        leaf("NOZEISHA_NM", etaxText(f.name, 30), "ID" to "NOZEISHA_NM")
        if (f.zipCode.length == 7) zip("NOZEISHA_ZIP", f.zipCode, "NOZEISHA_ZIP")
        leaf("NOZEISHA_ADR", etaxText(f.address, 60), "ID" to "NOZEISHA_ADR")
        leaf("ICHIGATSUIPPI_ADR", etaxText(f.jan1Address.ifEmpty { f.address }, 60), "ID" to "ICHIGATSUIPPI_ADR")
        if (f.tradeName.isNotEmpty()) leaf("NOZEISHA_YAGO", etaxText(f.tradeName, 30), "ID" to "NOZEISHA_YAGO")
        if (f.phone.isNotEmpty()) tel("NOZEISHA_TEL", f.phone, "NOZEISHA_TEL")
        yymmdd("BIRTHDAY", LocalDate.parse(f.birthDate!!), "BIRTHDAY")
        if (f.occupation.isNotEmpty()) leaf("SHOKUGYO", etaxText(f.occupation, 20), "ID" to "SHOKUGYO")
        val acc = f.refundAccount
        if (!acc.isEmpty) el("KANPU_KINYUKIKAN") {
            attr("ID", "KANPU_KINYUKIKAN")
            if (acc.isYucho) {
                text("gen:kigobango1", acc.yuchoSymbol)
                text("gen:kigobango2", acc.yuchoNumber)
            } else {
                leaf("gen:kinyukikan_NM", etaxText(acc.bankName, 15), "kinyukikan_KB" to acc.bankKind.toString())
                leaf("gen:shiten_NM", etaxText(acc.branchName, 15), "shiten_KB" to acc.branchKind.toString())
                text("gen:yokin", acc.accountType.toString())
                text("gen:koza", acc.accountNumber)
            }
        }
        el("TETSUZUKI") {
            attr("ID", "TETSUZUKI")
            text("procedure_CD", PROCEDURE)
            text("procedure_NM", "所得税及び復興特別所得税申告")
        }
        yy("NENBUN", year, "NENBUN")
        el("SHINKOKU_KBN") {
            attr("ID", "SHINKOKU_KBN")
            text("kubun_CD", "1")
            text("kubun_NM", "確定")
        }
    }

    // ---- 申告書 第一表・第二表 ----

    private fun koa020(parent: El, ret: IncomeTaxReturn, hasMyNumber: Boolean, familyNumbers: Map<String, String>, today: LocalDate) = parent.el("KOA020") {
        formAttributes(KOA020_VERSION, "KOA020-1", ret.filer, today)
        val f = ret.filer
        val r = ret.result
        el("KOA020-1") {
            attr("page", "1")
            el("ABA00000") {
                ref("ABA00010", "NENBUN")
                ref("ABA00020", "SHINKOKU_KBN")
                ref("ABA00030", "ZEIMUSHO")
                el("ABA00050") {
                    el("ABA00060") {
                        if (f.zipCode.length == 7) ref("ABA00080", "NOZEISHA_ZIP")
                        ref("ABA00090", "NOZEISHA_ADR")
                    }
                    el("ABA00100") {
                        // 申告する年の1月1日（＝年分の翌年）の住所
                        yy("ABA00110", ret.year + 1)
                        ref("ABA00120", "ICHIGATSUIPPI_ADR")
                    }
                    if (hasMyNumber) ref("ABA00125", "NOZEISHA_BANGO")
                    ref("ABA00130", "NOZEISHA_NM_KN")
                    ref("ABA00140", "NOZEISHA_NM")
                    if (f.occupation.isNotEmpty()) ref("ABA00160", "SHOKUGYO")
                    if (f.tradeName.isNotEmpty()) ref("ABA00170", "NOZEISHA_YAGO")
                    ref("ABA00200", "BIRTHDAY")
                    if (f.phone.isNotEmpty()) ref("ABA00220", "NOZEISHA_TEL")
                    el("ABA00230") { kubun("ABA00240", 1) }
                }
            }
            el("ABB00000") {
                el("ABB00010") {
                    el("ABB00020") { amount("ABB00030", r.businessRevenue) }
                    if (r.salaryRevenue > 0) {
                        // 区分: 所得金額調整控除（子ども・特別障害者等）を受けるときは 1
                        if (r.incomeAdjustmentDeduction > 0) text("ABB00075", "1")
                        amount("ABB00080", r.salaryRevenue)
                    }
                }
                el("ABB00270") {
                    el("ABB00280") { amount("ABB00300", r.businessIncome) }
                    if (r.salaryRevenue > 0) amount("ABB00370", r.salaryIncome)
                    amount("ABB00410", r.totalIncome)
                }
                el("ABB00420") {
                    amountIfNonZero("ABB00450", r.socialInsuranceDeduction)
                    amountIfNonZero("ABB00460", r.smallBusinessMutualAidDeduction)
                    amountIfNonZero("ABB00470", r.lifeInsuranceDeduction)
                    amountIfNonZero("ABB00480", r.earthquakeInsuranceDeduction)
                    amountIfNonZero("ABB00490", r.donationDeduction)
                    amountIfNonZero("ABB00510", r.disabilityDeduction)
                    if (r.spouseSpecial) text("ABB00515", "1")
                    amountIfNonZero("ABB00520", r.spouseDeduction)
                    amountIfNonZero("ABB00540", r.dependentDeduction)
                    amount("ABB00550", r.basicDeduction)
                    amount("ABB00555", r.subtotalDeductions)
                    amount("ABB00560", r.totalDeductions)
                }
                el("ABB00570") {
                    amount("ABB00580", r.taxableIncome)
                    amount("ABB00590", r.incomeTax)
                    amount("ABB00670", r.incomeTaxAfterCredits)
                    amount("ABB01010", r.incomeTaxAfterCredits)
                    amount("ABB01020", r.reconstructionTax)
                    amount("ABB01030", r.totalIncomeTax)
                    amountIfNonZero("ABB00710", r.withholdingTax)
                    amount("ABB00720", r.declaredTax)
                    amountIfNonZero("ABB00730", r.prepaidTax)
                    el("ABB00740") {
                        if (r.refund > 0) amount("ABB00760", r.refund) else amount("ABB00750", r.taxDue)
                    }
                }
                el("ABB00770") {
                    amount("ABB00775", r.totalIncome)
                    if (r.spouseDeduction > 0) amount("ABB00780", ret.inputs.spouse?.income ?: 0)
                    amountIfNonZero("ABB00800", r.blueDeduction)
                }
                if (r.refund > 0 && !f.refundAccount.isEmpty) el("ABB00940") { ref("ABB00950", "KANPU_KINYUKIKAN") }
            }
        }
        el("KOA020-2") {
            attr("page", "1")
            el("ABC00000") {
                ref("ABC00010", "NENBUN")
                ref("ABC00015", "SHINKOKU_KBN")
                el("ABC00020") {
                    ref("ABC00040", "NOZEISHA_ADR")
                    if (f.tradeName.isNotEmpty()) ref("ABC00050", "NOZEISHA_YAGO")
                    ref("ABC00060", "NOZEISHA_NM_KN")
                    ref("ABC00070", "NOZEISHA_NM")
                }
            }
            val incomeRows = incomeRows(ret)
            if (incomeRows.isNotEmpty()) el("ABD00000") {
                incomeRows.forEach { w ->
                    el("ABD00010") {
                        text("ABD00020", w.kind)
                        text("ABD00025", w.item)
                        if (w.location.isNotEmpty()) text("ABD00030", etaxText(w.location, 100))
                        text("ABD00040", etaxText(w.payer, 30))
                        amount("ABD00050", w.revenue)
                        amount("ABD00060", w.withheld)
                    }
                }
                amount("ABD00070", r.withholdingTax)
            }
            group("ABH00000") {
                val salaries = ret.inputs.salaries
                val premiums = premiumRows(salaryPremiums(salaries) + ret.inputs.socialInsurance.map { PremiumRow(it.kind, it.amount) }, ret.inputs.smallBusinessMutualAid)
                group("ABH00110") {
                    premiums.forEach { p ->
                        el("ABH00120") {
                            text("ABH00130", etaxText(p.kind, 10))
                            amount("ABH00140", p.amount)
                            // 給与がある人は「うち年末調整等以外」も書く（年末調整で控除済みの分を除いた額）
                            if (salaries.isNotEmpty()) amount("ABH00580", p.outsideYearEnd)
                        }
                    }
                }
                // 生命保険料・地震保険料: 年末調整を受けた給与がなければ、全額が「年末調整等以外」
                val noYearEnd = salaries.isNotEmpty() && salaries.none { it.yearEndAdjusted }
                val life = ret.inputs.lifeInsurance
                group("ABH00210") {
                    amountText("ABH00215", life.newGeneral)
                    if (noYearEnd) amountText("ABH00217", life.newGeneral)
                    amountText("ABH00220", life.oldGeneral)
                    if (noYearEnd) amountText("ABH00222", life.oldGeneral)
                    amountText("ABH00225", life.newPension)
                    if (noYearEnd) amountText("ABH00227", life.newPension)
                    amountText("ABH00230", life.oldPension)
                    if (noYearEnd) amountText("ABH00232", life.oldPension)
                    amountText("ABH00235", life.careMedical)
                    if (noYearEnd) amountText("ABH00237", life.careMedical)
                }
                val quake = ret.inputs.earthquakeInsurance
                group("ABH00240") {
                    amountText("ABH00250", quake.earthquake)
                    if (noYearEnd) amountText("ABH00255", quake.earthquake)
                    amountText("ABH00260", quake.oldLongTerm)
                    if (noYearEnd) amountText("ABH00265", quake.oldLongTerm)
                }
                val donations = ret.allDonations.filter { it.amount > 0 }
                if (donations.isNotEmpty()) el("ABH00270") {
                    // 申告書の欄は1つなので、2件以上は「〇〇ほかN件」と合計にする
                    val first = donations.first()
                    if (donations.size == 1 && first.address.isNotEmpty()) text("ABH00280", etaxText(first.address, 60))
                    text("ABH00290", etaxText(if (donations.size == 1) first.name else "${first.name.take(20)}ほか${donations.size - 1}件", 30))
                    amount("ABH00300", donations.sumOf { it.amount })
                }
            }
            family(this, ret, familyNumbers)
            el("ABI00000") {
                kubun("ABI00010", ret.inputs.residentTaxCollection)
                // 別居の配偶者・親族の氏名と住所（欄は1つなので最初の1人）
                val apart = listOfNotNull(ret.inputs.spouse?.let { it.name to it.address }.takeIf { ret.inputs.spouse?.livingTogether == false }) +
                    ret.inputs.dependents.filter { !it.livingTogether }.map { it.name to it.address }
                apart.firstOrNull { it.second.isNotBlank() }?.let { (name, address) ->
                    el("ABI00020") {
                        text("ABI00030", etaxText(name, 30))
                        text("ABI00040", etaxText(address, 60))
                    }
                }
                if (ret.hometownDonations > 0) el("ABI00080") { el("ABI00230") { amount("ABI00240", ret.hometownDonations) } }
            }
        }
    }

    /** 第二表「配偶者や親族に関する事項」。区分は 1 = 該当のときだけ書く */
    private fun family(parent: El, ret: IncomeTaxReturn, numbers: Map<String, String>) {
        val fam = FamilyDeductions(ret.year, ret.inputs.spouse, ret.inputs.dependents)
        val adjustment = ret.result.incomeAdjustmentDeduction > 0
        val sp = ret.inputs.spouse?.takeIf { fam.spouseIsDependent || ret.result.spouseDeduction > 0 }
        val deps = fam.qualifiedDependents
        if (sp == null && deps.isEmpty()) return
        parent.el("ABY00000") {
            if (sp != null) el("ABY00010") {
                text("ABY00020", etaxText(sp.name, 30))
                numbers["spouse"]?.let { n -> el("ABY00030") { text("gen:kojinbango", n) } }
                yymmdd("ABY00040", LocalDate.parse(sp.birthDate))
                disability(this, sp.disability, "ABY00050", "ABY00060", "ABY00070")
                // 住民税: 合計所得1,000万円超で配偶者控除がない同一生計配偶者は「同一」、別居なら「別居」
                val same = fam.spouseIsDependent && ret.result.spouseDeduction == 0L
                if (same || !sp.livingTogether) el("ABY00110") {
                    if (same) kubun("ABY00120", 1)
                    if (!sp.livingTogether) kubun("ABY00130", 1)
                }
                if (adjustment && fam.spouseIsDependent && sp.disability == Disability.SPECIAL) kubun("ABY00133", 1)
            }
            deps.forEach { d ->
                val index = ret.inputs.dependents.indexOf(d)
                val age = fam.age(d.birthDate)
                el("ABY00150") {
                    text("ABY00160", etaxText(d.name, 30))
                    numbers["dependent-$index"]?.let { n -> el("ABY00170") { text("gen:kojinbango", n) } }
                    text("ABY00180", etaxText(d.relation, 5))
                    yymmdd("ABY00190", LocalDate.parse(d.birthDate))
                    disability(this, d.disability, "ABY00200", "ABY00210", "ABY00220")
                    if (age < 16 || !d.livingTogether) el("ABY00260") {
                        if (age < 16) kubun("ABY00270", 1)
                        if (!d.livingTogether) kubun("ABY00280", 1)
                    }
                    // その他: 1 = 所得金額調整控除の対象（23歳未満・特別障害者）
                    if (adjustment && (age < 23 || d.disability == Disability.SPECIAL)) kubun("ABY00283", 1)
                }
            }
        }
    }

    private fun disability(parent: El, d: Int, group: String, ordinary: String, special: String) {
        if (d == Disability.NONE) return
        parent.el(group) { kubun(if (d == Disability.SPECIAL) special else ordinary, 1) }
    }

    /** 第二表の保険料の1行。outsideYearEnd は「うち年末調整等以外」 */
    internal data class PremiumRow(val kind: String, val amount: Long, val outsideYearEnd: Long = amount)

    /** 給与から差し引かれた社会保険料（年末調整を受けた分は「年末調整等以外」に入らない） */
    internal fun salaryPremiums(salaries: List<SalarySlip>): List<PremiumRow> =
        salaries.filter { it.socialInsurance > 0 }.map {
            if (it.yearEndAdjusted) PremiumRow("源泉徴収票のとおり", it.socialInsurance, 0)
            else PremiumRow("給与天引き分", it.socialInsurance)
        }

    /** 社会保険料・小規模企業共済等掛金の明細（合わせて3行まで）。入りきらなければ種類ごとに1行にまとめる */
    internal fun premiumRows(social: List<PremiumRow>, smallBusiness: List<PremiumItem>): List<PremiumRow> {
        val s = social.filter { it.amount > 0 }
        val b = smallBusiness.filter { it.amount > 0 }.map { PremiumRow(it.kind, it.amount) }
        if (s.size + b.size <= 3) return s + b
        fun merge(items: List<PremiumRow>, label: String) =
            if (items.size <= 1) items else listOf(PremiumRow(label, items.sumOf { it.amount }, items.sumOf { it.outsideYearEnd }))
        val merged = merge(s, "社会保険料") + merge(b, "小規模共済等")
        return if (merged.size <= 3) merged else merged.take(3)
    }

    /** 第二表「所得の内訳」の1行 */
    internal data class IncomeRow(val kind: String, val item: String, val location: String, val payer: String, val revenue: Long, val withheld: Long)

    /** 給与（源泉徴収票）と源泉徴収された報酬。欄は4行なので、入りきらない分は4行目に「〇〇ほかN件」とまとめる */
    internal fun incomeRows(ret: IncomeTaxReturn): List<IncomeRow> {
        val rows = ret.inputs.salaries.filter { it.revenue > 0 }.map { IncomeRow("給与", "給料", it.payerLocation, it.payer, it.revenue, it.withheld) } +
            ret.withholding.map { IncomeRow("事業", "営業等", it.location, it.payer, it.revenue, it.withheld) }
        return limitRows(rows, 4) { rest ->
            val first = rest.first()
            val sameKind = rest.all { it.kind == first.kind }
            IncomeRow(
                if (sameKind) first.kind else "事業等",
                if (sameKind) first.item else "",
                "",
                "${first.payer.take(20)}ほか${rest.size - 1}件",
                rest.sumOf { it.revenue },
                rest.sumOf { it.withheld },
            )
        }
    }

    // ---- 青色申告決算書（一般用） ----

    private val expenseTags = linkedMapOf(
        "租税公課" to "AMF00190", "荷造運賃" to "AMF00200", "水道光熱費" to "AMF00210", "旅費交通費" to "AMF00220",
        "通信費" to "AMF00230", "広告宣伝費" to "AMF00240", "接待交際費" to "AMF00250", "損害保険料" to "AMF00260",
        "修繕費" to "AMF00270", "消耗品費" to "AMF00280", "減価償却費" to "AMF00290", "福利厚生費" to "AMF00300",
        "給料賃金" to "AMF00310", "外注工賃" to "AMF00320", "利子割引料" to "AMF00330", "地代家賃" to "AMF00340",
        "貸倒金" to "AMF00350",
    )

    /** 貸借対照表の資産の行 → (期首, 期末) のタグ */
    private val assetTags = mapOf(
        "現金" to ("AMG00060" to "AMG00260"), "当座預金" to ("AMG00070" to "AMG00270"),
        "定期預金" to ("AMG00080" to "AMG00280"), "その他の預金" to ("AMG00090" to "AMG00290"),
        "普通預金" to ("AMG00090" to "AMG00290"), "受取手形" to ("AMG00100" to "AMG00300"),
        "売掛金" to ("AMG00110" to "AMG00310"), "有価証券" to ("AMG00120" to "AMG00320"),
        "棚卸資産" to ("AMG00130" to "AMG00330"), "前払金" to ("AMG00140" to "AMG00340"),
        "貸付金" to ("AMG00150" to "AMG00350"), "建物" to ("AMG00160" to "AMG00360"),
        "建物附属設備" to ("AMG00170" to "AMG00370"), "機械装置" to ("AMG00180" to "AMG00380"),
        "車両運搬具" to ("AMG00190" to "AMG00390"), "工具 器具 備品" to ("AMG00200" to "AMG00400"),
        "工具器具備品" to ("AMG00200" to "AMG00400"), "土地" to ("AMG00210" to "AMG00410"),
    )

    private val liabilityTags = mapOf(
        "支払手形" to ("AMG00510" to "AMG00640"), "買掛金" to ("AMG00520" to "AMG00650"),
        "借入金" to ("AMG00530" to "AMG00660"), "未払金" to ("AMG00540" to "AMG00670"),
        "前受金" to ("AMG00550" to "AMG00680"), "預り金" to ("AMG00560" to "AMG00690"),
        "貸倒引当金" to ("AMG00580" to "AMG00710"),
    )

    private fun koa210(parent: El, ret: IncomeTaxReturn, blue: BlueReturnStatement, lines: Map<Int, String>, today: LocalDate) = parent.el("KOA210") {
        formAttributes(KOA210_VERSION, "KOA210-1", ret.filer, today)
        val f = ret.filer
        el("KOA210-1") {
            attr("page", "1")
            ref("AMA00000", "NENBUN")
            el("AMB00000") {
                text("AMB00010", etaxText(f.address, 60))
                el("AMB00020") {
                    ref("AMB00030", "NOZEISHA_NM_KN")
                    ref("AMB00040", "NOZEISHA_NM")
                }
                if (f.businessAddress.isNotEmpty()) text("AMB00050", etaxText(f.businessAddress, 60))
                if (f.phone.isNotEmpty()) el("AMB00060") { tel("AMB00070", f.phone) }
                if (f.occupation.isNotEmpty()) ref("AMB00090", "SHOKUGYO")
                if (f.tradeName.isNotEmpty()) ref("AMB00100", "NOZEISHA_YAGO")
            }
            el("AMF00000") {
                el("AMF00010") {
                    el("AMF00020") {
                        mmdd("AMF00030", 1, 1)
                        mmdd("AMF00040", 12, 31)
                    }
                    el("AMF00090") {
                        val revenue = blue.sales + blue.miscIncome
                        amount("AMF00100", revenue)
                        el("AMF00110") {
                            amount("AMF00120", 0)
                            amount("AMF00130", blue.purchases)
                            amount("AMF00140", blue.purchases)
                            amount("AMF00150", 0)
                            amount("AMF00160", blue.purchases)
                        }
                        amount("AMF00170", blue.grossProfit)
                        el("AMF00180") {
                            val byLabel = blue.expenses.groupBy { it.label }.mapValues { (_, v) -> v.sumOf { it.amount } }
                            expenseTags.forEach { (label, tag) -> byLabel[label]?.let { amountIfNonZero(tag, it) } }
                            // 決算書にない科目は「追加科目」（6行まで）。入りきらない分は雑費に足す
                            val extra = byLabel.filterKeys { it !in expenseTags && it != "雑費" }.filterValues { it != 0L }.toList()
                            val shown = extra.take(6)
                            shown.forEach { (label, amt) ->
                                el("AMF00355") {
                                    text("AMF00060", etaxText(label, 10))
                                    amount("AMF00360", amt)
                                }
                            }
                            val misc = (byLabel["雑費"] ?: 0) + extra.drop(6).sumOf { it.second }
                            amountIfNonZero("AMF00370", misc)
                            amount("AMF00380", blue.totalExpenses)
                        }
                        amount("AMF00390", blue.grossProfit - blue.totalExpenses)
                        amount("AMF00500", blue.incomeBeforeBlueDeduction)
                        amount("AMF00510", blue.blueDeduction)
                        amount("AMF00530", blue.income)
                    }
                }
            }
        }
        el("KOA210-2") {
            attr("page", "1")
            el("AMF00580") {
                blue.monthly.sortedBy { it.month }.forEach { m ->
                    val base = 590 + (m.month - 1) * 30
                    el(tag(base)) {
                        amount(tag(base + 10), m.sales)
                        amount(tag(base + 20), m.purchases)
                    }
                }
                amountIfNonZero("AMF00960", blue.miscIncome)
                el("AMF00970") {
                    amount("AMF00980", blue.sales + blue.miscIncome)
                    amount("AMF00990", blue.purchases)
                }
            }
            rentRows(blue.rent).forEach { rr ->
                el("AMF02120") {
                    el("AMF02130") { text("AMF02150", etaxText(rr.partner, 30)) }
                    el("AMF02170") { amount("AMF02200", rr.total) }
                    amount("AMF02210", rr.deductible)
                }
            }
            el("AMF01500") {
                amount("AMF01520", blue.incomeBeforeBlueDeduction)
                val base = blue.incomeBeforeBlueDeduction.coerceAtLeast(0)
                if (blue.blueDeductionMaximum >= 550_000) {
                    el("AMF01530") {
                        amount("AMF01540", minOf(blue.blueDeductionMaximum, base))
                        amount("AMF01550", blue.blueDeduction)
                    }
                } else {
                    el("AMF01560") {
                        amount("AMF01570", minOf(blue.blueDeductionMaximum, base))
                        amount("AMF01580", blue.blueDeduction)
                    }
                }
            }
        }
        el("KOA210-3") {
            attr("page", "1")
            ref("AMK00000", "NENBUN")
            el("AML00000") {
                ref("AML00010", "NOZEISHA_NM_KN")
                ref("AML00020", "NOZEISHA_NM")
            }
            if (blue.depreciation.isNotEmpty()) el("AMF01590") {
                depreciationRows(blue.depreciation, ret.year).forEach { d ->
                    el("AMF01600") {
                        text("AMF01610", etaxText(d.name, 16))
                        d.acquired?.let { yymm("AMF01630", it) }
                        amount("AMF01640", d.cost)
                        amount("AMF01650", d.cost)
                        d.method?.let { text("AMF01660", it) }
                        d.usefulLife?.let { text("AMF01670", it.toString()) }
                        d.rate?.let { r -> el("AMF01680") { text("AMF01690", r) } }
                        d.months?.let { text("AMF01720", it.toString()) }
                        amount("AMF01730", d.depreciation)
                        amount("AMF01750", d.depreciation)
                        d.businessRatio?.let { text("AMF01760", it) }
                        amount("AMF01770", d.deductible)
                        amount("AMF01780", d.closing)
                    }
                }
                el("AMF01800") {
                    amount("AMF01810", blue.depreciation.sumOf { it.result.depreciation })
                    amount("AMF01830", blue.depreciation.sumOf { it.result.depreciation })
                    amount("AMF01840", blue.depreciation.sumOf { it.result.deductible })
                    amount("AMF01850", blue.depreciation.sumOf { it.result.closingBookValue })
                }
            }
        }
        el("KOA210-4") {
            attr("page", "1")
            el("AMG00000") {
                yymmdd("AMG00010", LocalDate.of(ret.year, 12, 31))
                val bs = blue.balanceSheet
                el("AMG00020") {
                    val (known, extra) = splitRows(bs.assets, lines, assetTags.keys + "事業主貸")
                    foldRows(extra, 5).forEach { (label, row) ->
                        el("AMG00025") {
                            text("AMG00030", etaxText(label, 10))
                            amount("AMG00220", row.first)
                            amount("AMG00420", row.second)
                        }
                    }
                    el("AMG00040") {
                        mmdd("AMG00050", 1, 1)
                        writeLines(known, assetTags, opening = true)
                        amount("AMG00230", bs.totalAssetsOpening)
                    }
                    el("AMG00240") {
                        mmdd("AMG00250", 12, 31)
                        writeLines(known, assetTags, opening = false)
                        amountIfNonZero("AMG00430", known["事業主貸"]?.second ?: 0)
                        amount("AMG00440", bs.totalAssetsClosing)
                    }
                }
                el("AMG00450") {
                    val (known, extra) = splitRows(bs.liabilities, lines, liabilityTags.keys + "事業主借")
                    group("AMG00460") {
                        foldRows(extra, 7).forEach { (label, row) ->
                            el("AMG00465") {
                                text("AMG00470", etaxText(label, 10))
                                amount("AMG00570", row.first)
                                amount("AMG00700", row.second)
                            }
                        }
                    }
                    el("AMG00490") {
                        mmdd("AMG00500", 1, 1)
                        writeLines(known, liabilityTags, opening = true)
                        amount("AMG00600", bs.capitalOpening)
                        amount("AMG00610", bs.totalLiabilitiesAndCapitalOpening)
                    }
                    el("AMG00620") {
                        mmdd("AMG00630", 12, 31)
                        writeLines(known, liabilityTags, opening = false)
                        amountIfNonZero("AMG00730", known["事業主借"]?.second ?: 0)
                        amount("AMG00740", bs.capitalClosing)
                        amount("AMG00750", bs.incomeBeforeBlueDeduction)
                        amount("AMG00760", bs.totalLiabilitiesAndCapitalClosing)
                    }
                }
            }
        }
    }

    private fun tag(n: Int) = "AMF%05d".format(n)

    private fun El.formAttributes(version: String, id: String, f: TaxFiler, today: LocalDate) {
        attr("VR", version)
        attr("id", id)
        attr("page", "1")
        attr("softNM", SOFT_NAME)
        attr("sakuseiNM", f.name)
        attr("sakuseiDay", today.toString())
    }

    /** 生命保険料など string(15) で持つ欄。0 のときは書かない */
    private fun El.amountText(name: String, value: Long) {
        if (value > 0) text(name, value.toString())
    }

    /** 決算書の行ごとに (期首, 期末) を合計し、定型の行とそれ以外（追加科目）に分ける */
    private fun splitRows(
        rows: List<BalanceSheetRow>,
        lines: Map<Int, String>,
        fixed: Set<String>,
    ): Pair<Map<String, Pair<Long, Long>>, List<Pair<String, Pair<Long, Long>>>> {
        val grouped = rows.groupBy { lines[it.accountId] ?: it.name }
            .mapValues { (_, v) -> v.sumOf { it.opening } to v.sumOf { it.closing } }
            .filterValues { it.first != 0L || it.second != 0L }
        val known = grouped.filterKeys { it in fixed }
        val extra = grouped.filterKeys { it !in fixed }.toList()
        return known to extra
    }

    private fun El.writeLines(known: Map<String, Pair<Long, Long>>, tags: Map<String, Pair<String, String>>, opening: Boolean) {
        // 同じタグに複数の表示行が対応することがある（普通預金 → その他の預金）ので、タグごとに足してからタグ順に書く
        val sums = sortedMapOf<String, Long>()
        known.forEach { (label, v) ->
            val t = tags[label] ?: return@forEach
            val key = if (opening) t.first else t.second
            sums[key] = (sums[key] ?: 0) + if (opening) v.first else v.second
        }
        sums.forEach { (t, amt) -> amountIfNonZero(t, amt) }
    }

    /** 貸借対照表の追加科目は欄の数まで。入りきらない科目は最後の行に「その他」としてまとめ、合計を合わせる */
    internal fun foldRows(rows: List<Pair<String, Pair<Long, Long>>>, max: Int): List<Pair<String, Pair<Long, Long>>> =
        limitRows(rows, max) { rest -> "その他" to (rest.sumOf { it.second.first } to rest.sumOf { it.second.second }) }

    /** 地代家賃の内訳は2行まで。3件以上は2行目に「〇〇ほかN件」とまとめる */
    internal fun rentRows(rows: List<RentRow>): List<RentRow> =
        limitRows(rows.filter { it.total != 0L || it.deductible != 0L }, 2) { rest ->
            RentRow("${rest.first().partner.take(20)}ほか${rest.size - 1}件", rest.sumOf { it.total }, rest.sumOf { it.deductible })
        }

    data class DepreciationLine(
        val name: String,
        val acquired: LocalDate?,
        val cost: Long,
        val method: String?,
        val usefulLife: Int?,
        val rate: String?,
        val months: Int?,
        val depreciation: Long,
        val businessRatio: String?,
        val deductible: Long,
        val closing: Long,
    )

    /** 減価償却の明細は7行まで。8件以上は7行目に「その他N件」とまとめる */
    internal fun depreciationRows(rows: List<DepreciationRow>, year: Int): List<DepreciationLine> {
        val lines = rows.map { d ->
            val a = d.asset
            val start = LocalDate.parse(a.serviceStart)
            val disposed = a.disposedOn?.let { LocalDate.parse(it) }
            val months = run {
                val from = if (start.year == year) start.monthValue else 1
                val to = if (disposed != null && disposed.year == year) disposed.monthValue else 12
                (to - from + 1).coerceIn(0, 12)
            }
            DepreciationLine(
                name = a.name,
                acquired = LocalDate.parse(a.acquiredOn),
                cost = a.cost,
                method = when (a.method) {
                    DepreciationMethod.STRAIGHT_LINE -> "定額法"
                    DepreciationMethod.LUMP_SUM_3Y -> "一括償却"
                    DepreciationMethod.SMALL_AMOUNT -> "少額特例"
                },
                usefulLife = if (a.method == DepreciationMethod.STRAIGHT_LINE) a.usefulLife else null,
                rate = if (a.method == DepreciationMethod.STRAIGHT_LINE)
                    "%d.%03d".format(DepreciationCalculator.straightLineRate1000(a.usefulLife) / 1000, DepreciationCalculator.straightLineRate1000(a.usefulLife) % 1000)
                else null,
                months = if (a.method == DepreciationMethod.STRAIGHT_LINE) months else null,
                depreciation = d.result.depreciation,
                businessRatio = "%d".format(a.businessRatio),
                deductible = d.result.deductible,
                closing = d.result.closingBookValue,
            )
        }
        return limitRows(lines, 7) { rest ->
            DepreciationLine(
                name = "その他${rest.size}件", acquired = null, cost = rest.sumOf { it.cost }, method = null, usefulLife = null,
                rate = null, months = null, depreciation = rest.sumOf { it.depreciation }, businessRatio = null,
                deductible = rest.sumOf { it.deductible }, closing = rest.sumOf { it.closing },
            )
        }
    }

    /** max 行に収める。超えたら最後の1行に残りをまとめる */
    internal fun <T> limitRows(rows: List<T>, max: Int, merge: (List<T>) -> T): List<T> =
        if (rows.size <= max) rows else rows.take(max - 1) + merge(rows.drop(max - 1))
}

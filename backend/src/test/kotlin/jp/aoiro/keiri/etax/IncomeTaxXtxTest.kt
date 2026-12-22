package jp.aoiro.keiri.etax

import jp.aoiro.keiri.db.*
import jp.aoiro.keiri.domain.*
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.StringReader
import java.time.LocalDate
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory
import kotlin.test.*

class IncomeTaxXtxTest {
    private val filer = TaxFiler(
        name = "青色 太郎",
        nameKana = "アオイロ　タロウ",
        birthDate = "1985-04-01",
        phone = "03-1234-5678",
        zipCode = "1500002",
        address = "東京都渋谷区渋谷1-1-1",
        businessAddress = "東京都渋谷区渋谷2-2-2",
        occupation = "ソフトウェア開発",
        tradeName = "あおいろ開発",
        taxOfficeCode = "01141",
        taxOfficeName = "渋谷",
        etaxUserId = "1234567890123456",
        refundAccount = RefundAccount(bankName = "みずほ", branchName = "渋谷", accountNumber = "1234567"),
    )

    private val lines = mapOf(1 to "現金", 2 to "普通預金", 3 to "売掛金", 4 to "工具 器具 備品", 5 to "事業主貸", 6 to "事業主貸", 7 to "未払金", 8 to "事業主借", 9 to "ソフトウェア")

    private fun blue(year: Int = 2026): BlueReturnStatement {
        val asset = FixedAsset(1, "ノートパソコン", 4, "2026-03-10", "2026-03-10", 300_000, 4, DepreciationMethod.STRAIGHT_LINE, 100, null, null)
        val assets = listOf(
            BalanceSheetRow(1, "現金", 10_000, 20_000),
            BalanceSheetRow(2, "普通預金", 500_000, 2_000_000),
            BalanceSheetRow(3, "売掛金", 0, 330_000),
            BalanceSheetRow(4, "工具器具備品", 0, 237_500),
            BalanceSheetRow(9, "ソフトウェア", 0, 50_000),
            BalanceSheetRow(5, "事業主貸", 0, 1_500_000),
            BalanceSheetRow(6, "源泉所得税", 0, 510_500),
        )
        val liabilities = listOf(
            BalanceSheetRow(7, "未払金", 0, 30_000),
            BalanceSheetRow(8, "事業主借", 0, 100_000),
        )
        val totalOpening = assets.sumOf { it.opening }
        val totalClosing = assets.sumOf { it.closing }
        val income = 4_008_000L
        return BlueReturnStatement(
            year = year,
            sales = 5_000_000,
            purchases = 0,
            grossProfit = 5_010_000,
            expenses = listOf(
                StatementLine("通信費", 120_000), StatementLine("地代家賃", 600_000), StatementLine("減価償却費", 62_500),
                StatementLine("消耗品費", 80_000), StatementLine("支払手数料", 30_000), StatementLine("研修費", 50_000),
                StatementLine("新聞図書費", 20_000), StatementLine("会議費", 10_000), StatementLine("諸会費", 5_000),
                StatementLine("車両費", 2_000), StatementLine("リース料", 1_500), StatementLine("雑費", 21_000),
            ),
            totalExpenses = 1_002_000,
            miscIncome = 10_000,
            incomeBeforeBlueDeduction = income,
            blueDeductionMaximum = 650_000,
            blueDeduction = 650_000,
            income = income - 650_000,
            monthly = (1..12).map { MonthlyRow(it, if (it == 12) 5_000_000 - 11 * 400_000 else 400_000, 0) },
            depreciation = listOf(DepreciationRow(asset, DepreciationForYear(year, 300_000, 62_500, 62_500, 237_500))),
            rent = listOf(RentRow("大家A", 1_200_000, 600_000), RentRow("駐車場B", 0, 0)),
            balanceSheet = BalanceSheet(
                assets = assets,
                liabilities = liabilities,
                capitalOpening = totalOpening,
                capitalClosing = totalOpening,
                incomeBeforeBlueDeduction = income,
                totalAssetsOpening = totalOpening,
                totalAssetsClosing = totalClosing,
                totalLiabilitiesAndCapitalOpening = totalOpening,
                totalLiabilitiesAndCapitalClosing = totalClosing,
            ),
        )
    }

    private fun taxReturn(
        year: Int = 2026,
        inputs: IncomeTaxInputs = IncomeTaxInputs(
            socialInsurance = listOf(PremiumItem("国民健康保険", 300_000), PremiumItem("国民年金", 210_000)),
            smallBusinessMutualAid = listOf(PremiumItem("小規模企業共済", 120_000)),
            lifeInsurance = LifeInsurancePremiums(newGeneral = 80_000),
            earthquakeInsurance = EarthquakePremiums(earthquake = 20_000),
            donations = listOf(DonationItem("北海道○○町", amount = 30_000), DonationItem("福岡県△△市", amount = 20_000)),
        ),
        withholding: List<WithholdingRow> = listOf(WithholdingRow("株式会社サンプル", 5_000_000, 510_500)),
    ): IncomeTaxReturn {
        val b = blue(year)
        val result = IncomeTaxCalculator.calculate(year, b.sales + b.miscIncome, b.incomeBeforeBlueDeduction, withholding.sumOf { it.withheld }, inputs)
        return IncomeTaxReturn(year, filer, inputs, withholding, emptyList(), result, inputs.donations.filter { it.hometown }.sumOf { it.amount }, emptyList())
    }

    private fun xtx(ret: IncomeTaxReturn = taxReturn(), myNumber: String? = "123456789012", familyNumbers: Map<String, String> = emptyMap()) =
        IncomeTaxXtx.build(ret, blue(ret.year), lines, myNumber, familyNumbers, today = LocalDate.of(2027, 2, 16))

    private fun validate(xml: String): List<String> {
        val xsd = javaClass.getResource("/etax-xsd/shotoku/RKO0010-260.xsd")!!
        val factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        // 国税庁のスキーマには JDK の厳しい制約検査（restriction の粒子対応）に通らない定義があるので、その検査だけ外す
        factory.setFeature("http://apache.org/xml/features/validation/schema-full-checking", false)
        val schema = factory.newSchema(xsd)
        val errors = mutableListOf<String>()
        val validator = schema.newValidator()
        validator.errorHandler = object : ErrorHandler {
            override fun warning(e: SAXParseException) {}
            override fun error(e: SAXParseException) { errors += "${e.lineNumber}:${e.columnNumber} ${e.message}" }
            override fun fatalError(e: SAXParseException) { errors += "${e.lineNumber}:${e.columnNumber} ${e.message}" }
        }
        validator.validate(StreamSource(StringReader(xml)))
        return errors
    }

    private fun doc(xml: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream()).documentElement

    private fun Element.value(tag: String): String? {
        val nodes = getElementsByTagNameNS("*", tag)
        return if (nodes.length == 0) null else nodes.item(0).textContent
    }

    @Test
    fun `国税庁のスキーマに合う`() {
        val xml = xtx()
        // 目で確かめたり別のツールで検証したりできるよう、ビルドディレクトリに残す
        java.io.File("build/etax-sample-shotoku.xtx").writeText(xml)
        val errors = validate(xml)
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
    }

    @Test
    fun `マイナンバーなし・口座なし・源泉なしでもスキーマに合う`() {
        val ret = taxReturn(inputs = IncomeTaxInputs(), withholding = emptyList())
        val noAccount = ret.copy(filer = filer.copy(refundAccount = RefundAccount(), phone = "", tradeName = "", occupation = "", zipCode = ""))
        val errors = validate(IncomeTaxXtx.build(noAccount, blue(), lines, null, today = LocalDate.of(2027, 2, 16)))
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
    }

    @Test
    fun `ゆうちょ口座でもスキーマに合う`() {
        val ret = taxReturn()
        val yucho = ret.copy(filer = filer.copy(refundAccount = RefundAccount(yuchoSymbol = "10120", yuchoNumber = "12345671")))
        val errors = validate(IncomeTaxXtx.build(yucho, blue(), lines, null, today = LocalDate.of(2027, 2, 16)))
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
    }

    @Test
    fun `申告書と決算書の主な数字`() {
        val ret = taxReturn()
        val root = doc(xtx(ret))
        val r = ret.result
        assertEquals("5010000", root.value("ABB00030"))
        assertEquals(r.businessIncome.toString(), root.value("ABB00300"))
        assertEquals(r.taxableIncome.toString(), root.value("ABB00580"))
        assertEquals(r.withholdingTax.toString(), root.value("ABB00710"))
        assertEquals(r.withholdingTax.toString(), root.value("ABD00070"))
        assertEquals("650000", root.value("ABB00800"))
        assertTrue(r.refund > 0)
        assertEquals(r.refund.toString(), root.value("ABB00760"))
        // 決算書: 売上（雑収入を含む）、経費の計、所得
        assertEquals("5010000", root.value("AMF00100"))
        assertEquals("1002000", root.value("AMF00380"))
        assertEquals("3358000", root.value("AMF00530"))
        // 追加科目は6行まで、残りは雑費へ（7つ目のリース料 1,500 は雑費 21,000 に足す）
        assertEquals(6, root.getElementsByTagNameNS("*", "AMF00355").length)
        assertEquals((21_000 + 1_500).toString(), root.value("AMF00370"))
        // 普通預金はその他の預金、源泉所得税は事業主貸にまとまる
        assertEquals("2000000", root.value("AMG00290"))
        assertEquals("2010500", root.value("AMG00430"))
        assertEquals("ソフトウェア", root.value("AMG00030"))
        // ふるさと納税は住民税の欄にも
        assertEquals("50000", root.value("ABI00240"))
        assertEquals("北海道○○町ほか1件", root.value("ABH00290"))
    }

    @Test
    fun `令和8年分以外は書き出さない`() {
        assertFailsWith<IllegalArgumentException> { xtx(taxReturn(year = 2025)) }
    }

    @Test
    fun `申告者の情報が足りないと書き出さない`() {
        val ret = taxReturn().copy(filer = filer.copy(etaxUserId = ""))
        val e = assertFailsWith<IllegalArgumentException> { IncomeTaxXtx.build(ret, blue(), lines, null) }
        assertContains(e.message!!, "利用者識別番号")
    }

    @Test
    fun `マイナンバーは12桁`() {
        assertFailsWith<IllegalArgumentException> { xtx(myNumber = "1234") }
    }

    @Test
    fun `社会保険料の明細は3行に収める`() {
        val rows = IncomeTaxXtx.premiumRows(
            listOf(IncomeTaxXtx.PremiumRow("源泉徴収票のとおり", 1, 0), IncomeTaxXtx.PremiumRow("国民年金", 2), IncomeTaxXtx.PremiumRow("介護保険", 3)),
            listOf(PremiumItem("小規模企業共済", 4)),
        )
        assertEquals(listOf(IncomeTaxXtx.PremiumRow("社会保険料", 6, 5), IncomeTaxXtx.PremiumRow("小規模企業共済", 4)), rows)
    }

    @Test
    fun `行数の上限を超えたら最後の行にまとめる`() {
        val rows = IncomeTaxXtx.rentRows(listOf(RentRow("A", 10, 5), RentRow("B", 20, 10), RentRow("C", 30, 15)))
        assertEquals(listOf(RentRow("A", 10, 5), RentRow("Bほか1件", 50, 25)), rows)
    }

    @Test
    fun `貸借対照表の追加科目は入りきらない分を「その他」にまとめる`() {
        val rows = (1..7).map { "科目$it" to (it.toLong() to it * 10L) }
        val folded = IncomeTaxXtx.foldRows(rows, 5)
        assertEquals(5, folded.size)
        assertEquals("その他" to ((5L + 6 + 7) to 180L), folded.last())
        assertEquals(rows.sumOf { it.second.second }, folded.sumOf { it.second.second })
    }

    @Test
    fun `口座名から種類を外す。本店だけの名前は残す`() {
        val a = RefundAccount(bankName = "城南信用金庫", bankKind = 2, branchName = "本店", branchKind = 1, accountNumber = "1").normalized()
        assertEquals("城南", a.bankName)
        assertEquals("本店", a.branchName)
        assertTrue(a.errors().isEmpty())
        assertEquals("渋谷", RefundAccount(bankName = "みずほ銀行", branchName = "渋谷支店").normalized().branchName)
    }

    private val sideJob = IncomeTaxInputs(
        socialInsurance = listOf(PremiumItem("国民年金基金", 100_000)),
        lifeInsurance = LifeInsurancePremiums(newGeneral = 80_000),
        donations = listOf(DonationItem("北海道○○町", amount = 500_000)),
        salaries = listOf(SalarySlip("株式会社ほんぎょう", "1234567890123", 25_000_000, 5_000_000, 1_500_000, yearEndAdjusted = false)),
        spouse = SpouseInfo("青色 花子", "1987-06-01", income = 0),
        dependents = listOf(
            Dependent("青色 一郎", "子", "2016-04-01"),
            Dependent("青色 次郎", "子", "2009-04-01", livingTogether = false, address = "京都府京都市左京区1-1"),
        ),
    )

    @Test
    fun `副業モード（給与と扶養）でもスキーマに合う`() {
        val ret = taxReturn(inputs = sideJob, withholding = listOf(WithholdingRow("株式会社サンプル", 5_000_000, 510_500, "東京都千代田区1-1")))
        val xml = xtx(ret, familyNumbers = mapOf("spouse" to "111122223333", "dependent-0" to "222233334444"))
        java.io.File("build/etax-sample-shotoku-salary.xtx").writeText(xml)
        val errors = validate(xml)
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
        val d = doc(xml)
        assertEquals("25000000", d.value("ABB00080"))
        assertEquals("1", d.value("ABB00075")) // 所得金額調整控除（23歳未満の子）
        assertEquals((23_050_000 - 150_000).toString(), d.value("ABB00370"))
        assertEquals("380000", d.value("ABB00540")) // 17歳の子だけ
        assertEquals(null, d.value("ABB00520")) // 合計所得1,000万円超なので配偶者控除なし
        assertEquals("5510500", d.value("ABD00070"))
        assertEquals("1234567890123", d.value("ABD00030"))
        assertEquals(2, d.getElementsByTagNameNS("*", "ABY00150").length)
        assertEquals("1", (d.getElementsByTagNameNS("*", "ABY00120").item(0) as Element).textContent) // 住民税の同一生計配偶者
        assertEquals("給与天引き分", d.value("ABH00130"))
        assertEquals("1500000", d.value("ABH00580"))
        assertEquals("80000", d.value("ABH00217"))
        assertEquals("京都府京都市左京区1-1", d.value("ABI00040"))
    }

    @Test
    fun `寄附金控除の証明書を署名ごと添付し、添付後も署名が合う`() {
        // 接頭辞つき（既定の名前空間なし）の証明書も、入れ先 DATA の既定の名前空間を拾わずに署名が合う
        listOf(false to false, true to false, false to true).forEach { (exclusive, prefixed) ->
            val cert = DonationCertificates.parse(DonationCertificateTest.signedTeg830(exclusive = exclusive, prefixed = prefixed))
            assertEquals(true, cert.signatureValid)
            val xml = IncomeTaxXtx.build(taxReturn(), blue(), lines, null, today = LocalDate.of(2027, 2, 16), attachments = listOf(cert.element))
            java.io.File("build/etax-sample-shotoku-tenpu.xtx").writeText(xml)
            val errors = validate(xml)
            assertTrue(errors.isEmpty(), errors.joinToString("\n"))
            val d = DonationCertificates.builder().parse(xml.byteInputStream())
            DonationCertificates.markIds(d.documentElement)
            val embedded = d.getElementsByTagNameNS(DonationCertificates.NS_KYOTSU, "TEG830").item(0) as Element
            assertEquals("TENPU", (embedded.parentNode as Element).localName)
            assertEquals(true, DonationCertificates.verify(embedded), "exclusive=$exclusive prefixed=$prefixed")
            assertTrue(xml.contains("""<TENPU_SEC><rdf:Seq><rdf:li><rdf:description about="#TEG83020270110093000123001"/>"""))
        }
    }
}

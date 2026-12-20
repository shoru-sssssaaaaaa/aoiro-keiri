package jp.aoiro.keiri.etax

import jp.aoiro.keiri.db.TaxFiler
import jp.aoiro.keiri.domain.*
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.StringReader
import java.time.LocalDate
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory
import kotlin.test.*

class ConsumptionTaxXtxTest {
    private val filer = TaxFiler(
        name = "青色 太郎", nameKana = "アオイロ　タロウ", birthDate = "1985-04-01", phone = "03-1234-5678",
        zipCode = "1500002", address = "東京都渋谷区渋谷1-1-1", tradeName = "あおいろ開発",
        taxOfficeCode = "01141", taxOfficeName = "渋谷", etaxUserId = "1234567890123456",
    )

    private fun figures(sales10: Long = 5_500_000, sales8: Long = 0, inputs: ConsumptionTaxInputs = ConsumptionTaxInputs()) =
        ConsumptionTaxReturnCalculator.special(ConsumptionTaxMethod.SPECIAL_20, sales10, sales8, 0, inputs)

    private fun validate(xml: String): List<String> {
        val factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        factory.setFeature("http://apache.org/xml/features/validation/schema-full-checking", false)
        val schema = factory.newSchema(javaClass.getResource("/etax-xsd/shohi/RSH0010-260.xsd")!!)
        val errors = mutableListOf<String>()
        schema.newValidator().apply {
            errorHandler = object : ErrorHandler {
                override fun warning(e: SAXParseException) {}
                override fun error(e: SAXParseException) { errors += "${e.lineNumber}:${e.columnNumber} ${e.message}" }
                override fun fatalError(e: SAXParseException) { errors += "${e.lineNumber}:${e.columnNumber} ${e.message}" }
            }
        }.validate(StreamSource(StringReader(xml)))
        return errors
    }

    @Test
    fun `2割特例 税込550万円`() {
        val f = figures()
        assertEquals(5_000_000, f.sales10)
        assertEquals(5_000_000, f.base)
        assertEquals(390_000, f.tax)
        assertEquals(312_000, f.deduction)
        assertEquals(78_000, f.netTax)
        assertEquals(22_000, f.localTax)
        assertEquals(100_000, f.total)
    }

    @Test
    fun `税率ごとに計算して合計する（軽減税率あり）`() {
        val f = figures(sales10 = 1_234_567, sales8 = 543_210)
        assertEquals(1_122_333, f.sales10)
        assertEquals(502_972, f.sales8)
        assertEquals(1_122_000, f.base10)
        assertEquals(502_000, f.base8)
        assertEquals(87_516, f.tax10)
        assertEquals(31_324, f.tax8) // 502,000 × 6.24% = 31,324.8 → 31,324
        assertEquals(70_012 + 25_059, f.deduction)
        assertEquals(23_700, f.netTax) // 118,840 − 95,071 = 23,769 → 23,700
        assertEquals(6_600, f.localTax) // 23,700 × 22/78 = 6,684 → 6,600
    }

    @Test
    fun `中間納付が多ければ中間納付還付税額`() {
        val f = figures(inputs = ConsumptionTaxInputs(interimNational = 100_000, interimLocal = 28_000))
        assertEquals(0, f.nationalPayable)
        assertEquals(22_000, f.nationalInterimRefund)
        assertEquals(0, f.localPayable)
        assertEquals(6_000, f.localInterimRefund)
        assertEquals(-28_000, f.total)
    }

    @Test
    fun `国税庁のスキーマに合う`() {
        val xml = ConsumptionTaxXtx.build(2026, filer, figures(sales8 = 108_000), ConsumptionTaxInputs(basePeriodSales = 4_800_000), "123456789012", LocalDate.of(2027, 3, 1))
        java.io.File("build/etax-sample-shohi.xtx").writeText(xml)
        val errors = validate(xml)
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
        assertTrue(xml.contains("<AAM00020><kubun_CD>8</kubun_CD></AAM00020>"))
        assertTrue(xml.contains("<AAM00030>4800</AAM00030>"))
    }

    @Test
    fun `電話・屋号・マイナンバーがなくてもスキーマに合う`() {
        val xml = ConsumptionTaxXtx.build(2026, filer.copy(phone = "", tradeName = "", zipCode = ""), figures(), ConsumptionTaxInputs(), null)
        val errors = validate(xml)
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
    }

    @Test
    fun `2割特例以外・対応外の年分は書き出さない`() {
        assertFailsWith<IllegalArgumentException> { ConsumptionTaxXtx.build(2027, filer, figures(), ConsumptionTaxInputs(), null) }
        val f30 = ConsumptionTaxReturnCalculator.special(ConsumptionTaxMethod.SPECIAL_30, 1_100_000, 0, 0, ConsumptionTaxInputs())
        assertFailsWith<IllegalArgumentException> { ConsumptionTaxXtx.build(2026, filer, f30, ConsumptionTaxInputs(), null) }
    }
}

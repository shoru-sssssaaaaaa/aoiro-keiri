package jp.aoiro.keiri.invoice

import jp.aoiro.keiri.domain.InvoiceInput
import jp.aoiro.keiri.domain.InvoiceIssuer
import jp.aoiro.keiri.domain.InvoiceItem
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InvoicePdfTest {
    private val sample = InvoiceInput(
        invoiceNo = "ST-000002-A",
        title = "2026年11月分",
        issueDate = "2026-11-30",
        clientName = "テスト株式会社",
        periodFrom = "2026-11-01",
        periodTo = "2026-11-30",
        items = listOf(InvoiceItem("ソフトウェア・プロダクト開発業務", 300_000)),
        dueDate = "2026-12-31",
        issuer = InvoiceIssuer(
            name = "青色太郎",
            address = "東京都江東区亀戸１丁目２番３号\nサンプルマンション１０１",
            phone = "090-0000-0000",
            email = "taro@example.com",
            registrationNo = "T1234567890123",
            bankName = "サンプル銀行",
            branchName = "本店",
            accountNumber = "1234567",
            accountHolder = "アオイロ タロウ",
        ),
    )

    private fun text(pdf: ByteArray): String = Loader.loadPDF(pdf).use { PDFTextStripper().getText(it) }

    @Test
    fun rendersTheSameItemsAsTheSampleFormat() {
        val pdf = InvoicePdf.render(sample)
        File("build/tmp").mkdirs()
        File("build/tmp/invoice-sample.pdf").writeBytes(pdf)
        val t = text(pdf).replace(Regex("\\s+"), "")
        for (s in listOf(
            "請求書", "2026年11月分", "請求書番号：ST-000002-A", "発行日：2026年11月30日", "テスト株式会社御中",
            "対象期間：2026年11月1日～2026年11月30日", "正式名称：青色太郎", "サンプルマンション１０１", "電話・メール：090-0000-0000/taro@example.com",
            "適格請求書発行事業者登録番号：T1234567890123", "ソフトウェア・プロダクト開発業務300,000円", "税込金額330,000円",
            "税区分外税適用税率10%", "消費税額30,000円源泉徴収の有無なし", "源泉徴収税額0円差引請求額330,000円",
            "支払期日：2026年12月31日", "金融機関名サンプル銀行支店名本店", "口座番号1234567", "振込手数料の負担：振込側負担", "備考",
        )) assertTrue(s in t, "「$s」がありません: $t")
        // フォントは使う文字だけ埋め込む
        assertTrue(pdf.size < 200_000, "PDF が大きすぎます: ${pdf.size}")
    }

    @Test
    fun manyItemsAndUnsupportedCharactersStillRender() {
        val pdf = InvoicePdf.render(
            sample.copy(
                items = (1..60).map { InvoiceItem("作業 $it 😀\t" + "とても長い項目名".repeat(if (it == 1) 20 else 1), 1_000) },
                withholding = true,
                notes = "お振込みの際は請求書番号をご記入ください。\n😀",
            ),
        )
        Loader.loadPDF(pdf).use { assertTrue(it.numberOfPages >= 2) }
        val t = text(pdf)
        assertTrue("作業 60 ?" in t, t)
        assertTrue("源泉徴収の有無 あり" in t, t)
    }

    @Test
    fun fileNameAndDescription() {
        assertEquals("テスト株式会社_請求書_2026年11月分.pdf", jp.aoiro.keiri.db.InvoiceRepository.fileName(sample.copy(clientName = "テスト 株式会社/")).replace("テスト_株式会社", "テスト株式会社"))
        assertEquals("2026年11月分 ソフトウェア・プロダクト開発業務", jp.aoiro.keiri.db.InvoiceRepository.description(sample))
    }
}

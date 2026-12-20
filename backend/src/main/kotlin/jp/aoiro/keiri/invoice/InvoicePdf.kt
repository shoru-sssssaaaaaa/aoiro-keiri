package jp.aoiro.keiri.invoice

import jp.aoiro.keiri.domain.InvoiceCalculator
import jp.aoiro.keiri.domain.InvoiceInput
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType0Font
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 請求書の PDF（A4 縦）。フォントは BIZ UDPゴシック（SIL Open Font License）を使う文字だけ埋め込む。
 */
object InvoicePdf {
    private val regularFont: ByteArray by lazy { font("BIZUDPGothic-Regular.ttf") }
    private val boldFont: ByteArray by lazy { font("BIZUDPGothic-Bold.ttf") }

    private fun font(name: String): ByteArray =
        InvoicePdf::class.java.getResourceAsStream("/fonts/$name")?.use { it.readBytes() }
            ?: error("フォント $name がありません")

    fun render(input: InvoiceInput): ByteArray {
        val totals = InvoiceCalculator.totals(input)
        val issuer = input.issuer
        PDDocument().use { doc ->
            val regular = PDType0Font.load(doc, regularFont.inputStream(), true)
            val bold = PDType0Font.load(doc, boldFont.inputStream(), true)
            doc.documentInformation.apply {
                title = "請求書 ${input.invoiceNo}"
                author = issuer.name
                creator = "青色経理"
                creationDate = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo"))
            }
            val p = Painter(doc, regular, bold)
            val left = Painter.MARGIN
            val right = p.pageWidth - Painter.MARGIN
            val width = right - left

            // 表題
            p.y -= 34f
            p.textCentered("請求書", bold, 22f)
            p.y -= 12f
            if (input.title.isNotEmpty()) {
                p.y -= 12f
                p.textCentered(input.title, regular, 10f)
            }
            p.y -= 18f
            p.textRight("請求書番号：${input.invoiceNo}　発行日：${date(input.issueDate)}", regular, 8.5f, right)

            // 宛先
            p.y -= 22f
            p.paragraph("${input.clientName} ${input.clientHonorific}".trim(), bold, 14f, left, width)
            p.y -= 8f
            p.paragraph("下記のとおり、ご請求申し上げます。", regular, 9.5f, left, width, gap = 9f)
            if (input.periodFrom != null && input.periodTo != null) {
                p.y -= 4f
                val period = if (input.periodFrom == input.periodTo) date(input.periodFrom) else "${date(input.periodFrom)} ～ ${date(input.periodTo)}"
                p.paragraph("対象期間：$period", regular, 9.5f, left, width, gap = 9f)
            }

            // 請求元
            p.heading("請求元", left)
            if (issuer.name.isNotEmpty()) p.labeled("正式名称：", issuer.name, left, width)
            if (issuer.address.isNotEmpty()) p.labeled("住所：", issuer.address, left, width)
            val contact = listOf(issuer.phone, issuer.email).filter { it.isNotEmpty() }.joinToString(" / ")
            if (contact.isNotEmpty()) {
                val label = when {
                    issuer.phone.isNotEmpty() && issuer.email.isNotEmpty() -> "電話・メール："
                    issuer.phone.isNotEmpty() -> "電話："
                    else -> "メール："
                }
                p.labeled(label, contact, left, width)
            }
            if (issuer.registrationNo.isNotEmpty()) p.labeled("適格請求書発行事業者登録番号：", issuer.registrationNo, left, width)

            // 請求明細
            p.heading("請求明細", left)
            val reduced = input.taxRate == 8
            val amountHeader = if (input.taxMode == "INCLUSIVE") "金額（税込）" else "金額（税抜）"
            val amountWidth = 165f
            p.table(
                widths = listOf(width - amountWidth, amountWidth),
                rows = input.items.map { listOf(it.name + if (reduced) " ※" else "", yen(it.amount)) },
                header = listOf("請求項目", amountHeader),
                left = left,
            )
            if (reduced) {
                p.y -= 4f
                p.paragraph("※は軽減税率（8%）の対象です", regular, 8f, left, width)
            }

            // 合計
            p.y -= 14f
            p.ensure(30f)
            p.y -= 16f
            val totalText = yen(totals.total)
            val totalWidth = p.width(totalText, bold, 15f)
            p.text("税込金額", bold, 15f, right - totalWidth - 12f - p.width("税込金額", bold, 15f), p.y)
            p.text(totalText, bold, 15f, right - totalWidth, p.y)
            p.y -= 12f

            val taxKind = when {
                input.taxRate == 0 -> "対象外"
                input.taxMode == "INCLUSIVE" -> "内税"
                else -> "外税"
            }
            val col = listOf(0.24f, 0.26f, 0.29f, 0.21f).map { it * width }
            p.table(
                widths = col,
                rows = listOf(
                    listOf("税区分", taxKind, "適用税率", if (input.taxRate == 8) "8%（軽減税率）" else "${input.taxRate}%"),
                    listOf("消費税額", yen(totals.tax), "源泉徴収の有無", if (input.withholding) "あり" else "なし"),
                    listOf("源泉徴収税額", yen(totals.withholdingTax), "差引請求額", yen(totals.billed)),
                ),
                left = left,
            )

            // お支払情報
            val hasBank = listOf(issuer.bankName, issuer.branchName, issuer.accountNumber, issuer.accountHolder).any { it.isNotEmpty() }
            if (input.dueDate != null || hasBank || issuer.feeBearer.isNotEmpty()) {
                p.heading("お支払情報", left)
                if (input.dueDate != null) p.paragraph("支払期日：${date(input.dueDate)}", regular, 9.5f, left, width, gap = 9f)
                if (hasBank) {
                    p.y -= 2f
                    p.table(
                        widths = listOf(0.235f, 0.278f, 0.229f, 0.258f).map { it * width },
                        rows = listOf(
                            listOf("金融機関名", issuer.bankName, "支店名", issuer.branchName),
                            listOf("預金種別", issuer.accountType, "口座番号", issuer.accountNumber),
                            listOf("口座名義", issuer.accountHolder, "", ""),
                        ),
                        left = left,
                    )
                    p.y -= 6f
                }
                if (issuer.feeBearer.isNotEmpty()) p.paragraph("振込手数料の負担：${issuer.feeBearer}", regular, 9.5f, left, width, gap = 9f)
            }

            p.heading("備考", left)
            if (input.notes.isNotEmpty()) p.paragraph(input.notes, regular, 9.5f, left, width, gap = 5f)

            p.close()
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    fun yen(amount: Long): String = NumberFormat.getIntegerInstance(Locale.JAPAN).format(amount) + " 円"

    fun date(iso: String): String {
        val d = LocalDate.parse(iso)
        return "${d.year}年${d.monthValue}月${d.dayOfMonth}日"
    }
}

/** 上から下へ順に書いていく。はみ出しそうなら次のページへ */
private class Painter(private val doc: PDDocument, private val regular: PDType0Font, private val bold: PDType0Font) {
    companion object {
        const val MARGIN = 48f
        const val BOTTOM = 40f
        val TEXT = floatArrayOf(0.13f, 0.14f, 0.16f)
        val BORDER = floatArrayOf(0.82f, 0.84f, 0.86f)
        val HEADER_FILL = floatArrayOf(0.945f, 0.953f, 0.961f)
    }

    private val mediaBox = PDRectangle.A4
    val pageWidth = mediaBox.width
    private lateinit var stream: PDPageContentStream
    var y = 0f

    init { newPage() }

    private fun newPage() {
        if (::stream.isInitialized) stream.close()
        val page = PDPage(mediaBox)
        doc.addPage(page)
        stream = PDPageContentStream(doc, page)
        y = mediaBox.height - MARGIN
    }

    fun close() = stream.close()

    fun ensure(height: Float) {
        if (y - height < BOTTOM) newPage()
    }

    /** フォントにない文字（絵文字など）は「?」に置き換える。タブ・制御文字は空白にする */
    private val glyphCache = HashMap<Pair<PDType0Font, Int>, Boolean>()
    fun safe(s: String, font: PDType0Font): String = buildString {
        s.codePoints().forEach { cp ->
            val ch = String(Character.toChars(cp))
            when {
                Character.isISOControl(cp) -> append(' ')
                glyphCache.getOrPut(font to cp) { runCatching { font.encode(ch) }.isSuccess } -> append(ch)
                else -> append('?')
            }
        }
    }

    fun width(s: String, font: PDType0Font, size: Float): Float = font.getStringWidth(safe(s, font)) / 1000f * size

    fun text(s: String, font: PDType0Font, size: Float, x: Float, baseline: Float) {
        if (s.isEmpty()) return
        stream.beginText()
        stream.setNonStrokingColor(TEXT[0], TEXT[1], TEXT[2])
        stream.setFont(font, size)
        stream.newLineAtOffset(x, baseline)
        stream.showText(safe(s, font))
        stream.endText()
    }

    fun textCentered(s: String, font: PDType0Font, size: Float) {
        ensure(size)
        text(s, font, size, (pageWidth - width(s, font, size)) / 2, y - size)
        y -= size
    }

    fun textRight(s: String, font: PDType0Font, size: Float, right: Float) {
        ensure(size)
        text(s, font, size, right - width(s, font, size), y - size)
        y -= size
    }

    /** 1文字ずつ詰めて折り返す（英単語の途中でも折り返す） */
    fun wrap(s: String, font: PDType0Font, size: Float, maxWidth: Float): List<String> =
        s.lines().flatMap { line ->
            if (line.isEmpty()) return@flatMap listOf("")
            val out = mutableListOf<String>()
            val current = StringBuilder()
            var w = 0f
            line.codePoints().forEach { cp ->
                val ch = String(Character.toChars(cp))
                val cw = width(ch, font, size)
                if (current.isNotEmpty() && w + cw > maxWidth) {
                    out += current.toString()
                    current.clear()
                    w = 0f
                }
                current.append(ch)
                w += cw
            }
            out += current.toString()
            out
        }

    fun paragraph(s: String, font: PDType0Font, size: Float, x: Float, maxWidth: Float, gap: Float = 4f) {
        val lineHeight = size * 1.5f
        for (line in wrap(s, font, size, maxWidth)) {
            ensure(lineHeight)
            text(line, font, size, x, y - size)
            y -= lineHeight
        }
        y -= gap
    }

    fun heading(s: String, x: Float) {
        y -= 12f
        ensure(36f)
        text(s, bold, 10.5f, x, y - 10.5f)
        y -= 10.5f + 12f
    }

    /** 「住所：」のように見出しを付け、2行目以降は見出しの幅だけ字下げする */
    fun labeled(label: String, value: String, x: Float, maxWidth: Float) {
        val size = 9.5f
        val lineHeight = size * 1.55f
        val indent = width(label, regular, size)
        val lines = wrap(value, regular, size, maxWidth - indent)
        lines.forEachIndexed { i, line ->
            ensure(lineHeight)
            if (i == 0) text(label, regular, size, x, y - size)
            text(line, regular, size, x + indent, y - size)
            y -= lineHeight
        }
        y -= 3f
    }

    fun table(widths: List<Float>, rows: List<List<String>>, left: Float, header: List<String>? = null) {
        val size = 8.5f
        val pad = 6f
        val lineHeight = size * 1.5f
        fun row(cells: List<String>, font: PDType0Font, fill: FloatArray?) {
            val wrapped = cells.mapIndexed { i, c -> wrap(c, font, size, widths[i] - pad * 2) }
            val height = wrapped.maxOf { it.size } * lineHeight + pad * 2 - (lineHeight - size)
            ensure(height)
            var x = left
            widths.forEachIndexed { i, w ->
                if (fill != null) {
                    stream.setNonStrokingColor(fill[0], fill[1], fill[2])
                    stream.addRect(x, y - height, w, height)
                    stream.fill()
                }
                stream.setStrokingColor(BORDER[0], BORDER[1], BORDER[2])
                stream.setLineWidth(0.6f)
                stream.addRect(x, y - height, w, height)
                stream.stroke()
                wrapped[i].forEachIndexed { j, line -> text(line, font, size, x + pad, y - pad - size - j * lineHeight + 1f) }
                x += w
            }
            y -= height
        }
        if (header != null) row(header, bold, HEADER_FILL)
        rows.forEach { row(it, regular, null) }
        y -= 6f
    }
}

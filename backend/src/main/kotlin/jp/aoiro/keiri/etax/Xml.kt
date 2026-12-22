package jp.aoiro.keiri.etax

import java.time.LocalDate

/** e-Tax の XML を組み立てるための小さな要素ツリー。要素の順番は XML スキーマの順に書く */
class El(val name: String) {
    private val attrs = linkedMapOf<String, String>()
    private val children = mutableListOf<El>()
    private var text: String? = null
    /** そのまま書き出す XML（署名つきの添付書類など） */
    private var rawXml: String? = null

    fun attr(key: String, value: String): El = apply { attrs[key] = value }

    fun el(name: String, block: El.() -> Unit = {}): El = El(name).also { it.block(); children += it }

    /** 子要素がひとつもなければ追加しない（任意のグループ用） */
    fun group(name: String, block: El.() -> Unit) {
        val e = El(name).apply(block)
        if (e.children.isNotEmpty()) children += e
    }

    fun text(name: String, value: String?) {
        if (!value.isNullOrEmpty()) children += El(name).also { it.text = value }
    }

    /** 属性付きの文字要素 */
    fun leaf(name: String, value: String, vararg attrs: Pair<String, String>) {
        children += El(name).also { e -> attrs.forEach { e.attr(it.first, it.second) }; e.text = value }
    }

    fun amount(name: String, value: Long?) {
        if (value != null) children += El(name).also { it.text = value.toString() }
    }

    /** 0 のときは書かない金額 */
    fun amountIfNonZero(name: String, value: Long) {
        if (value != 0L) amount(name, value)
    }

    fun ref(name: String, id: String) {
        children += El(name).attr("IDREF", id)
    }

    /** 帳票の区分（各帳票のスキーマで kubun_CD を定義し直しているので、帳票側の名前空間） */
    fun kubun(name: String, code: Int) = el(name) { text("kubun_CD", code.toString()) }

    /** 子として XML をそのまま入れる（中身はエスケープしない） */
    fun raw(xml: String) {
        children += El("").also { it.rawXml = xml }
    }

    fun isEmpty() = children.isEmpty() && text == null

    fun write(sb: StringBuilder) {
        rawXml?.let { sb.append(it); return }
        sb.append('<').append(name)
        attrs.forEach { (k, v) -> sb.append(' ').append(k).append("=\"").append(escape(v)).append('"') }
        when {
            text != null -> sb.append('>').append(escape(text!!)).append("</").append(name).append('>')
            children.isEmpty() -> sb.append("/>")
            else -> {
                sb.append('>')
                children.forEach { it.write(sb) }
                sb.append("</").append(name).append('>')
            }
        }
    }

    companion object {
        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}

/** 和暦（e-Tax の era: 1 明治, 2 大正, 3 昭和, 4 平成, 5 令和） */
data class Wareki(val era: Int, val year: Int) {
    companion object {
        fun of(date: LocalDate): Wareki = when {
            date >= LocalDate.of(2019, 5, 1) -> Wareki(5, date.year - 2018)
            date >= LocalDate.of(1989, 1, 8) -> Wareki(4, date.year - 1988)
            date >= LocalDate.of(1926, 12, 25) -> Wareki(3, date.year - 1925)
            date >= LocalDate.of(1912, 7, 30) -> Wareki(2, date.year - 1911)
            else -> Wareki(1, date.year - 1867)
        }

        /** 和暦の年を西暦にする */
        fun toYear(era: Int, year: Int): Int? = when (era) {
            5 -> 2018 + year
            4 -> 1988 + year
            3 -> 1925 + year
            2 -> 1911 + year
            1 -> 1867 + year
            else -> null
        }

        /** 年分（その年の12月31日時点の元号） */
        fun ofYear(year: Int): Wareki = of(LocalDate.of(year, 12, 31))
    }
}

fun El.yy(name: String, year: Int, id: String? = null) = el(name) {
    id?.let { attr("ID", it) }
    val w = Wareki.ofYear(year)
    text("gen:era", w.era.toString())
    text("gen:yy", w.year.toString())
}

fun El.yymm(name: String, date: LocalDate) = el(name) {
    val w = Wareki.of(date)
    text("gen:era", w.era.toString())
    text("gen:yy", w.year.toString())
    text("gen:mm", date.monthValue.toString())
}

fun El.yymmdd(name: String, date: LocalDate, id: String? = null) = el(name) {
    id?.let { attr("ID", it) }
    val w = Wareki.of(date)
    text("gen:era", w.era.toString())
    text("gen:yy", w.year.toString())
    text("gen:mm", date.monthValue.toString())
    text("gen:dd", date.dayOfMonth.toString())
}

fun El.mmdd(name: String, month: Int, day: Int) = el(name) {
    text("gen:mm", month.toString())
    text("gen:dd", day.toString())
}

/** 電話番号（03-1234-5678 → 市外局番・市内局番・加入者番号） */
fun El.tel(name: String, phone: String, id: String? = null) {
    val parts = phone.split('-')
    if (parts.size != 3) return
    el(name) {
        id?.let { attr("ID", it) }
        text("gen:tel1", parts[0])
        text("gen:tel2", parts[1])
        text("gen:tel3", parts[2])
    }
}

fun El.zip(name: String, zip: String, id: String? = null) {
    if (zip.length != 7) return
    el(name) {
        id?.let { attr("ID", it) }
        text("gen:zip1", zip.substring(0, 3))
        text("gen:zip2", zip.substring(3))
    }
}

/** e-Tax の文字列（str 型）に使えない半角カナを全角にし、制御文字を除いて桁数を詰める */
fun etaxText(s: String, maxLength: Int? = null): String {
    val halfKana = Regex("[\\uFF61-\\uFF9F]+")
    val normalized = halfKana.replace(s) { java.text.Normalizer.normalize(it.value, java.text.Normalizer.Form.NFKC) }
        .replace(Regex("[\\p{Cc}]"), "")
    return if (maxLength != null && normalized.length > maxLength) normalized.take(maxLength) else normalized
}

/**
 * 管理部（CATALOG）。データ形式等仕様書の RDF の形で、IT部と帳票の id を並べる。
 * 仕様書に具体例がないため、e-Taxソフト(WEB版) で読み込めるかの確認が必要。
 */
fun El.catalog(formIds: List<String>, attachmentIds: List<String> = emptyList()) = el("CATALOG") {
    attr("id", "CATALOG")
    el("rdf:RDF") {
        attr("xmlns:rdf", "http://www.w3.org/1999/02/22-rdf-syntax-ns#")
        el("rdf:description") {
            attr("ID", "REPORT")
            el("SEND_DATA")
            el("IT_SEC") { el("rdf:description") { attr("about", "#IT") } }
            el("FORM_SEC") {
                el("rdf:Seq") {
                    formIds.forEach { id -> el("rdf:li") { el("rdf:description") { attr("about", "#$id") } } }
                }
            }
            el("TENPU_SEC") {
                if (attachmentIds.isNotEmpty()) el("rdf:Seq") {
                    attachmentIds.forEach { id -> el("rdf:li") { el("rdf:description") { attr("about", "#$id") } } }
                }
            }
            el("XBRL_SEC")
            el("SOFUSHO_SEC")
            el("ATTACH_SEC")
        }
    }
}

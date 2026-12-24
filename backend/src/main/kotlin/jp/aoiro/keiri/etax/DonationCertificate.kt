package jp.aoiro.keiri.etax

import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringWriter
import java.security.Key
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.time.LocalDate
import javax.xml.XMLConstants
import javax.xml.crypto.AlgorithmMethod
import javax.xml.crypto.KeySelector
import javax.xml.crypto.KeySelectorException
import javax.xml.crypto.KeySelectorResult
import javax.xml.crypto.XMLCryptoContext
import javax.xml.crypto.dsig.CanonicalizationMethod
import javax.xml.crypto.dsig.Reference
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.XMLSignature
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMValidateContext
import javax.xml.crypto.dsig.keyinfo.KeyInfo
import javax.xml.crypto.dsig.keyinfo.KeyValue
import javax.xml.crypto.dsig.keyinfo.X509Data
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** 証明書に書かれた寄附1件 */
@Serializable
data class CertifiedDonation(
    val name: String,
    val date: String?,
    val amount: Long,
    /** 都道府県・市区町村への寄附（ふるさと納税） */
    val hometown: Boolean,
)

/**
 * ふるさと納税サイトなどが発行する電子的控除証明書（XML）を読んだ結果。
 * 対応様式: TEG830 寄附金控除に関する証明書（ポータルサイトの年間まとめ）、TEG820/821/822 寄附金受領証明書（自治体）。
 */
data class ParsedDonationCertificate(
    val formId: String,
    /** 様式の id 属性（e-Tax の送信データの中で一意） */
    val certId: String,
    /** 証明年分（受領証明書は寄附年月日の年） */
    val year: Int?,
    val donorName: String,
    val issuer: String,
    val donations: List<CertifiedDonation>,
    /** 証明書に書かれた年間寄附額（TEG830 のみ） */
    val statedTotal: Long?,
    /** XML 署名: true 検証OK、false 改ざんの疑い、null 署名がない・鍵がなく検証できない */
    val signatureValid: Boolean?,
    /** dsig:Signature があるか（e-Tax の様式では必須） */
    val signed: Boolean,
    /** e-Tax の送信データ（TENPU）にそのまま入れる要素の XML */
    val element: String,
)

object DonationCertificates {
    const val NS_KYOTSU = "http://xml.e-tax.nta.go.jp/XSD/kyotsu"
    private const val NS_GENERAL = "http://xml.e-tax.nta.go.jp/XSD/general"
    val supportedForms = setOf("TEG820", "TEG821", "TEG822", "TEG830")

    fun parse(xml: String): ParsedDonationCertificate {
        val doc = runCatching { builder().parse(xml.byteInputStream(Charsets.UTF_8)) }
            .getOrElse { throw IllegalArgumentException("XML ファイルとして読めませんでした") }
        val form = findForm(doc.documentElement)
            ?: throw IllegalArgumentException("寄附金控除の証明書（寄附金控除に関する証明書・寄附金受領証明書）の XML ではありません")
        val certId = form.getAttribute("id")
        require(certId.isNotBlank()) { "証明書に id がありません" }
        markIds(doc.documentElement)

        val kind = form.localName
        val donations: List<CertifiedDonation>
        var donor: String
        var issuer = ""
        var statedTotal: Long? = null
        var year: Int? = null
        when (kind) {
            "TEG830" -> {
                val hometown = first(form, "WMB00000")?.let { kubun(it) } == 2
                year = first(form, "WMA00000")?.let { warekiYear(it) }
                donor = text(form, "WMC00000")
                issuer = text(form, "WMJ00000")
                statedTotal = text(form, "WMF00000").toLongOrNull()
                donations = (children(form, "WML00010") + children(form, "WMN00010"))
                    .filterNot { row -> row.childElements().any { it.localName.endsWith("0090") && kubun(it) == 1 } }
                    .map { row ->
                        val p = row.childElements().first().localName.take(3) // WML / WMN
                        CertifiedDonation(
                            name = text(row, "${p}00050"),
                            date = first(row, "${p}00030")?.let { date(it) },
                            amount = text(row, "${p}00070").toLongOrNull() ?: 0,
                            hometown = hometown,
                        )
                    }
            }
            else -> {
                val rowTag = when (kind) {
                    "TEG820" -> "WGE00000"
                    "TEG821" -> "WHB00000"
                    else -> "WLB00000"
                }
                donor = text(form, when (kind) { "TEG820" -> "WGD00000"; "TEG821" -> "WHA00000"; else -> "WLA00000" })
                // TEG820 は団体名・受領日が明細の外に1つ
                val headName = if (kind == "TEG820") text(form, "WGA00000") else null
                val headDate = if (kind == "TEG820") first(form, "WGC00000")?.let { date(it) } else null
                val (kindTag, amountTag, dateTag, nameTag) = when (kind) {
                    "TEG820" -> listOf("WGE00020", "WGE00040", "", "")
                    "TEG821" -> listOf("WHB00020", "WHB00050", "WHB00060", "WHB00070")
                    else -> listOf("WLB00020", "WLB00050", "WLB00060", "WLB00070")
                }
                donations = children(form, rowTag).map { row ->
                    CertifiedDonation(
                        name = headName ?: text(row, nameTag),
                        date = headDate ?: first(row, dateTag)?.let { date(it) },
                        amount = text(row, amountTag).toLongOrNull() ?: 0,
                        hometown = first(row, kindTag)?.let { kubun(it) } == 2,
                    )
                }
                issuer = headName ?: donations.map { it.name }.distinct().joinToString("、")
                year = donations.mapNotNull { it.date?.take(4)?.toIntOrNull() }.distinct().singleOrNull()
            }
        }
        require(donations.isNotEmpty()) { "証明書に寄附の明細がありません" }

        return ParsedDonationCertificate(
            formId = kind,
            certId = certId,
            year = year,
            donorName = donor,
            issuer = issuer.take(100),
            donations = donations,
            statedTotal = statedTotal,
            signatureValid = verify(form),
            signed = form.getElementsByTagNameNS(XMLSignature.XMLNS, "Signature").length > 0,
            element = standalone(form),
        )
    }

    /** 様式の要素（ルートでも、DATA などに包まれていてもよい） */
    private fun findForm(root: Element): Element? {
        if (root.namespaceURI == NS_KYOTSU && root.localName in supportedForms) return root
        return root.childElements().firstNotNullOfOrNull { findForm(it) }
    }

    /**
     * XML 署名を検証する（署名の中の公開鍵で。発行者の電子証明書の有効性までは確かめない）。
     * 署名がない、または鍵が入っていないときは null。
     */
    fun verify(form: Element): Boolean? {
        val sig = form.getElementsByTagNameNS(XMLSignature.XMLNS, "Signature").item(0) as Element? ?: return null
        return try {
            val ctx = DOMValidateContext(KeyFromSignature, sig)
            // secureValidation は既定のまま有効（重複 id・弱い鍵・MD5 などを拒否）。SHA-1 だけを下の init で許可している
            ctx.setProperty("org.jcp.xml.dsig.secureValidation", true)
            val signature = XMLSignatureFactory.getInstance("DOM").unmarshalXMLSignature(ctx)
            val refs = signature.signedInfo.references.map { it as Reference }
            // 同じ文書の中だけを参照し（外部 URI は読みに行かない）、変換は enveloped と正規化だけ
            val safe = refs.size in 1..MAX_REFERENCES && refs.all { r ->
                (r.uri == "" || r.uri?.startsWith("#") == true) &&
                    r.transforms.size <= MAX_TRANSFORMS && r.transforms.all { (it as Transform).algorithm in allowedTransforms }
            }
            // 署名が様式全体を対象にしているか（一部の要素だけに付いた署名で全体を OK にしない）
            val formId = form.getAttribute("id")
            val formRef = if (formId.isEmpty()) null else "#$formId"
            // 同じ id の要素がほかにあると、署名の対象と読み取る様式がすり替えられる（signature wrapping）
            if (formId.isNotEmpty() && form.ownerDocument.getElementById(formId) !== form) return false
            val coversForm = refs.any { r -> r.uri == formRef || (r.uri == "" && sig.parentNode == form) }
            safe && coversForm && signature.validate(ctx)
        } catch (e: Exception) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is NoKeyException }) null else false
        }
    }

    init {
        allowSha1Signatures()
    }

    /**
     * 実際のポータル（例: Yahoo!ふるさと納税）の証明書は RSA-SHA1・SHA1 ダイジェストで署名されているが、
     * JDK の XML 署名の secureValidation は既定で SHA-1 を拒否する。secureValidation 自体は切らず、
     * その方針（jdk.xml.dsig.secureValidationPolicy）から SHA-1 の 2 つだけを外す。
     * 方針は最初の検証時に一度だけ読まれるので、検証より前（このオブジェクトの初期化時）に設定する
     */
    private fun allowSha1Signatures() {
        val key = "jdk.xml.dsig.secureValidationPolicy"
        val current = java.security.Security.getProperty(key) ?: return
        val allowed = setOf("http://www.w3.org/2000/09/xmldsig#sha1", "http://www.w3.org/2000/09/xmldsig#rsa-sha1")
        val entries = current.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val updated = entries.filterNot { e -> e.startsWith("disallowAlg") && e.removePrefix("disallowAlg").trim() in allowed }
        if (updated.size != entries.size) java.security.Security.setProperty(key, updated.joinToString(","))
    }

    private const val MAX_REFERENCES = 5
    private const val MAX_TRANSFORMS = 5
    private val allowedTransforms = setOf(
        Transform.ENVELOPED,
        CanonicalizationMethod.INCLUSIVE, CanonicalizationMethod.INCLUSIVE_WITH_COMMENTS,
        CanonicalizationMethod.EXCLUSIVE, CanonicalizationMethod.EXCLUSIVE_WITH_COMMENTS,
        "http://www.w3.org/2006/12/xml-c14n11", "http://www.w3.org/2006/12/xml-c14n11#WithComments",
    )

    /** 送信データにそのまま入れられるよう、祖先で宣言された名前空間も持たせた要素の XML（XML 宣言なし） */
    private fun standalone(form: Element): String {
        val copy = form.cloneNode(true) as Element
        var p: Node? = form.parentNode
        while (p is Element) {
            val attrs = p.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                if (a.namespaceURI == XMLConstants.XMLNS_ATTRIBUTE_NS_URI && !copy.hasAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, a.localName)) {
                    copy.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, a.nodeName, a.nodeValue)
                }
            }
            p = p.parentNode
        }
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        val w = StringWriter()
        t.transform(DOMSource(copy), StreamResult(w))
        val out = w.toString()
        // 既定の名前空間がない様式（接頭辞つき）は、入れ先（DATA）の既定の名前空間を引き継がないよう xmlns="" で打ち消す。
        // シリアライザは単体では不要な xmlns="" を出さないので文字列で足す。xmlns="" は正規化（C14N）では出力されないので署名は変わらない
        if (form.lookupNamespaceURI(null) != null) return out
        val nameEnd = out.indexOfFirst { it == ' ' || it == '>' || it == '/' }
        return out.substring(0, nameEnd) + " xmlns=\"\"" + out.substring(nameEnd)
    }

    fun builder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        // 外部実体は読まない（XXE 対策）
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        isExpandEntityReferences = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    }.newDocumentBuilder()

    /** id 属性を ID として登録する（署名の Reference URI="#id" を解決するため） */
    fun markIds(e: Element) {
        if (e.hasAttribute("id")) e.setIdAttribute("id", true)
        e.childElements().forEach { markIds(it) }
    }

    private fun Element.childElements(): List<Element> {
        val out = mutableListOf<Element>()
        var n = firstChild
        while (n != null) { if (n is Element) out += n; n = n.nextSibling }
        return out
    }

    private fun first(e: Element, tag: String): Element? = if (tag.isEmpty()) null else e.getElementsByTagNameNS("*", tag).item(0) as Element?
    private fun text(e: Element, tag: String): String = first(e, tag)?.textContent?.trim().orEmpty()
    private fun children(e: Element, tag: String): List<Element> {
        val nodes = e.getElementsByTagNameNS("*", tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun kubun(e: Element): Int? = (e.getElementsByTagNameNS("*", "kubun_CD").item(0)?.textContent ?: e.textContent).trim().toIntOrNull()

    private fun part(e: Element, name: String) = e.getElementsByTagNameNS(NS_GENERAL, name).item(0)?.textContent?.trim()?.toIntOrNull()

    private fun warekiYear(e: Element): Int? {
        val era = part(e, "era") ?: return null
        val yy = part(e, "yy") ?: return null
        return Wareki.toYear(era, yy)
    }

    /** yyyymmdd（西暦の gen:yyyy）または yymmdd（和暦） */
    private fun date(e: Element): String? {
        val m = part(e, "mm") ?: return null
        val d = part(e, "dd") ?: return null
        val y = part(e, "yyyy") ?: warekiYear(e) ?: return null
        return runCatching { LocalDate.of(y, m, d).toString() }.getOrNull()
    }

    private class NoKeyException : KeySelectorException()

    /** 署名の KeyInfo にある X509 証明書か公開鍵で検証する */
    private object KeyFromSignature : KeySelector() {
        override fun select(keyInfo: KeyInfo?, purpose: Purpose?, method: AlgorithmMethod?, context: XMLCryptoContext?): KeySelectorResult {
            keyInfo?.content?.forEach { item ->
                when (item) {
                    is X509Data -> item.content.filterIsInstance<X509Certificate>().firstOrNull()?.let { c -> return result(c.publicKey) }
                    is KeyValue -> return result(item.publicKey)
                }
            }
            throw NoKeyException()
        }

        private fun result(key: PublicKey) = KeySelectorResult { key as Key }
    }
}

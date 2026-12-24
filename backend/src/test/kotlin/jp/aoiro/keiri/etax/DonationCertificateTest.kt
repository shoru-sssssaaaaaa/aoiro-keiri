package jp.aoiro.keiri.etax

import org.w3c.dom.Element
import java.io.StringWriter
import java.security.KeyPairGenerator
import java.util.Collections
import javax.xml.crypto.dsig.CanonicalizationMethod
import javax.xml.crypto.dsig.DigestMethod
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMSignContext
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec
import javax.xml.crypto.dsig.spec.TransformParameterSpec
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.test.*

/** ふるさと納税サイトが出す「寄附金控除に関する証明書」（TEG830）の読み込みと、e-Tax 用ファイルへの添付 */
class DonationCertificateTest {
    companion object {
        /** テスト用に、自前の鍵で署名した証明書を作る（本物は特定事業者の電子証明書で署名されている） */
        fun signedTeg830(
            id: String = "TEG83020270110093000123001",
            donor: String = "青色 太郎",
            wrapInData: Boolean = false,
            exclusive: Boolean = false,
            /** 既定の名前空間を使わず k: 接頭辞で書く */
            prefixed: Boolean = false,
            /** 実際のポータル（Yahoo!ふるさと納税）と同じ RSA-SHA1・SHA1 ダイジェストで署名する */
            sha1: Boolean = false,
            rows: List<Triple<String, Long, Boolean>> = listOf(Triple("北海道○○町", 30_000, false), Triple("福岡県△△市", 20_000, false), Triple("長野県□□村", 10_000, true)),
        ): String {
            val details = rows.joinToString("") { (name, amount, canceled) ->
                """<WML00010><WML00020>F-${name.hashCode()}</WML00020><WML00030><gen:yyyy>2026</gen:yyyy><gen:mm>5</gen:mm><gen:dd>1</gen:dd></WML00030>""" +
                    """<WML00040><WML00050>$name</WML00050></WML00040><WML00070>$amount</WML00070>""" +
                    (if (canceled) "<WML00090><kubun_CD>1</kubun_CD></WML00090>" else "") + "</WML00010>"
            }
            val total = rows.filterNot { it.third }.sumOf { it.second }
            val ns = """xmlns="http://xml.e-tax.nta.go.jp/XSD/kyotsu" xmlns:gen="http://xml.e-tax.nta.go.jp/XSD/general""""
            val form = """<TEG830 ${if (wrapInData) "" else ns} VR="1.0" id="$id" softNM="portal" sakuseiNM="ポータル" sakuseiDay="2027-01-10"><TEG830-1 page="1">""" +
                """<WMA00000><gen:era>5</gen:era><gen:yy>8</gen:yy></WMA00000><WMB00000><kubun_CD>2</kubun_CD></WMB00000>""" +
                """<WMC00000>$donor</WMC00000><WMF00000>$total</WMF00000>""" +
                """<WMI00000><gen:era>5</gen:era><gen:yy>9</gen:yy><gen:mm>1</gen:mm><gen:dd>10</gen:dd></WMI00000><WMJ00000>ふるさとサイト</WMJ00000>""" +
                """<WML00000>$details</WML00000></TEG830-1></TEG830>"""
            val xml = (if (wrapInData) """<DATA $ns>$form</DATA>""" else form).let {
                if (!prefixed) it else it.replace("xmlns=\"http://xml.e-tax.nta.go.jp/XSD/kyotsu\"", "xmlns:k=\"http://xml.e-tax.nta.go.jp/XSD/kyotsu\"")
                    .replace(Regex("<(/?)(TEG830(?:-1)?|W[A-Z0-9]+|kubun_CD)\\b"), "<$1k:$2")
            }
            val doc = DonationCertificates.builder().parse(xml.byteInputStream())
            DonationCertificates.markIds(doc.documentElement)
            val target = doc.getElementsByTagNameNS("*", "TEG830").item(0) as Element
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val f = XMLSignatureFactory.getInstance("DOM")
            val c14n = if (exclusive) CanonicalizationMethod.EXCLUSIVE else CanonicalizationMethod.INCLUSIVE
            val ref = f.newReference(
                "#$id", f.newDigestMethod(if (sha1) DigestMethod.SHA1 else DigestMethod.SHA256, null),
                listOf(f.newTransform(Transform.ENVELOPED, null as TransformParameterSpec?), f.newTransform(c14n, null as TransformParameterSpec?)),
                null, null,
            )
            val si = f.newSignedInfo(
                f.newCanonicalizationMethod(c14n, null as C14NMethodParameterSpec?),
                f.newSignatureMethod(if (sha1) SignatureMethod.RSA_SHA1 else SignatureMethod.RSA_SHA256, null), Collections.singletonList(ref),
            )
            val kif = f.keyInfoFactory
            val ki = kif.newKeyInfo(listOf(kif.newKeyValue(kp.public)))
            f.newXMLSignature(si, ki, null, "Signature-$id", null).sign(DOMSignContext(kp.private, target).apply { defaultNamespacePrefix = "dsig" })
            val w = StringWriter()
            TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(w))
            return w.toString()
        }
    }

    @Test
    fun `ふるさと納税サイトの年間まとめ（TEG830）を読む。キャンセル分は除く`() {
        val xml = signedTeg830()
        // 画面で読み込みを試せるよう、ビルドディレクトリに残す
        java.io.File("build/sample-furusato-teg830.xml").writeText(xml)
        val c = DonationCertificates.parse(xml)
        assertEquals("TEG830", c.formId)
        assertEquals(2026, c.year)
        assertEquals("青色 太郎", c.donorName)
        assertEquals("ふるさとサイト", c.issuer)
        assertEquals(listOf("北海道○○町", "福岡県△△市"), c.donations.map { it.name })
        assertEquals(50_000, c.donations.sumOf { it.amount })
        assertEquals("2026-05-01", c.donations.first().date)
        assertTrue(c.donations.all { it.hometown })
        assertEquals(true, c.signatureValid)
    }

    @Test
    fun `改ざんされた証明書は署名が合わない`() {
        val tampered = signedTeg830().replace("<WML00070>30000</WML00070>", "<WML00070>300000</WML00070>")
        assertEquals(false, DonationCertificates.parse(tampered).signatureValid)
    }

    @Test
    fun `実際のポータルと同じ SHA-1 の署名も検証でき、改ざんは見つかる`() {
        val xml = signedTeg830(sha1 = true)
        assertTrue(xml.contains("rsa-sha1"))
        assertEquals(true, DonationCertificates.parse(xml).signatureValid)
        assertEquals(false, DonationCertificates.parse(xml.replace("<WML00070>30000</WML00070>", "<WML00070>300000</WML00070>")).signatureValid)
    }

    @Test
    fun `外部の URI を参照する署名は OK にしない`() {
        val external = signedTeg830()
            .replace("</dsig:SignedInfo>", "<dsig:Reference URI=\"http://example.com/x\"><dsig:DigestMethod Algorithm=\"http://www.w3.org/2001/04/xmlenc#sha256\"/><dsig:DigestValue>AA==</dsig:DigestValue></dsig:Reference></dsig:SignedInfo>")
        assertEquals(false, DonationCertificates.parse(external).signatureValid)
    }

    @Test
    fun `同じ id の様式を2つ並べて署名をすり替えても OK にしない`() {
        val genuine = signedTeg830(wrapInData = true)
        val inner = genuine.substring(genuine.indexOf("<TEG830 "), genuine.indexOf("</DATA>"))
        val forged = inner.replace("<WML00070>30000</WML00070>", "<WML00070>3000000</WML00070>")
        val unsignedCopy = inner.replace(Regex("<dsig:Signature.*</dsig:Signature>", RegexOption.DOT_MATCHES_ALL), "")
        // 先頭の改ざん版に本物の署名、2つ目に署名なしの本物（Reference は後ろの同じ id を指しうる）
        val wrapped = genuine.replace(inner, forged + unsignedCopy)
        assertEquals(false, DonationCertificates.parse(wrapped).signatureValid)
    }

    @Test
    fun `MD5 の署名は OK にしない`() {
        val md5 = signedTeg830().replace("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", "http://www.w3.org/2001/04/xmldsig-more#rsa-md5")
        assertEquals(false, DonationCertificates.parse(md5).signatureValid)
    }

    @Test
    fun `様式の一部だけに付いた署名では OK にしない`() {
        // 署名の対象（Reference URI）を、様式ではなく存在しない別の id にすり替える
        val partial = signedTeg830().replace("URI=\"#TEG83020270110093000123001\"", "URI=\"#other\"")
        assertEquals(false, DonationCertificates.parse(partial).signatureValid)
    }

    @Test
    fun `署名がなければ null（検証できない）`() {
        val noSig = signedTeg830().replace(Regex("<dsig:Signature.*</dsig:Signature>", RegexOption.DOT_MATCHES_ALL), "")
        assertNull(DonationCertificates.parse(noSig).signatureValid)
    }

    @Test
    fun `DATA に包まれていても読め、取り出した要素の署名も合う`() {
        val c = DonationCertificates.parse(signedTeg830(wrapInData = true))
        assertEquals(true, c.signatureValid)
        assertEquals(true, DonationCertificates.parse(c.element).signatureValid)
    }

    @Test
    fun `証明書でない XML や壊れたファイルは読まない`() {
        assertFailsWith<IllegalArgumentException> { DonationCertificates.parse("<a/>") }
        assertFailsWith<IllegalArgumentException> { DonationCertificates.parse("not xml") }
        // 外部実体（XXE）は読まない
        assertFailsWith<IllegalArgumentException> {
            DonationCertificates.parse("""<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><a>&x;</a>""")
        }
    }
}

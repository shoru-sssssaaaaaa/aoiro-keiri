package jp.aoiro.keiri.etax

import jp.aoiro.keiri.db.TaxFiler
import jp.aoiro.keiri.domain.ConsumptionTaxInputs
import jp.aoiro.keiri.domain.ConsumptionTaxMethod
import jp.aoiro.keiri.domain.ConsumptionTaxReturnFigures
import java.time.LocalDate

/**
 * 消費税及び地方消費税の確定申告（手続 RSH0010 一般・個人）の e-Tax データ（.xtx）。
 * 2割特例（インボイス登録で課税事業者になった個人、令和8年分まで）用に、
 * 申告書（一般用）第一表・第二表（SHA010）と付表6（SHB070）を書き出す。
 */
object ConsumptionTaxXtx {
    const val PROCEDURE = "RSH0010"
    const val PROCEDURE_VERSION = "26.0.0"
    const val SHA010_VERSION = "10.0"
    const val SHB070_VERSION = "1.0"
    const val IT_VERSION = "1.5"

    val supportedYears = 2026..2026

    private const val NS_SHOHI = "http://xml.e-tax.nta.go.jp/XSD/shohi"
    private const val NS_GENERAL = "http://xml.e-tax.nta.go.jp/XSD/general"

    fun fileName(year: Int) = "shohi_${year}.xtx"

    fun build(
        year: Int,
        filer: TaxFiler,
        figures: ConsumptionTaxReturnFigures,
        inputs: ConsumptionTaxInputs,
        myNumber: String?,
        today: LocalDate = LocalDate.now(),
    ): String {
        require(year in supportedYears) { "消費税の e-Tax 用ファイルは令和8年分（2026年分）に対応しています" }
        require(figures.method == ConsumptionTaxMethod.SPECIAL_20) { "e-Tax 用ファイルは2割特例の申告に対応しています" }
        val missing = filer.missingForEtax()
        require(missing.isEmpty()) { "申告者の情報が足りません: ${missing.joinToString("・")}" }
        require(myNumber == null || myNumber.matches(Regex("\\d{12}"))) { "マイナンバーは12桁の数字です" }

        val from = LocalDate.of(year, 1, 1)
        val to = LocalDate.of(year, 12, 31)
        val f = figures
        val data = El("DATA").attr("xmlns", NS_SHOHI).attr("xmlns:gen", NS_GENERAL).attr("id", "DATA")
        data.el(PROCEDURE) {
            attr("VR", PROCEDURE_VERSION)
            attr("id", PROCEDURE)
            catalog(listOf("SHA010-1", "SHB070-1"))
            el("CONTENTS") {
                attr("id", "CONTENTS")
                el("IT") {
                    attr("VR", IT_VERSION)
                    attr("id", "IT")
                    el("ZEIMUSHO") {
                        attr("ID", "ZEIMUSHO")
                        text("gen:zeimusho_CD", filer.taxOfficeCode)
                        text("gen:zeimusho_NM", filer.taxOfficeName)
                    }
                    leaf("NOZEISHA_ID", filer.etaxUserId, "ID" to "NOZEISHA_ID")
                    if (myNumber != null) el("NOZEISHA_BANGO") { attr("ID", "NOZEISHA_BANGO"); text("gen:kojinbango", myNumber) }
                    leaf("NOZEISHA_NM_KN", etaxText(filer.nameKana, 60), "ID" to "NOZEISHA_NM_KN")
                    leaf("NOZEISHA_NM", etaxText(filer.name, 30), "ID" to "NOZEISHA_NM")
                    if (filer.zipCode.length == 7) zip("NOZEISHA_ZIP", filer.zipCode, "NOZEISHA_ZIP")
                    leaf("NOZEISHA_ADR", etaxText(filer.address, 60), "ID" to "NOZEISHA_ADR")
                    if (filer.tradeName.isNotEmpty()) leaf("NOZEISHA_YAGO", etaxText(filer.tradeName, 30), "ID" to "NOZEISHA_YAGO")
                    if (filer.phone.isNotEmpty()) tel("NOZEISHA_TEL", filer.phone, "NOZEISHA_TEL")
                    // 個人は「代表者氏名又は氏名」欄に本人の氏名を書く
                    leaf("DAIHYO_NM_KN", etaxText(filer.nameKana, 60), "ID" to "DAIHYO_NM_KN")
                    leaf("DAIHYO_NM", etaxText(filer.name, 30), "ID" to "DAIHYO_NM")
                    el("TETSUZUKI") {
                        attr("ID", "TETSUZUKI")
                        text("procedure_CD", PROCEDURE)
                        text("procedure_NM", "消費税及び地方消費税申告(一般・個人)")
                    }
                    yymmdd("KAZEI_KIKAN_FROM", from, "KAZEI_KIKAN_FROM")
                    yymmdd("KAZEI_KIKAN_TO", to, "KAZEI_KIKAN_TO")
                    el("SHINKOKU_KBN") {
                        attr("ID", "SHINKOKU_KBN")
                        text("kubun_CD", "1")
                        text("kubun_NM", "確定")
                    }
                }

                el("SHA010") {
                    formAttributes(SHA010_VERSION, "SHA010-1", filer, today)
                    el("SHA010-1") {
                        attr("page", "1")
                        el("AAI00000") {
                            ref("AAI00020", "ZEIMUSHO")
                            ref("AAI00030", "NOZEISHA_ADR")
                            if (filer.phone.isNotEmpty()) ref("AAI00040", "NOZEISHA_TEL")
                            el("AAI00050") {
                                ref("AAI00060", "NOZEISHA_NM_KN")
                                ref("AAI00070", "NOZEISHA_NM")
                            }
                            if (myNumber != null) ref("AAI00080", "NOZEISHA_BANGO")
                            el("AAI00090") {
                                ref("AAI00100", "DAIHYO_NM_KN")
                                ref("AAI00110", "DAIHYO_NM")
                            }
                            el("AAI00120") {
                                ref("AAI00130", "KAZEI_KIKAN_FROM")
                                ref("AAI00140", "KAZEI_KIKAN_TO")
                            }
                            ref("AAI00150", "SHINKOKU_KBN")
                        }
                        el("AAJ00000") {
                            amount("AAJ00010", f.base)
                            amount("AAJ00020", f.tax)
                            el("AAJ00040") {
                                amount("AAJ00050", f.deduction)
                                amount("AAJ00080", f.deduction)
                            }
                            amountIfNonZero("AAJ00090", f.shortfallRefund)
                            amount("AAJ00100", f.netTax)
                            amountIfNonZero("AAJ00110", f.interimNational)
                            amount("AAJ00120", f.nationalPayable)
                            amountIfNonZero("AAJ00130", f.nationalInterimRefund)
                            el("AAJ00170") {
                                amount("AAJ00180", f.taxableSalesForRatio)
                                amount("AAJ00190", f.allSalesForRatio)
                            }
                        }
                        el("AAK00000") {
                            el("AAK00010") { amount("AAK00030", f.localBase) }
                            el("AAK00040") { amount("AAK00060", f.localTax) }
                            amountIfNonZero("AAK00070", f.interimLocal)
                            amount("AAK00080", f.localPayable)
                            amountIfNonZero("AAK00090", f.localInterimRefund)
                            amount("AAK00130", f.total)
                        }
                        el("AAM00000") {
                            kubun("AAM00010", 2)
                            // 8: 税額控除に係る経過措置の適用（2割特例）
                            kubun("AAM00020", 8)
                            // 基準期間の課税売上高は千円単位
                            amount("AAM00030", inputs.basePeriodSales / 1000)
                        }
                    }
                    el("SHA010-2") {
                        attr("page", "1")
                        el("AAN00000") {
                            ref("AAN00010", "NOZEISHA_ADR")
                            if (filer.phone.isNotEmpty()) ref("AAN00020", "NOZEISHA_TEL")
                            el("AAN00030") {
                                ref("AAN00040", "NOZEISHA_NM_KN")
                                ref("AAN00050", "NOZEISHA_NM")
                            }
                            el("AAN00060") {
                                ref("AAN00070", "DAIHYO_NM_KN")
                                ref("AAN00080", "DAIHYO_NM")
                            }
                            el("AAN00090") {
                                ref("AAN00100", "KAZEI_KIKAN_FROM")
                                ref("AAN00110", "KAZEI_KIKAN_TO")
                            }
                            ref("AAN00120", "SHINKOKU_KBN")
                        }
                        amount("AAP00000", f.base)
                        el("AAQ00000") {
                            amountIfNonZero("AAQ00040", f.sales8)
                            amountIfNonZero("AAQ00050", f.sales10)
                            amount("AAQ00060", f.salesTotal)
                        }
                        amount("AAS00000", f.tax)
                        el("AAT00000") {
                            amountIfNonZero("AAT00040", f.tax8)
                            amountIfNonZero("AAT00050", f.tax10)
                        }
                        el("AAW00000") {
                            amount("AAW00010", f.localBase)
                            amount("AAW00040", f.localBase)
                        }
                    }
                }

                el("SHB070") {
                    formAttributes(SHB070_VERSION, "SHB070-1", filer, today)
                    el("AYA00000") {
                        el("AYA00010") {
                            ref("AYA00020", "KAZEI_KIKAN_FROM")
                            ref("AYA00030", "KAZEI_KIKAN_TO")
                        }
                        ref("AYA00040", "NOZEISHA_NM")
                    }
                    el("AYB00000") {
                        el("AYB00010") { amount("AYB00020", f.sales8); amount("AYB00030", f.sales10); amount("AYB00040", f.salesTotal) }
                        el("AYB00050") { amount("AYB00060", f.base8); amount("AYB00070", f.base10); amount("AYB00080", f.base) }
                        el("AYB00090") { amount("AYB00100", f.tax8); amount("AYB00110", f.tax10); amount("AYB00120", f.tax) }
                        el("AYB00210") { amount("AYB00220", f.tax8); amount("AYB00230", f.tax10); amount("AYB00240", f.tax) }
                    }
                    el("AYC00000") {
                        el("AYC00010") { amount("AYC00020", f.deduction8); amount("AYC00030", f.deduction10); amount("AYC00040", f.deduction) }
                    }
                }
            }
        }
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        data.write(sb)
        return sb.append('\n').toString()
    }

    private fun El.formAttributes(version: String, id: String, f: TaxFiler, today: LocalDate) {
        attr("VR", version)
        attr("id", id)
        attr("page", "1")
        attr("softNM", IncomeTaxXtx.SOFT_NAME)
        attr("sakuseiNM", f.name)
        attr("sakuseiDay", today.toString())
    }
}

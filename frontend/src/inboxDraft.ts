import type { Account, InboxItem, JournalEntryInput, TaxCategory } from './api'
import { issueProblem, toIssue, type IssueDraft } from './equipment'

const INVOICE_NO = /^T\d{13}$/

/** 受信箱の1件を仕訳にするための入力内容 */
export interface Draft {
  description: string
  amount: string
  date: string
  accountId?: number
  taxCode: string
  paymentCode: string
  partner: string
  invoiceNo: string
  /** 資産管理番号を付けるとき */
  issue?: IssueDraft
}

/** AI の読み取り結果から入力内容の初期値を作る。読めなかった項目は空欄・既定値にする */
export function draftFrom(item: InboxItem, expenseAccounts: Account[], taxes: TaxCategory[], payment: string, todayStr: string): Draft {
  const sg = item.suggestion
  const account = (sg?.accountCode && expenseAccounts.find((a) => a.code === sg.accountCode))
    || expenseAccounts.find((a) => a.code === '510') || expenseAccounts[0]
  let taxCode = account?.defaultTaxCode ?? 'OUT'
  // 8%だけのレシート（食料品など）は軽減税率にする
  if (sg?.amount8 && !sg.amount10 && taxes.some((t) => t.code === 'PURCH8')) taxCode = 'PURCH8'
  return {
    description: sg?.description ?? '',
    amount: sg?.totalAmount ? String(sg.totalAmount) : '',
    date: sg?.transactionDate ?? todayStr,
    accountId: account?.id,
    taxCode,
    paymentCode: payment,
    partner: sg?.partner ?? '',
    invoiceNo: sg?.invoiceNo ?? '',
  }
}

/** 登録できる内容か。だめなら理由を返す */
export function draftProblem(d: Draft): string | null {
  const amount = Number(d.amount)
  if (!Number.isInteger(amount) || amount <= 0) return '金額を入れてください'
  if (!d.date) return '日付を入れてください'
  if (!d.accountId) return '科目を選んでください'
  if (d.invoiceNo.trim() && !INVOICE_NO.test(d.invoiceNo.trim())) return '登録番号は T と13桁の数字です'
  return issueProblem(d.issue)
}

/** 登録する仕訳。内容に足りないところがあれば null */
export function draftEntry(d: Draft, accounts: Account[]): JournalEntryInput | null {
  const payment = accounts.find((a) => a.code === d.paymentCode)
  if (!payment || !d.accountId || draftProblem(d)) return null
  const amount = Number(d.amount)
  return {
    entryDate: d.date,
    description: d.description.trim(),
    partner: d.partner.trim() || undefined,
    partnerInvoiceNo: d.invoiceNo.trim() || undefined,
    equipment: toIssue(d.issue),
    lines: [
      { side: 'D', accountId: d.accountId, amount, taxCode: d.taxCode },
      { side: 'C', accountId: payment.id, amount },
    ],
  }
}

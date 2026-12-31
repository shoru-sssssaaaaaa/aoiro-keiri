import type { Errand, Invoice, InvoiceInput } from './api'
import { shiftMonth } from './invoice'

/** 請求書が何月分か（yyyy-MM）。対象期間があればその月、なければ発行日の月 */
export const invoiceMonth = (i: Pick<InvoiceInput, 'periodFrom' | 'issueDate'>) => (i.periodFrom ?? i.issueDate).slice(0, 7)

export interface InvoiceDraft {
  /** もとにした前の月の請求書 */
  source: Invoice
  /** 1か月進めた内容（請求書番号は作るときに決める） */
  input: InvoiceInput
}

const addMonths = (month: string, n: number) => {
  const [y, m] = month.split('-').map(Number)
  const d = new Date(y, m - 1 + n, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

/**
 * 今月までに作る請求書の下書き。先月か先々月に請求した相手に、翌月分がまだなければすすめる。
 * もっと前で止まっている相手は、仕事が終わったとみなして出さない。
 */
export function nextInvoiceDrafts(invoices: Invoice[], today: string): InvoiceDraft[] {
  const thisMonth = today.slice(0, 7)
  const count = (client: string, month: string) => invoices.filter((i) => i.input.clientName === client && invoiceMonth(i.input) === month).length
  return invoices
    .filter((inv) => {
      if (inv.nextHandled) return false
      const month = invoiceMonth(inv.input)
      const target = addMonths(month, 1)
      if (target > thisMonth || target < addMonths(thisMonth, -1)) return false
      // 請求書の画面から手で作ってあれば、同じ相手の枚数がそろっている
      return count(inv.input.clientName, target) < count(inv.input.clientName, month)
    })
    .map((source) => ({ source, input: shiftMonth(source.input) }))
    .sort((a, b) => invoiceMonth(a.input).localeCompare(invoiceMonth(b.input)) || a.source.id - b.source.id)
}

/** 期限までの日数。過ぎていればマイナス */
export const daysUntil = (date: string, today: string) => Math.round((Date.parse(date) - Date.parse(today)) / 86_400_000)

export const dueLabel = (date: string, today: string) => {
  const n = daysUntil(date, today)
  return n < 0 ? `${-n}日過ぎています` : n === 0 ? '今日まで' : `あと${n}日`
}

/** 早めに知らせる期限（30日以内と、過ぎたもの）と、まだ先の期限に分ける */
export function splitDeadlines(errands: Errand[], today: string, within = 30): { soon: Errand[]; later: Errand[] } {
  const list = errands.filter((e) => e.kind === 'DEADLINE' && e.dueOn)
  return {
    soon: list.filter((e) => daysUntil(e.dueOn!, today) <= within),
    later: list.filter((e) => daysUntil(e.dueOn!, today) > within),
  }
}

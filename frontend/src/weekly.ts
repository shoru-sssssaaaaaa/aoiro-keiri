import type { Chore, ChoreProposal, Errand, Invoice, InvoiceInput } from './api'
import { shiftMonth } from './invoice'

/** 請求書が何月分か（yyyy-MM）。対象期間があればその月、なければ発行日の月 */
export const invoiceMonth = (i: Pick<InvoiceInput, 'periodFrom' | 'issueDate'>) => (i.periodFrom ?? i.issueDate).slice(0, 7)

export interface InvoiceDraft {
  /** もとにした前の請求書 */
  source: Invoice
  /** 作る月（yyyy-MM） */
  month: string
  /** month まで進めた内容（請求書番号は作るときに決める） */
  input: InvoiceInput
}

const addMonths = (month: string, n: number) => {
  const [y, m] = month.split('-').map(Number)
  const d = new Date(y, m - 1 + n, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

/** 請求書の内容を、その月（yyyy-MM）の分まで1か月ずつ進める */
export function shiftToMonth(input: InvoiceInput, month: string): InvoiceInput {
  let next = input
  while (invoiceMonth(next) < month) next = shiftMonth(next)
  return next
}

/** 3か月分まとめての請求など。次がいつの分か決められないので、すすめない */
const longPeriod = (i: InvoiceInput) => !!i.periodFrom && !!i.periodTo && Date.parse(i.periodTo) - Date.parse(i.periodFrom) > 31 * 86_400_000

/**
 * 今月までに作る請求書の下書き。先月か先々月に請求した相手に、次の月の分がまだなければすすめる。
 * もっと前で止まっている相手は、仕事が終わったとみなして出さない。「この月は作らない」にした月は飛ばす。
 */
export function nextInvoiceDrafts(invoices: Invoice[], today: string): InvoiceDraft[] {
  const thisMonth = today.slice(0, 7)
  const count = (client: string, month: string) => invoices.filter((i) => i.input.clientName === client && invoiceMonth(i.input) === month).length
  return invoices
    .flatMap((source) => {
      const from = invoiceMonth(source.input)
      const skipped = source.nextSkippedMonth
      const month = addMonths(skipped && skipped > from ? skipped : from, 1)
      if (source.nextCreated || longPeriod(source.input) || month > thisMonth || month < addMonths(thisMonth, -1)) return []
      // 請求書の画面から手で作ってあれば、同じ相手の枚数がそろっている
      if (count(source.input.clientName, month) >= count(source.input.clientName, from)) return []
      return [{ source, month, input: shiftToMonth(source.input, month) }]
    })
    .sort((a, b) => a.month.localeCompare(b.month) || a.source.id - b.source.id)
}

/** 「2026-11」のように前の請求書の番号がその月を表していれば、作る月に置き換えた番号。そうでなければ null */
export function monthlyNumber(source: InvoiceInput, month: string): string | null {
  const from = invoiceMonth(source)
  for (const sep of ['-', '']) {
    const old = from.replace('-', sep)
    if (source.invoiceNo.includes(old)) return source.invoiceNo.replace(old, month.replace('-', sep))
  }
  return null
}

/** OK の前に見てほしいこと（前の月とそのまま同じにはならないところ） */
export function draftNotes({ source, input }: InvoiceDraft): string[] {
  const text = [...input.items.map((i) => i.name), input.notes].join(' ')
  const months = [...new Set([...text.matchAll(/\d{1,2}月(?!分)/g)].map((m) => m[0]))]
  return [
    ...(source.input.withholding && source.input.withholdingAmount != null ? ['前の請求書は源泉徴収税額を手で入れていました。この下書きは自動で計算した額です'] : []),
    ...(months.length > 0 ? [`請求項目か備考に「${months.join('」「')}」とあります。今回も合っているか確かめてください`] : []),
  ]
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

/** 入金があったなら、もう送ってある。売上に記帳しただけでは、送ったかどうか分からない */
const paid = (i: Invoice) => (!!i.paidEntry && !i.paidEntry.deleted) || (!!i.entry && !i.entry.deleted && i.entry.receivable === 0)

/** 会社管理者に「送ってよいですか」と聞く請求書。入金があれば、もう送ったとみなす */
export const invoicesToAnswer = (invoices: Invoice[]) => invoices.filter((i) => !i.sendApproved && !i.sent && !paid(i))

/** 送ってよいと言われて、まだ送っていない請求書 */
export const invoicesToSend = (invoices: Invoice[]) => invoices.filter((i) => i.sendApproved && !i.sent && !paid(i))

/** 選んだ減らし方 */
export const chosenProposal = (c: Chore): ChoreProposal | undefined => (c.chosen === null ? undefined : c.proposals?.[c.chosen])

/** 始めてよいか、会社管理者に聞く方法 */
export const choresToAnswer = (chores: Chore[]) => chores.filter((c) => !c.doneAt && !c.approved && chosenProposal(c)?.needsApproval)

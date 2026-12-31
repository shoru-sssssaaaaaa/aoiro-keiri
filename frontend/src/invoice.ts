import type { InvoiceInput, InvoiceTotals } from './api'
import { withholdingTaxOn } from './withholding'

/**
 * サーバーの InvoiceCalculator と同じ計算（入力中の合計表示用）。
 * 消費税は請求書1枚で1回だけ切り捨て、源泉徴収は税抜金額にかける。
 */
export function invoiceTotals(input: Pick<InvoiceInput, 'items' | 'taxMode' | 'taxRate' | 'withholding' | 'withholdingAmount'>): InvoiceTotals {
  const sum = input.items.reduce((s, i) => s + (Number.isFinite(i.amount) ? i.amount : 0), 0)
  const rate = input.taxRate
  let subtotal: number
  let tax: number
  if (input.taxMode === 'INCLUSIVE') {
    tax = sum > 0 ? Math.floor((sum * rate) / (100 + rate)) : 0
    subtotal = sum - tax
  } else {
    subtotal = sum
    tax = sum > 0 ? Math.floor((sum * rate) / 100) : 0
  }
  const total = subtotal + tax
  const withholdingTax = !input.withholding ? 0 : input.withholdingAmount ?? (subtotal > 0 ? withholdingTaxOn(subtotal) : 0)
  return { subtotal, tax, total, withholdingTax, billed: total - withholdingTax }
}

const pad = (n: number) => String(n).padStart(2, '0')
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`

/** その月の1日・末日（yyyy-MM-dd）。month は 1〜12 */
export const monthRange = (year: number, month: number) => ({
  from: iso(new Date(year, month - 1, 1)),
  to: iso(new Date(year, month, 0)),
})

/** 翌月末（支払期日の初期値） */
export const endOfNextMonth = (date: string) => {
  const [y, m] = date.split('-').map(Number)
  return iso(new Date(y, m + 1, 0))
}

/**
 * 前回の請求書をコピーして今月分を作るときの日付。
 * 対象期間・発行日・支払期日を1か月ずつ進め、表題・請求項目・備考の「2026年11月分」「11月分」も進める。
 */
export function shiftMonth(input: InvoiceInput): InvoiceInput {
  const next = (date: string | null, endOfMonth: boolean) => {
    if (!date) return date
    const [y, m, d] = date.split('-').map(Number)
    const last = new Date(y, m + 1, 0).getDate()
    const wasEnd = d === new Date(y, m, 0).getDate()
    return iso(new Date(y, m, endOfMonth && wasEnd ? last : Math.min(d, last)))
  }
  // 「2026年11月30日」のような日付は、何の日か分からないので変えない
  const text = (s: string) => s.replace(/(\d{4})年(\d{1,2})月(?!\d+日)|(?<!\d)(\d{1,2})月分/g, (_, y?: string, m?: string, only?: string) => {
    const month = Number(m ?? only)
    const next = month === 12 ? 1 : month + 1
    return y ? `${Number(y) + (month === 12 ? 1 : 0)}年${next}月` : `${next}月分`
  })
  return {
    ...input,
    title: text(input.title),
    items: input.items.map((i) => ({ ...i, name: text(i.name) })),
    notes: text(input.notes ?? ''),
    issueDate: next(input.issueDate, true)!,
    periodFrom: next(input.periodFrom, true),
    periodTo: next(input.periodTo, true),
    dueDate: next(input.dueDate, true),
    withholdingAmount: null,
  }
}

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
 * 対象期間・発行日・支払期日を1か月ずつ進め、表題の「2026年11月分」も進める。
 */
export function shiftMonth(input: InvoiceInput): InvoiceInput {
  const next = (date: string | null, endOfMonth: boolean) => {
    if (!date) return date
    const [y, m, d] = date.split('-').map(Number)
    const last = new Date(y, m + 1, 0).getDate()
    const wasEnd = d === new Date(y, m, 0).getDate()
    return iso(new Date(y, m, endOfMonth && wasEnd ? last : Math.min(d, last)))
  }
  const title = input.title.replace(/(\d{4})年(\d{1,2})月/, (_, y: string, m: string) => {
    const n = Number(m) === 12 ? { y: Number(y) + 1, m: 1 } : { y: Number(y), m: Number(m) + 1 }
    return `${n.y}年${n.m}月`
  })
  return {
    ...input,
    title,
    issueDate: next(input.issueDate, true)!,
    periodFrom: next(input.periodFrom, true),
    periodTo: next(input.periodTo, true),
    dueDate: next(input.dueDate, true),
    withholdingAmount: null,
  }
}

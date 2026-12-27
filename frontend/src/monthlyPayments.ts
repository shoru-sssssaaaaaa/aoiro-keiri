import type { MonthlyPayment, MonthlyPaymentMonth } from './api'

/** paid=記帳済み skipped=支払いなしにした missing=未登録 waiting=まだ支払日でない out=調べる期間の外 */
export type MonthlyStatus = 'paid' | 'skipped' | 'missing' | 'waiting' | 'out'

/** 支払日が土日・祝日でずれることがあるので、この日数を過ぎてから「未登録」にする */
export const GRACE_DAYS = 3

const pad = (n: number) => String(n).padStart(2, '0')

/** その月の支払日（yyyy-MM-dd）。決めていなければ月末 */
export function dueDate(payment: Pick<MonthlyPayment, 'dueDay'>, month: string): string {
  const [y, m] = month.split('-').map(Number)
  return `${month}-${pad(Math.min(payment.dueDay ?? 31, new Date(y, m, 0).getDate()))}`
}

export function statusOf(payment: MonthlyPayment, m: MonthlyPaymentMonth, today: string): MonthlyStatus {
  if (m.month < payment.startMonth || (payment.endMonth && m.month > payment.endMonth)) return 'out'
  if (m.entries.length > 0) return 'paid'
  if (m.skipped) return 'skipped'
  const [y, mo, d] = dueDate(payment, m.month).split('-').map(Number)
  const limit = new Date(y, mo - 1, d + GRACE_DAYS)
  return today > `${limit.getFullYear()}-${pad(limit.getMonth() + 1)}-${pad(limit.getDate())}` ? 'missing' : 'waiting'
}

export interface MissingPayment { payment: MonthlyPayment; month: string }

/** 未登録の支払い（古い月から） */
export function missingPayments(payments: MonthlyPayment[], today: string): MissingPayment[] {
  return payments
    .flatMap((payment) => payment.months.filter((m) => statusOf(payment, m, today) === 'missing').map((m) => ({ payment, month: m.month })))
    .sort((a, b) => a.month.localeCompare(b.month))
}

export const monthLabel = (month: string) => `${Number(month.slice(5))}月`

/** ホームに出す「家賃 11月、電気代 12月 ほか2件」。どの年かは、今年でないときだけ書く */
export function missingSummary(missing: MissingPayment[], year: number, max = 2): string {
  const names = missing.slice(0, max).map(({ payment, month }) => `${payment.name} ${month.startsWith(`${year}-`) ? '' : `${month.slice(0, 4)}年`}${monthLabel(month)}`)
  return `${names.join('、')}${missing.length > max ? ` ほか${missing.length - max}件` : ''} が未登録です`
}

/** 全角・半角、大文字・小文字、空白のちがいを無視する（サーバーの HouseholdAllocator.normalize と同じ） */
const normalize = (s: string) => s.normalize('NFKC').toLowerCase().replace(/\s+/g, '')

/** 抜けた月を登録するときの、取引登録の初期値。登録したら必ずこの支払いに当てはまるようにする */
export function draftFor(payment: MonthlyPayment, month: string, today: string) {
  const { last } = payment
  const day = payment.dueDay == null && last ? { dueDay: Number(last.date.slice(8)) } : payment
  const due = dueDate(day, month)
  const partner = last?.partner ?? ''
  const label = `${monthLabel(month)}分 ${payment.name}`
  const matches = !payment.keyword || normalize(`${partner} ${label}`).includes(normalize(payment.keyword))
  return {
    date: due > today ? today : due,
    description: matches ? label : `${label}（${payment.keyword}）`,
    partner,
    amount: last?.fixedAmount ?? null,
    invoiceNo: last?.partnerInvoiceNo ?? '',
    taxCode: last?.taxCode ?? null,
    paymentCode: last?.paymentCode ?? null,
  }
}

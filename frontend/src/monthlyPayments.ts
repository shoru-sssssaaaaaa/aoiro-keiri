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

/** その内容の取引が、どの支払いに当てはまるか（サーバーと同じ決め方: 最も長いキーワード、なければ科目全体） */
function winner(payments: MonthlyPayment[], accountId: number, month: string, text: string): MonthlyPayment | undefined {
  const own = payments.filter((p) => p.accountId === accountId && p.startMonth <= month && (!p.endMonth || month <= p.endMonth))
  const length = (p: MonthlyPayment) => normalize(p.keyword ?? '').length
  const hits = own.filter((p) => p.keyword && normalize(text).includes(normalize(p.keyword))).sort((a, b) => length(b) - length(a))
  return hits[0] ?? own.find((p) => !p.keyword)
}

/** 抜けた月を登録するときの、取引登録の初期値。登録したらこの支払いに当てはまる品名にする */
export function draftFor(payment: MonthlyPayment, payments: MonthlyPayment[], month: string, today: string) {
  const { last } = payment
  const day = payment.dueDay == null && last ? { dueDay: Number(last.date.slice(8)) } : payment
  const due = dueDate(day, month)
  const partner = last?.partner ?? ''
  const label = `${monthLabel(month)}分 ${payment.name}`
  const keyword = payment.keyword ? `（${payment.keyword}）` : ''
  // 名前にほかの支払いのキーワードが入っていると、そちらの分になってしまうので、名前を外す
  const description = [label, label + keyword, `${monthLabel(month)}分 ${payment.accountName}${keyword}`]
    .find((d) => winner(payments, payment.accountId, month, `${partner} ${d}`)?.id === payment.id) ?? label
  return {
    date: due > today ? today : due,
    description,
    partner,
    amount: last?.fixedAmount ?? null,
    invoiceNo: last?.partnerInvoiceNo ?? '',
    taxCode: last?.taxCode ?? null,
    paymentCode: last?.paymentCode ?? null,
  }
}

import { describe, expect, it } from 'vitest'
import type { MonthlyPayment } from './api'
import { draftFor, dueDate, missingPayments, missingSummary, statusOf } from './monthlyPayments'

const payment = (patch: Partial<MonthlyPayment> = {}): MonthlyPayment => ({
  id: 1, name: '電気代', accountId: 5, accountName: '水道光熱費', keyword: null, dueDay: 10, startMonth: '2026-02', endMonth: null, last: null,
  months: Array.from({ length: 12 }, (_, i) => ({ month: `2026-${String(i + 1).padStart(2, '0')}`, entries: [], skipped: false })),
  ...patch,
})
const status = (p: MonthlyPayment, month: number, today: string) => statusOf(p, p.months[month - 1], today)

describe('毎月の支払い', () => {
  it('支払日は、その月にない日なら月末にする', () => {
    expect(dueDate({ dueDay: 31 }, '2026-02')).toBe('2026-02-28')
    expect(dueDate({ dueDay: null }, '2026-04')).toBe('2026-04-30')
    expect(dueDate({ dueDay: 5 }, '2026-12')).toBe('2026-12-05')
  })

  it('支払日から3日を過ぎたら未登録にする', () => {
    const p = payment()
    expect(status(p, 3, '2026-03-13')).toBe('waiting')
    expect(status(p, 3, '2026-03-14')).toBe('missing')
    // 月末払いは年をまたいで待つ
    expect(status(payment({ dueDay: 31 }), 12, '2027-01-03')).toBe('waiting')
    expect(status(payment({ dueDay: 31 }), 12, '2027-01-04')).toBe('missing')
  })

  it('記帳済み・支払いなし・期間の外は未登録にしない', () => {
    const p = payment({ endMonth: '2026-05' })
    p.months[1].entries.push({ id: 1, date: '2026-02-10', amount: 5000 })
    p.months[2].skipped = true
    expect([1, 2, 3, 4, 5, 6].map((m) => status(p, m, '2026-12-31'))).toEqual(['out', 'paid', 'skipped', 'missing', 'missing', 'out'])
    expect(missingPayments([p, payment({ name: '家賃', startMonth: '2026-04', endMonth: '2026-04' })], '2026-12-31').map((m) => `${m.payment.name} ${m.month}`))
      .toEqual(['電気代 2026-04', '家賃 2026-04', '電気代 2026-05'])
  })

  it('ホームに出す文を作る', () => {
    const missing = missingPayments([payment({ startMonth: '2026-10' })], '2026-12-31')
    expect(missingSummary(missing.slice(0, 1), 2026)).toBe('電気代 10月 が未登録です')
    expect(missingSummary(missing, 2027)).toBe('電気代 2026年10月、電気代 2026年11月 ほか1件 が未登録です')
  })

  const draft = (p: MonthlyPayment, month: string, today: string, others: MonthlyPayment[] = []) => draftFor(p, [p, ...others], month, today)

  it('登録の初期値は前回の内容から作り、キーワードに必ず当てはまるようにする', () => {
    const last = { date: '2026-10-12', fixedAmount: null, partner: 'みどり電力', partnerInvoiceNo: null, taxCode: 'PURCH10', paymentCode: '290' }
    expect(draft(payment({ keyword: 'ﾐﾄﾞﾘ', last: { ...last, partner: 'ミドリ 電力' } }), '2026-11', '2026-12-27')).toMatchObject({ date: '2026-11-10', description: '11月分 電気代', partner: 'ミドリ 電力', amount: null })
    expect(draft(payment({ keyword: '東電', last }), '2026-11', '2026-12-27').description).toBe('11月分 電気代（東電）')
    expect(draft(payment({ dueDay: null, last }), '2026-11', '2026-12-27').date).toBe('2026-11-12')
    // まだ来ていない日付にはしない
    expect(draft(payment({ dueDay: 31 }), '2026-12', '2026-12-27').date).toBe('2026-12-27')
  })

  it('名前にほかの支払いのキーワードが入っていても、選んだ支払いに当てはまる品名にする', () => {
    const net = payment({ id: 2, name: 'ネット代', keyword: 'ネット', accountName: '通信費' })
    const phone = payment({ name: 'スマホ・ネット代', accountName: '通信費' })
    expect(draft(phone, '2026-11', '2026-12-27', [net]).description).toBe('11月分 通信費')
    expect(draft(net, '2026-11', '2026-12-27', [phone]).description).toBe('11月分 ネット代')
  })
})

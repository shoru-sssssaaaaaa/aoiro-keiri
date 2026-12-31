import { describe, expect, it } from 'vitest'
import type { Errand, Invoice } from './api'
import { dueLabel, nextInvoiceDrafts, splitDeadlines } from './weekly'

const inv = (id: number, month: string, client = 'A社', nextHandled = false) => ({
  id, nextHandled,
  input: { clientName: client, title: '', issueDate: `${month}-28`, periodFrom: `${month}-01`, periodTo: null, dueDate: null, items: [] },
}) as unknown as Invoice
const ids = (list: Invoice[], today: string) => nextInvoiceDrafts(list, today).map((d) => d.source.id)

describe('nextInvoiceDrafts', () => {
  it('先月の請求書から今月分をすすめ、内容を1か月進める', () => {
    const [d] = nextInvoiceDrafts([inv(1, '2026-12')], '2027-01-05')
    expect(d.source.id).toBe(1)
    expect(d.input.periodFrom).toBe('2027-01-01')
  })
  it('今月分があれば出さず、来月分はまだ出さない', () => {
    expect(ids([inv(1, '2026-11'), inv(2, '2026-12')], '2026-12-31')).toEqual([])
  })
  it('先月分が抜けていたら、先月分をすすめる。もっと前で止まっていたら出さない', () => {
    expect(ids([inv(1, '2026-10')], '2026-12-31')).toEqual([1])
    expect(ids([inv(1, '2026-09')], '2026-12-31')).toEqual([])
  })
  it('作った・作らないと決めたものは出さない。相手ごとに調べる', () => {
    expect(ids([inv(1, '2026-11', 'A社', true), inv(2, '2026-11', 'B社')], '2026-12-31')).toEqual([2])
  })
  it('同じ相手に月2枚なら、1枚作ったあとも残りを出す', () => {
    expect(ids([inv(1, '2026-11', 'A社', true), inv(2, '2026-11'), inv(3, '2026-12')], '2026-12-31')).toEqual([2])
  })
  it('対象期間がなければ発行日の月で見る', () => {
    const i = inv(1, '2026-11')
    i.input.periodFrom = null
    expect(ids([i], '2026-12-31')).toEqual([1])
  })
})

describe('期限', () => {
  const e = (id: number, dueOn: string | null, kind: Errand['kind'] = 'DEADLINE') => ({ id, kind, dueOn }) as Errand
  it('30日以内と過ぎたものを先に出す', () => {
    const r = splitDeadlines([e(1, '2026-12-30'), e(2, '2027-01-30'), e(3, '2027-01-31'), e(4, null, 'BUY')], '2026-12-31')
    expect(r.soon.map((x) => x.id)).toEqual([1, 2])
    expect(r.later.map((x) => x.id)).toEqual([3])
  })
  it('残りの日数を言葉にする', () => {
    expect(dueLabel('2027-01-03', '2026-12-31')).toBe('あと3日')
    expect(dueLabel('2026-12-31', '2026-12-31')).toBe('今日まで')
    expect(dueLabel('2026-12-30', '2026-12-31')).toBe('1日過ぎています')
  })
})

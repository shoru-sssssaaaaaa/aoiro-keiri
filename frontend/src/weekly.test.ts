import { describe, expect, it } from 'vitest'
import type { Chore, Errand, Invoice } from './api'
import { choresToAnswer, draftNotes, dueLabel, invoicesToAnswer, invoicesToSend, monthlyNumber, nextInvoiceDrafts, splitDeadlines } from './weekly'

const inv = (id: number, month: string, client = 'A社', nextCreated = false) => ({
  id, nextCreated, nextSkippedMonth: null,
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
  it('もう作ったものは出さない。相手ごとに調べる', () => {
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

describe('下書きの中身', () => {
  it('作らない月の次の月は、またすすめる', () => {
    const a = { ...inv(1, '2026-10'), nextSkippedMonth: '2026-11' }
    expect(ids([a], '2026-11-30')).toEqual([])
    expect(nextInvoiceDrafts([a], '2026-12-31')[0]).toMatchObject({ month: '2026-12', input: { periodFrom: '2026-12-01' } })
  })
  it('数か月分まとめた請求書はすすめない。20日締めはすすめる', () => {
    const q = inv(1, '2026-10')
    q.input.periodTo = '2026-12-31'
    expect(ids([q], '2026-12-31')).toEqual([])
    const cut = inv(2, '2026-11')
    Object.assign(cut.input, { periodFrom: '2026-10-21', periodTo: '2026-11-20' })
    expect(ids([cut], '2026-11-30')).toEqual([2])
  })
  it('月の番号は次の月に、連番はサーバーに任せる', () => {
    const i = inv(1, '2026-12').input
    expect(monthlyNumber({ ...i, invoiceNo: '2026-12' }, '2027-01')).toBe('2027-01')
    expect(monthlyNumber({ ...i, invoiceNo: 'A-202612-1' }, '2027-01')).toBe('A-202701-1')
    expect(monthlyNumber({ ...i, invoiceNo: 'ST-000002' }, '2027-01')).toBeNull()
  })
  it('手で入れた源泉徴収と、残っている月の名前を知らせる', () => {
    const a = inv(1, '2026-11')
    Object.assign(a.input, { withholding: true, withholdingAmount: 5000, notes: '12月末までにお願いします' })
    expect(draftNotes(nextInvoiceDrafts([a], '2026-12-31')[0])).toHaveLength(2)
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

describe('会社管理者に聞くこと', () => {
  const i = (patch: Partial<Invoice>) => ({ ...inv(1, '2026-12'), entry: null, paidEntry: null, sendApproved: false, sent: false, ...patch }) as Invoice
  const entry = (deleted: boolean, receivable = 0) => ({ id: 1, deleted, receivable }) as Invoice['entry']
  it('答えも送付も入金もない請求書だけ聞く（記帳しただけなら聞く）', () => {
    const list = [i({ id: 1 }), i({ id: 2, sendApproved: true }), i({ id: 3, sent: true }), i({ id: 4, entry: entry(false) }), i({ id: 5, entry: entry(true) }), i({ id: 6, entry: entry(false, 1000) }), i({ id: 7, entry: entry(false, 1000), paidEntry: entry(false) })]
    expect(invoicesToAnswer(list).map((x) => x.id)).toEqual([1, 5, 6])
    expect(invoicesToSend(list).map((x) => x.id)).toEqual([2])
  })
  it('OK がいる方法を選んで、まだ答えのないものだけ聞く', () => {
    const c = (id: number, patch: Partial<Chore>) => ({
      id, body: '', chosen: 0, approved: false, doneAt: null, proposals: [{ title: 'a', benefit: '', steps: [], needsApproval: true }, { title: 'b', benefit: '', steps: [], needsApproval: false }], ...patch,
    }) as Chore
    expect(choresToAnswer([c(1, {}), c(2, { chosen: null }), c(3, { chosen: 1 }), c(4, { approved: true }), c(5, { proposals: null, chosen: null })]).map((x) => x.id)).toEqual([1])
  })
})

import { describe, expect, it } from 'vitest'
import type { JournalEntry } from './api'
import { rankEntries } from './entryMatch'

const entry = (id: number, entryDate: string, amount: number, partner: string, extra: Partial<JournalEntry> = {}) => ({
  id, entryDate, partner, description: `品名${id}`, kind: 'NORMAL', deleted: false, receiptIds: [],
  lines: [{ side: 'D', accountName: '消耗品費', amount }, { side: 'C', accountName: '事業主借', amount }],
  ...extra,
}) as unknown as JournalEntry
const ids = (list: JournalEntry[]) => list.map((e) => e.id)

describe('rankEntries', () => {
  const list = [
    entry(1, '2026-11-01', 1100, '文具のミナト'),
    entry(2, '2026-11-18', 1100, '別の店'),
    entry(3, '2026-11-19', 5000, '文具のミナト'),
    entry(4, '2026-12-01', 800, 'カフェ'),
    entry(5, '2026-11-18', 1100, '', { kind: 'HOUSEHOLD' }),
    entry(6, '2026-11-18', 1100, '', { deleted: true }),
  ]

  it('金額・日付・取引先が近い順におすすめし、残りは新しい順に並べる', () => {
    const r = rankEntries(list, { amount: 1100, date: '2026-11-18', partner: '文具のミナト' }, '')
    expect(ids(r.suggested)).toEqual([2, 1, 3])
    expect(ids(r.others)).toEqual([4])
  })

  it('読み取り結果がなければおすすめは出さない', () => {
    const r = rankEntries(list, {}, '')
    expect(r.suggested).toEqual([])
    expect(ids(r.others)).toEqual([4, 3, 2, 1])
  })

  it('同じ条件なら証憑のない取引を先に出す', () => {
    const r = rankEntries([entry(8, '2026-11-18', 1100, '', { receiptIds: [1] }), entry(7, '2026-11-18', 1100, '')], { amount: 1100 }, '')
    expect(ids(r.suggested)).toEqual([7, 8])
  })

  it('取引先・日付・カンマ付きの金額で絞り込める', () => {
    expect(ids(rankEntries(list, {}, 'カフェ').others)).toEqual([4])
    expect(ids(rankEntries(list, {}, '2026/11/19').others)).toEqual([3])
    expect(ids(rankEntries(list, {}, '５,000円').others)).toEqual([3])
  })
})

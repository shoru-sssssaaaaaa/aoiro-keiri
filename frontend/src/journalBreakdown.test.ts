import { describe, expect, it } from 'vitest'
import type { Account, JournalEntry, Side } from './api'
import { breakdownItems, percent, tabAmount, toBreakdown, OTHER_KEY, type BreakdownItem } from './journalBreakdown'

const categories: Record<number, Account['category']> = { 1: 'ASSET', 2: 'EQUITY', 10: 'REVENUE', 20: 'EXPENSE', 21: 'EXPENSE' }
const categoryOf = (id: number) => categories[id]
const entry = (partner: string | null, ...lines: [Side, number, number][]): JournalEntry => ({
  id: 1, entryDate: '2026-11-01', description: '', partner, partnerInvoiceNo: null, kind: 'NORMAL', version: 1, deleted: false, receiptIds: [],
  lines: lines.map(([side, accountId, amount], i) => ({ side, accountId, amount, lineNo: i + 1, accountName: `科目${accountId}`, taxCode: 'OUT' })),
})
const item = (key: string, amount: number): BreakdownItem => ({ key, label: key, amount })

describe('tabAmount', () => {
  it('手数料を引かれた入金は、収入と支出の両方にそれぞれの金額で出す', () => {
    const e = entry('A社', ['D', 1, 99560], ['D', 20, 440], ['C', 10, 100000])
    expect(tabAmount(e, 'income', categoryOf)).toBe(100000)
    expect(tabAmount(e, 'expense', categoryOf)).toBe(440)
  })
  it('振替はどちらにも出さない', () => {
    const e = entry(null, ['D', 2, 5000], ['C', 1, 5000])
    expect(tabAmount(e, 'income', categoryOf)).toBeUndefined()
    expect(tabAmount(e, 'expense', categoryOf)).toBeUndefined()
  })
  it('返金や家事按分はマイナス、科目を選ぶとその科目の分だけ', () => {
    expect(tabAmount(entry(null, ['D', 2, 300], ['C', 20, 300]), 'expense', categoryOf)).toBe(-300)
    expect(tabAmount(entry(null, ['D', 20, 300], ['D', 21, 200], ['C', 1, 500]), 'expense', categoryOf, 21)).toBe(200)
  })
})

describe('breakdownItems', () => {
  it('支出は科目ごと、収入は取引先ごとに合計する', () => {
    const list = [
      entry('店', ['D', 20, 300], ['D', 21, 500], ['C', 1, 800]),
      entry(null, ['D', 2, 100], ['C', 20, 100]),
      entry('A社', ['D', 1, 1000], ['C', 10, 1000]),
      entry(null, ['D', 1, 50], ['C', 10, 50]),
    ]
    expect(breakdownItems(list, 'expense', categoryOf).map((i) => [i.label, i.amount])).toEqual([['科目21', 500], ['科目20', 200]])
    expect(breakdownItems(list, 'income', categoryOf).map((i) => [i.label, i.amount])).toEqual([['A社', 1000], ['取引先の記入なし', 50]])
  })
})

describe('toBreakdown', () => {
  const many = Array.from({ length: 10 }, (_, i) => item(`k${i}`, 100 - i))
  const order = many.map((i) => i.key)

  it('8件までは全部、9件以上は上位7件とその他にまとめる', () => {
    expect(toBreakdown(many.slice(0, 8), order).slices.map((s) => s.slot)).toEqual([1, 2, 3, 4, 5, 6, 7, 8])
    const b = toBreakdown(many, order)
    expect(b.slices).toHaveLength(8)
    expect(b.slices[7]).toMatchObject({ key: OTHER_KEY, slot: 0, amount: 93 + 92 + 91 })
    expect(b.others.map((i) => i.key)).toEqual(['k7', 'k8', 'k9'])
    expect(b.slices.reduce((s, x) => s + x.ratio, 0)).toBeCloseTo(1)
  })
  it('絞り込んでも同じ科目は同じ色で、色は重ならない', () => {
    const b = toBreakdown([item('k9', 50), item('k2', 30), item('k0', 10)], order)
    expect(b.slices.map((s) => [s.key, s.slot])).toEqual([['k9', 2], ['k2', 3], ['k0', 1]])
  })
  it('マイナスの科目は円に描かず、合計には含める', () => {
    const b = toBreakdown([item('a', 300), item('b', -100)], ['a', 'b'])
    expect(b.slices).toHaveLength(1)
    expect(b.negatives.map((i) => i.key)).toEqual(['b'])
    expect(b.total).toBe(200)
  })
  it('データがなければ空', () => {
    expect(toBreakdown([], [])).toEqual({ slices: [], others: [], negatives: [], total: 0 })
  })
})

it('percent', () => {
  expect([percent(0.004), percent(0.256), percent(1)]).toEqual(['1%未満', '26%', '100%'])
})

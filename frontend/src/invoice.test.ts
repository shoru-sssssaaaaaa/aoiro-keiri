import { describe, expect, it } from 'vitest'
import type { InvoiceInput } from './api'
import { endOfNextMonth, invoiceTotals, monthRange, shiftMonth } from './invoice'

const base = { items: [{ name: '開発', amount: 300_000 }], taxMode: 'EXCLUSIVE' as const, taxRate: 10, withholding: false, withholdingAmount: null }

describe('invoiceTotals', () => {
  it('外税・内税・源泉徴収をサーバーと同じに計算する', () => {
    expect(invoiceTotals(base)).toEqual({ subtotal: 300_000, tax: 30_000, total: 330_000, withholdingTax: 0, billed: 330_000 })
    expect(invoiceTotals({ ...base, items: [{ name: 'a', amount: 11_000 }], taxMode: 'INCLUSIVE', taxRate: 8 }))
      .toEqual({ subtotal: 10_186, tax: 814, total: 11_000, withholdingTax: 0, billed: 11_000 })
    expect(invoiceTotals({ ...base, withholding: true }).billed).toBe(299_370)
    expect(invoiceTotals({ ...base, withholding: true, withholdingAmount: 1 }).withholdingTax).toBe(1)
  })
})

describe('日付', () => {
  it('月の範囲と翌月末', () => {
    expect(monthRange(2026, 2)).toEqual({ from: '2026-02-01', to: '2026-02-28' })
    expect(endOfNextMonth('2026-11-30')).toBe('2026-12-31')
    expect(endOfNextMonth('2027-01-31')).toBe('2027-02-28')
  })
  it('前回の請求書を1か月進める（末日は末日のまま）', () => {
    const prev = { ...base, title: '2026年12月分', issueDate: '2026-11-30', periodFrom: '2026-11-01', periodTo: '2026-11-30', dueDate: '2026-12-31' } as unknown as InvoiceInput
    const next = shiftMonth(prev)
    expect(next.title).toBe('2027年1月分')
    expect(next.issueDate).toBe('2026-12-31')
    expect(next.periodFrom).toBe('2026-12-01')
    expect(next.periodTo).toBe('2026-12-31')
    expect(next.dueDate).toBe('2027-01-31')
    expect(shiftMonth({ ...prev, title: '12月分', items: [{ name: '11月分 開発', amount: 1 }], notes: '11月分です。2026年12月31日までに' }))
      .toMatchObject({ title: '1月分', items: [{ name: '12月分 開発' }], notes: '12月分です。2026年12月31日までに' })
    expect(shiftMonth({ ...prev, dueDate: '2027-01-31' }).dueDate).toBe('2027-02-28')
    expect(shiftMonth({ ...prev, dueDate: '2027-01-15' }).dueDate).toBe('2027-02-15')
  })
})

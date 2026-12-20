import { describe, expect, it } from 'vitest'
import type { Account, InboxItem, TaxCategory } from './api'
import { draftFrom, draftProblem } from './inboxDraft'

const acc = (id: number, code: string, name: string, tax = 'PURCH10'): Account =>
  ({ id, code, name, category: 'EXPENSE', statementLine: name, defaultTaxCode: tax, active: true })
const accounts = [acc(1, '510', '消耗品費'), acc(2, '521', '会議費'), acc(3, '516', '地代家賃', 'NONTAX')]
const taxes: TaxCategory[] = [
  { code: 'PURCH10', name: '課税仕入10%', kind: 'PURCHASE', rate: 10 },
  { code: 'PURCH8', name: '課税仕入8%（軽減）', kind: 'PURCHASE', rate: 8 },
]
const item = (suggestion: InboxItem['suggestion']): InboxItem => ({
  id: 1, receiptId: 1, status: suggestion ? 'READY' : 'FAILED', suggestion, error: null,
  contentType: 'image/jpeg', originalFilename: 'r.jpg', createdAt: '', entryId: null,
})
const sg = { transactionDate: '2026-11-18', totalAmount: 2420, partner: 'カフェ', invoiceNo: null, amount10: null, amount8: null, accountCode: '521', description: 'コーヒー', notes: [] }

describe('draftFrom', () => {
  it('AIの読み取り結果を入力欄に入れる', () => {
    const d = draftFrom(item(sg), accounts, taxes, '202', '2026-12-20')
    expect(d).toMatchObject({ amount: '2420', date: '2026-11-18', accountId: 2, taxCode: 'PURCH10', partner: 'カフェ', description: 'コーヒー', paymentCode: '202' })
    expect(draftProblem(d)).toBeNull()
  })

  it('8%だけのレシートは軽減税率にする', () => {
    expect(draftFrom(item({ ...sg, amount8: 2420 }), accounts, taxes, '290', '2026-12-20').taxCode).toBe('PURCH8')
    expect(draftFrom(item({ ...sg, amount8: 400, amount10: 2020 }), accounts, taxes, '290', '2026-12-20').taxCode).toBe('PURCH10')
  })

  it('読み取れなかったときは今日・消耗品費で、金額は空欄', () => {
    const d = draftFrom(item(null), accounts, taxes, '290', '2026-12-20')
    expect(d).toMatchObject({ amount: '', date: '2026-12-20', accountId: 1 })
    expect(draftProblem(d)).toBe('金額を入れてください')
  })

  it('一覧にない科目コードは使わない', () => {
    expect(draftFrom(item({ ...sg, accountCode: '999' }), accounts, taxes, '290', '2026-12-20').accountId).toBe(1)
  })
})

describe('draftProblem', () => {
  const ok = draftFrom(item(sg), accounts, taxes, '290', '2026-12-20')
  it('登録番号の形式を確かめる', () => {
    expect(draftProblem({ ...ok, invoiceNo: 'T123' })).toBe('登録番号は T と13桁の数字です')
    expect(draftProblem({ ...ok, invoiceNo: 'T1234567890123' })).toBeNull()
  })
  it('金額は正の整数', () => {
    expect(draftProblem({ ...ok, amount: '0' })).toBe('金額を入れてください')
    expect(draftProblem({ ...ok, amount: '1.5' })).toBe('金額を入れてください')
  })
})

describe('withFileType', () => {
  it('種類のないHEICは拡張子から補う', async () => {
    const { withFileType } = await import('./receiptImage')
    expect(withFileType(new File(['x'], 'IMG_1.HEIC', { type: '' })).type).toBe('image/heic')
    expect(withFileType(new File(['x'], 'a.pdf', { type: 'application/octet-stream' })).type).toBe('application/pdf')
    expect(withFileType(new File(['x'], 'a.jpg', { type: 'image/png' })).type).toBe('image/png')
  })
})

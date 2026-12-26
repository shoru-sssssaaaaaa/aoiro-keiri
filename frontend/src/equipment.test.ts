import { describe, expect, it } from 'vitest'
import type { Equipment } from './api'
import { filterEquipment, issueProblem, numbersLabel, toIssue } from './equipment'

const item = (assetNo: string, patch: Partial<Equipment> = {}): Equipment => ({
  id: 1, assetNo, name: 'いす', acquiredOn: null, cost: null, location: null, memo: null, entryId: null, entryDeleted: false, lastCheckedOn: null, disposedOn: null, version: 1, ...patch,
})

describe('資産管理番号', () => {
  it('チェックがなければ番号を付けず、2つ以上なら自動の番号にする', () => {
    expect(toIssue(undefined)).toBeUndefined()
    expect(toIssue({ quantity: '1', assetNo: ' PC-1 ' })).toEqual({ quantity: 1, assetNo: 'PC-1' })
    expect(toIssue({ quantity: '3', assetNo: 'PC-1' })).toEqual({ quantity: 3, assetNo: undefined })
  })

  it('個数を確かめる', () => {
    expect(issueProblem(undefined)).toBeNull()
    expect(issueProblem({ quantity: '50', assetNo: '' })).toBeNull()
    for (const quantity of ['', '0', '51', '1.5']) expect(issueProblem({ quantity, assetNo: '' })).not.toBeNull()
  })

  it('連番は範囲で、そうでなければ並べて出す', () => {
    expect(numbersLabel(['A-0001'])).toBe('A-0001')
    expect(numbersLabel(['A-0009', 'A-0010', 'A-0011'])).toBe('A-0009〜A-0011')
    expect(numbersLabel(['A-0001', 'A-0002', 'PC-1'])).toBe('A-0001、A-0002、PC-1')
  })

  it('使用中・未確認・手放した物と、番号や場所で絞り込む', () => {
    const list = [
      item('A-0001', { lastCheckedOn: '2026-03-01', location: '事務所' }), item('A-0002', { lastCheckedOn: '2025-12-31' }),
      item('A-0003', { disposedOn: '2026-05-01' }), item('CAM-1', { name: 'カメラ' }),
    ]
    const nos = (...args: [Parameters<typeof filterEquipment>[1], string]) => filterEquipment(list, args[0], args[1], 2026).map((e) => e.assetNo)
    expect(nos('using', '')).toEqual(['A-0001', 'A-0002', 'CAM-1'])
    expect(nos('unchecked', '')).toEqual(['A-0002', 'CAM-1'])
    expect(nos('disposed', '')).toEqual(['A-0003'])
    expect(nos('all', 'ｃａｍ')).toEqual(['CAM-1'])
    expect(nos('all', 'cam−1')).toEqual(['CAM-1'])
    expect(nos('all', 'camー1')).toEqual(['CAM-1'])
    expect(nos('all', '事務所')).toEqual(['A-0001'])
  })
})

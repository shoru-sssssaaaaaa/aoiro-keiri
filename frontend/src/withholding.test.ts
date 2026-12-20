import { describe, expect, it } from 'vitest'
import { withholdingTaxOn } from './withholding'

describe('withholdingTaxOn', () => {
  it('100万円以下は 10.21%', () => {
    expect(withholdingTaxOn(100_000)).toBe(10_210)
    expect(withholdingTaxOn(33_333)).toBe(3_403)
    expect(withholdingTaxOn(1_000_000)).toBe(102_100)
  })
  it('100万円を超える部分は 20.42%', () => {
    expect(withholdingTaxOn(1_500_000)).toBe(102_100 + 102_100)
  })
})

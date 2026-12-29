import { describe, expect, it } from 'vitest'
import { signedText, blueDeductionOptions, changeText, EMPTY_FORM, hasScenario, toRequest } from './taxOutlook'

describe('節税シミュレーターの入力', () => {
  it('空欄は0円、青色申告特別控除の空欄は「今のまま」として送る', () => {
    expect(toRequest(EMPTY_FORM)).toEqual({
      expectedSales: 0, expectedExpenses: 0, includeBusinessTax: true,
      scenario: { sales: 0, expenses: 0, donations: 0, mutualAid: 0, blueDeductionMaximum: null },
    })
    expect(toRequest({ ...EMPTY_FORM, donations: '30000', blueDeductionMaximum: '100000' }).scenario).toMatchObject({ donations: 30000, blueDeductionMaximum: 100000 })
  })

  it('年末までの見込みだけなら「もし」とは数えない', () => {
    expect(hasScenario({ ...EMPTY_FORM, expectedSales: '100000' })).toBe(false)
    expect(hasScenario({ ...EMPTY_FORM, expenses: '1' })).toBe(true)
    expect(hasScenario({ ...EMPTY_FORM, blueDeductionMaximum: '100000' })).toBe(true)
  })

  it('青色申告特別控除は年分で選べる額が違う', () => {
    expect(blueDeductionOptions(2026, 650_000).map((o) => o.value)).toEqual([550_000, 100_000])
    expect(blueDeductionOptions(2027, 650_000).map((o) => o.value)).toEqual([750_000, 100_000])
  })

  it('増減を言葉にする', () => {
    expect(changeText(-12300)).toBe('12,300円 減る')
    expect(changeText(500)).toBe('500円 増える')
    expect(changeText(0)).toBe('変わらない')
    expect([signedText(-12300), signedText(500), signedText(0)]).toEqual(['−12,300円', '+500円', '0円'])
  })
})

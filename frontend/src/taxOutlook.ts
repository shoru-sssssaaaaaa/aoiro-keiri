import type { LeverKind, OutlookRequest } from './api'

/** 画面の入力（AmountInput は文字列で持つ） */
export interface OutlookForm {
  expectedSales: string
  expectedExpenses: string
  sales: string
  expenses: string
  donations: string
  mutualAid: string
  /** '' は今のまま */
  blueDeductionMaximum: string
  includeBusinessTax: boolean
}

export const EMPTY_FORM: OutlookForm = {
  expectedSales: '', expectedExpenses: '', sales: '', expenses: '', donations: '', mutualAid: '', blueDeductionMaximum: '', includeBusinessTax: true,
}

const num = (s: string) => (s === '' ? 0 : Number(s))

export function toRequest(f: OutlookForm): OutlookRequest {
  return {
    expectedSales: num(f.expectedSales),
    expectedExpenses: num(f.expectedExpenses),
    includeBusinessTax: f.includeBusinessTax,
    scenario: {
      sales: num(f.sales), expenses: num(f.expenses), donations: num(f.donations), mutualAid: num(f.mutualAid),
      blueDeductionMaximum: f.blueDeductionMaximum === '' ? null : Number(f.blueDeductionMaximum),
    },
  }
}

/** 「もし」を1つでも入れているか（年末までの見込みは含めない） */
export function hasScenario(f: OutlookForm): boolean {
  const s = toRequest(f).scenario
  return s.sales + s.expenses + s.donations + s.mutualAid > 0 || s.blueDeductionMaximum !== null
}

/** 青色申告特別控除で選べる額（年分で変わる）。今の設定は除く */
export function blueDeductionOptions(year: number, current: number): { value: number; label: string }[] {
  return [
    ...(year >= 2027 ? [{ value: 750_000, label: '75万円（優良な電子帳簿＋e-Tax）' }] : []),
    { value: 650_000, label: '65万円（e-Tax で期限までに出す）' },
    ...(year < 2027 ? [{ value: 550_000, label: '55万円（紙で期限までに出す）' }] : []),
    { value: 100_000, label: '10万円（期限に遅れたとき など）' },
  ].filter((o) => o.value !== current)
}

export const LEVER_LABEL: Record<LeverKind, string> = {
  EXPENSES: '経費を足す',
  DONATIONS: 'ふるさと納税をする',
  MUTUAL_AID: 'iDeCo・小規模企業共済に入れる',
  SALES: '売上が増える',
  BLUE_DEDUCTION: '青色申告特別控除を変える',
}

/** 表の中の増減（−12,300円 / +500円） */
export function signedText(n: number): string {
  return `${n < 0 ? '−' : n > 0 ? '+' : ''}${Math.abs(n).toLocaleString('ja-JP')}円`
}

/** 「12,300円 減る」のように、増減を言葉で表す */
export function changeText(n: number): string {
  if (n === 0) return '変わらない'
  return `${Math.abs(n).toLocaleString('ja-JP')}円 ${n < 0 ? '減る' : '増える'}`
}

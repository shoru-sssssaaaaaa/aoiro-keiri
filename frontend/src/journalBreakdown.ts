import type { Account, JournalEntry } from './api'

export type JournalTab = 'expense' | 'income' | 'all'

/** 円グラフで色を分ける最大数。これより多いときは上位だけ色を付け、残りは「その他」にまとめる */
export const MAX_SLICES = 8

export interface BreakdownItem {
  key: string
  label: string
  amount: number
}

export interface Slice extends BreakdownItem {
  /** 色の番号（1〜MAX_SLICES）。「その他」は 0 */
  slot: number
  /** 全体に占める割合（0〜1） */
  ratio: number
}

export interface Breakdown {
  slices: Slice[]
  /** 「その他」にまとめた項目（金額の大きい順） */
  others: BreakdownItem[]
  /** 差し引きがマイナスで、円グラフに描けない項目 */
  negatives: BreakdownItem[]
  /** マイナスも含めた合計。仕訳帳の合計欄と一致する */
  total: number
}

export const OTHER_KEY = 'other'

/**
 * タブに出す金額。支出は費用の科目、収入は収益の科目の増減（返金や家事按分はマイナス）。
 * その科目の行がない仕訳は、そのタブに出さないので undefined
 */
export function tabAmount(e: JournalEntry, tab: 'expense' | 'income', categoryOf: (id: number) => Account['category'] | undefined, accountId?: number) {
  const category = tab === 'expense' ? 'EXPENSE' : 'REVENUE'
  const plus = tab === 'expense' ? 'D' : 'C'
  const lines = e.lines.filter((l) => categoryOf(l.accountId) === category && (accountId === undefined || l.accountId === accountId))
  if (lines.length === 0) return undefined
  return lines.reduce((s, l) => s + (l.side === plus ? l.amount : -l.amount), 0)
}

/** 支出は勘定科目ごと、収入は取引先ごとに合計する（金額の大きい順） */
export function breakdownItems(entries: JournalEntry[], tab: 'expense' | 'income', categoryOf: (id: number) => Account['category'] | undefined): BreakdownItem[] {
  const map = new Map<string, BreakdownItem>()
  const add = (key: string, label: string, amount: number) => {
    const item = map.get(key) ?? { key, label, amount: 0 }
    item.amount += amount
    map.set(key, item)
  }
  for (const e of entries) {
    if (tab === 'income') {
      const amount = tabAmount(e, 'income', categoryOf)
      const partner = e.partner?.trim() ?? ''
      if (amount !== undefined) add(`p:${partner}`, partner || '取引先の記入なし', amount)
    } else {
      for (const l of e.lines) {
        if (categoryOf(l.accountId) === 'EXPENSE') add(String(l.accountId), l.accountName, l.side === 'D' ? l.amount : -l.amount)
      }
    }
  }
  return [...map.values()].sort((a, b) => b.amount - a.amount)
}

/**
 * 円グラフの形にする。yearOrder は1年分の金額順のキーで、上位の科目の色を固定するために使う
 * （月や検索で絞り込んでも、同じ科目は同じ色のまま）。
 */
export function toBreakdown(items: BreakdownItem[], yearOrder: string[]): Breakdown {
  const positives = items.filter((i) => i.amount > 0).sort((a, b) => b.amount - a.amount)
  const sum = (list: BreakdownItem[]) => list.reduce((s, i) => s + i.amount, 0)
  const whole = sum(positives)
  const top = positives.length > MAX_SLICES ? positives.slice(0, MAX_SLICES - 1) : positives
  const others = positives.slice(top.length)

  const slots = new Map<string, number>()
  const fixed = yearOrder.slice(0, MAX_SLICES)
  for (const i of top) if (fixed.includes(i.key)) slots.set(i.key, fixed.indexOf(i.key) + 1)
  const free = Array.from({ length: MAX_SLICES }, (_, i) => i + 1).filter((s) => ![...slots.values()].includes(s))
  for (const i of top) if (!slots.has(i.key)) slots.set(i.key, free.shift()!)

  const slices: Slice[] = top.map((i) => ({ ...i, slot: slots.get(i.key)!, ratio: i.amount / whole }))
  if (others.length > 0) slices.push({ key: OTHER_KEY, label: `その他（${others.length}つ）`, amount: sum(others), slot: 0, ratio: sum(others) / whole })
  return { slices, others, negatives: items.filter((i) => i.amount < 0), total: sum(items) }
}

export const percent = (ratio: number) => (ratio > 0 && ratio < 0.01 ? '1%未満' : `${Math.round(ratio * 100)}%`)

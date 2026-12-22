import type { JournalEntry } from './api'

/** 証憑から分かっている内容（AI の読み取り結果など） */
export interface EntryHint {
  amount?: number | null
  date?: string | null
  partner?: string | null
}

export const entryAmount = (e: JournalEntry) => e.lines.filter((l) => l.side === 'D').reduce((s, l) => s + l.amount, 0)

export const entryTitle = (e: JournalEntry) =>
  e.description || e.partner || e.lines.filter((l) => l.side === 'D').map((l) => l.accountName).join('、')

const DAY = 24 * 60 * 60 * 1000

/** 証憑と取引の近さ。0 は「おすすめ」に出さない */
export function matchScore(e: JournalEntry, hint: EntryHint): number {
  // 源泉徴収や複数行の仕訳では、合計ではなく1行の金額が証憑と一致することもある
  const amount = hint.amount != null && (entryAmount(e) === hint.amount || e.lines.some((l) => l.amount === hint.amount))
  const days = hint.date ? Math.abs(Date.parse(e.entryDate) - Date.parse(hint.date)) / DAY : Infinity
  const a = e.partner?.trim()
  const b = hint.partner?.trim()
  const partner = !!a && !!b && (a.includes(b) || b.includes(a))
  // 金額が合うか、日付と取引先の両方が近いものだけを候補にする
  if (!amount && !(partner && days <= 7)) return 0
  return (amount ? 4 : 0) + (days === 0 ? 3 : days <= 7 ? 2 : days <= 45 ? 1 : 0) + (partner ? 2 : 0) + (e.receiptIds.length === 0 ? 1 : 0)
}

/** ひも付け先に選べる取引を、おすすめ（最大5件）とそれ以外（新しい順）に分ける */
export function rankEntries(entries: JournalEntry[], hint: EntryHint, query: string): { suggested: JournalEntry[]; others: JournalEntry[] } {
  const q = query.normalize('NFKC').trim().toLowerCase()
  const qAmount = q.replace(/[,¥円]/g, '')
  const byDate = entries
    .filter((e) => e.kind === 'NORMAL' && !e.deleted)
    .filter((e) => {
      if (!q) return true
      const text = [e.partner, e.description, e.entryDate, e.entryDate.replaceAll('-', '/'), ...e.lines.map((l) => l.accountName)].join(' ').normalize('NFKC').toLowerCase()
      return text.includes(q) || (/^\d+$/.test(qAmount) && [entryAmount(e), ...e.lines.map((l) => l.amount)].some((n) => String(n).includes(qAmount)))
    })
    .sort((a, b) => b.entryDate.localeCompare(a.entryDate) || b.id - a.id)
  const suggested = byDate
    .map((e) => ({ e, score: matchScore(e, hint) }))
    .filter((x) => x.score > 0)
    .sort((a, b) => b.score - a.score)
    .slice(0, 5)
    .map((x) => x.e)
  return { suggested, others: byDate.filter((e) => !suggested.includes(e)) }
}

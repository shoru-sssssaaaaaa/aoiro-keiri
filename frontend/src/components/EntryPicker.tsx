import { useEffect, useMemo, useState } from 'react'
import { api, yen, type JournalEntry } from '../api'
import { entryAmount, entryTitle, rankEntries, type EntryHint } from '../entryMatch'
import Icon from './Icon'

const PAGE = 30

/** 証憑をひも付ける、登録済みの取引を選ぶ。金額・日付が近い取引を上に出す */
export default function EntryPicker({ hint, onPick, onClose }: { hint: EntryHint; onPick: (e: JournalEntry, label: string) => void; onClose: () => void }) {
  const [entries, setEntries] = useState<JournalEntry[]>()
  const [query, setQuery] = useState('')
  const [limit, setLimit] = useState(PAGE)
  const [error, setError] = useState('')
  const [fromYear, setFromYear] = useState<number>()
  const [loadingOlder, setLoadingOlder] = useState(false)

  const loadOlder = (year: number) => {
    setLoadingOlder(true)
    api.journalEntries(year)
      .then((list) => { setEntries((cur) => [...(cur ?? []), ...list]); setFromYear(year); setError('') }, (e) => setError(e instanceof Error ? e.message : String(e)))
      .finally(() => setLoadingOlder(false))
  }

  // 今年と去年、証憑の日付がそれより前ならその年も
  const hintYear = Number(hint.date?.slice(0, 4)) || undefined
  useEffect(() => {
    let cancelled = false
    const y = new Date().getFullYear()
    // 日付の読み違いで何十年分も読まないよう、さかのぼるのは10年まで
    const from = Math.max(y - 10, Math.min(y - 1, hintYear ?? y))
    Promise.all(Array.from({ length: y - from + 1 }, (_, i) => api.journalEntries(from + i)))
      .then((lists) => { if (!cancelled) { setEntries(lists.flat()); setFromYear(from) } }, (e) => !cancelled && setError(e instanceof Error ? e.message : String(e)))
    return () => { cancelled = true }
  }, [hintYear])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose() }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const { suggested, others } = useMemo(
    () => rankEntries(entries ?? [], { amount: hint.amount, date: hint.date, partner: hint.partner }, query),
    [entries, hint.amount, hint.date, hint.partner, query],
  )
  const known = [hint.date?.replaceAll('-', '/'), hint.amount != null && yen(hint.amount), hint.partner].filter(Boolean).join(' ・ ')

  const row = (e: JournalEntry) => (
    <button key={e.id} type="button" className="entry-pick" onClick={() => onPick(e, `${entryTitle(e)} ${yen(entryAmount(e))}`)}>
      <span className="main">
        <span className="title">{entryTitle(e)}</span>
        <span className="sub">
          {[e.entryDate.replaceAll('-', '/'), e.description && e.partner, e.lines.filter((l) => l.side === 'D').map((l) => l.accountName).join('、'), e.receiptIds.length > 0 && `証憑 ${e.receiptIds.length}件あり`].filter(Boolean).join(' ・ ')}
        </span>
      </span>
      <span className="amount-col">{yen(entryAmount(e))}</span>
    </button>
  )

  return (
    <div className="modal-backdrop" onClick={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="entry-picker-title">
        <div className="modal-head">
          <h3 id="entry-picker-title">ひも付ける取引を選ぶ</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>
        {known && <p className="hint" style={{ marginTop: 0 }}>この証憑: {known}</p>}
        <input type="search" aria-label="取引を検索" value={query} placeholder="品名・取引先・科目・金額・日付で検索" onChange={(e) => { setQuery(e.target.value); setLimit(PAGE) }} />
        {error && <div className="notice error" style={{ marginTop: '0.75rem' }}><Icon name="alert" size={18} />{error}</div>}
        {entries === undefined && !error && <p className="hint"><span className="spinner" aria-hidden="true" /> 読み込み中…</p>}
        {suggested.length > 0 && <><p className="entry-pick-head">金額や日付が近い取引</p><div className="entry-pick-list">{suggested.map(row)}</div></>}
        {others.length > 0 && <><p className="entry-pick-head">{suggested.length > 0 ? 'そのほかの取引' : '取引（新しい順）'}</p><div className="entry-pick-list">{others.slice(0, limit).map(row)}</div></>}
        {others.length > limit && <button type="button" className="secondary block" onClick={() => setLimit(limit + PAGE)}>もっと見る（残り {others.length - limit} 件）</button>}
        {entries && suggested.length + others.length === 0 && <p className="hint">{query ? `${fromYear}年からの取引には、条件に合うものがありません。` : `${fromYear}年からの取引はありません。`}</p>}
        {fromYear !== undefined && others.length <= limit && (
          <button type="button" className="secondary block" disabled={loadingOlder} onClick={() => loadOlder(fromYear - 1)}>{loadingOlder ? '読み込み中…' : `${fromYear - 1}年の取引も探す`}</button>
        )}
      </div>
    </div>
  )
}

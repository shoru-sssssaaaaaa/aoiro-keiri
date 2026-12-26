import { useCallback, useEffect, useMemo, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, yen, type Account, type JournalEntry } from '../api'
import BreakdownChart from '../components/BreakdownChart'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { useToast } from '../components/Toast'
import { numbersLabel } from '../equipment'
import YearSelect from './YearSelect'
import { Term } from '../components/Term'
import { breakdownItems, tabAmount, toBreakdown, type JournalTab } from '../journalBreakdown'

const KIND_LABEL: Record<string, string> = { OPENING: '期首残高', HOUSEHOLD: '家事按分', DEPRECIATION: '減価償却' }

const TABS: { key: JournalTab; label: string }[] = [{ key: 'expense', label: '支出' }, { key: 'income', label: '収入' }, { key: 'all', label: 'すべて' }]

export default function JournalList() {
  const toast = useToast()
  const [params, setParams] = useSearchParams()
  const [entries, setEntries] = useState<JournalEntry[]>()
  const [accounts, setAccounts] = useState<Account[]>()
  const [accountsFailed, setAccountsFailed] = useState(false)
  const [query, setQuery] = useState('')
  const [month, setMonth] = useState('')
  const [accountId, setAccountId] = useState('')
  const tab: JournalTab = TABS.find((t) => t.key === params.get('tab'))?.key ?? 'expense'
  // 証憑の有無は経費だけの条件なので、収入タブでは使わない
  const noReceipt = params.get('filter') === 'no-receipt' && tab !== 'income'
  const [year, setYear] = useState(() => Number(params.get('year')) || new Date().getFullYear())

  const load = useCallback(() => {
    api.journalEntries(year).then(setEntries).catch((e) => toast('error', e.message))
  }, [year, toast])
  useEffect(load, [load])
  const loadAccounts = useCallback(() => {
    api.accounts().then((a) => { setAccounts(a); setAccountsFailed(false) })
      .catch((e) => { setAccountsFailed(true); toast('error', `科目を読み込めませんでした: ${e.message}`) })
  }, [toast])
  useEffect(loadAccounts, [loadAccounts])

  const category = useCallback((id: number) => accounts?.find((a) => a.id === id)?.category, [accounts])

  // 科目以外の条件で絞ったもの。円グラフは科目を選んでも全体の割合を見せるため、こちらから作る
  const beforeAccount = useMemo(() => {
    const q = query.trim().toLowerCase()
    return (entries ?? []).filter((e) => {
      if (month && Number(e.entryDate.slice(5, 7)) !== Number(month)) return false
      if (tab !== 'all' && tabAmount(e, tab, category) === undefined) return false
      if (noReceipt && !(e.kind === 'NORMAL' && e.receiptIds.length === 0 && e.lines.some((l) => l.side === 'D' && category(l.accountId) === 'EXPENSE'))) return false
      if (q) {
        const text = [e.partner, e.description, ...e.lines.map((l) => `${l.accountName} ${l.memo ?? ''} ${l.amount}`)].join(' ').toLowerCase()
        if (!text.includes(q)) return false
      }
      return true
    })
  }, [entries, query, month, tab, noReceipt, category])
  const filtered = useMemo(
    () => (accountId ? beforeAccount.filter((e) => e.lines.some((l) => l.accountId === Number(accountId))) : beforeAccount),
    [beforeAccount, accountId],
  )

  const breakdown = useMemo(() => {
    if (tab === 'all') return undefined
    const yearOrder = breakdownItems(entries ?? [], tab, category).map((i) => i.key)
    return toBreakdown(breakdownItems(beforeAccount, tab, category), yearOrder)
  }, [entries, beforeAccount, tab, category])

  const groups = useMemo(() => {
    const map = new Map<number, JournalEntry[]>()
    for (const e of filtered) {
      const m = Number(e.entryDate.slice(5, 7))
      map.set(m, [...(map.get(m) ?? []), e])
    }
    return [...map.entries()]
  }, [filtered])

  const amountOf = (e: JournalEntry) => e.lines.filter((l) => l.side === 'D').reduce((s, l) => s + l.amount, 0)
  // 収入・支出タブでは、そのタブの科目の分だけを出す（科目を選んでいればその科目の分だけ）
  const shownAmount = (e: JournalEntry) => (tab === 'all' ? amountOf(e) : tabAmount(e, tab, category, accountId ? Number(accountId) : undefined) ?? 0)
  const isIncome = (e: JournalEntry) => e.kind === 'NORMAL' && e.lines.some((l) => l.side === 'C' && category(l.accountId) === 'REVENUE')
  const isExpense = (e: JournalEntry) => e.kind === 'NORMAL' && e.lines.some((l) => l.side === 'D' && category(l.accountId) === 'EXPENSE')
  // 科目の増減で合計する（家事按分・減価償却も反映され、集計画面と一致する）
  const sumBy = (cat: string, sign: 'D' | 'C') => filtered.reduce((s, e) => s + e.lines
    .filter((l) => category(l.accountId) === cat)
    .reduce((t, l) => t + (l.side === sign ? l.amount : -l.amount), 0), 0)
  const tabTotal = filtered.reduce((s, e) => s + shownAmount(e), 0)
  const totals = { income: sumBy('REVENUE', 'C'), expense: sumBy('EXPENSE', 'D') }

  const remove = async (e: JournalEntry) => {
    if (!window.confirm(`${e.entryDate} の仕訳（${yen(amountOf(e))}）を削除しますか？\n削除の履歴は残ります。`)) return
    try {
      const numbers = (await api.equipment(e.id)).map((x) => x.assetNo)
      const withNumbers = numbers.length > 0 && window.confirm(`この仕訳には資産管理番号 ${numbersLabel(numbers)} が付いています。番号も「備品管理」から消しますか？\nまちがえて登録したときは「OK」、物が手元にあって番号を残すときは「キャンセル」を押してください（どちらでも仕訳は削除します）。`)
      await (withNumbers ? api.undoEntry(e.id, e.version) : api.deleteEntry(e.id, e.version))
      toast('success', '仕訳を削除しました')
      load()
    } catch (err) {
      toast('error', String(err))
    }
  }

  const clearFilters = () => {
    setQuery('')
    setMonth('')
    setAccountId('')
    setParams({ tab })
  }
  const changeTab = (next: JournalTab) => {
    setAccountId('')
    setParams(noReceipt && next !== 'income' ? { tab: next, filter: 'no-receipt' } : { tab: next })
  }
  const tabLabel = tab === 'income' ? '収入' : tab === 'expense' ? '支出' : '仕訳'
  const accountName = accounts?.find((a) => a.id === Number(accountId))?.name
  const accountOptions = (accounts ?? []).filter((a) => tab === 'all' || a.category === (tab === 'income' ? 'REVENUE' : 'EXPENSE'))
  // 訂正画面から戻ったときに同じタブを開く
  const from = { from: `?${params}` }
  const filtering = query || month || accountId || noReceipt

  // 見出しは品名（摘要）を優先し、取引先は下に小さく出す
  const title = (e: JournalEntry) => KIND_LABEL[e.kind] ?? (e.description || e.partner || e.lines.filter((l) => l.side === 'D').map((l) => l.accountName).join('、'))
  const subtitle = (e: JournalEntry) => (e.kind !== 'NORMAL' ? e.description : e.description && e.partner) || ''

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>仕訳帳</h2>
          <p>登録した<Term name="仕訳" />の一覧です。行を押すと訂正や<Term name="証憑" />の確認ができます</p>
        </div>
        <Link className="button" to="/journal/new" state={from}><Icon name="plus" size={18} />仕訳を入力</Link>
      </div>

      <div className="segmented journal-tabs" role="group" aria-label="収入・支出の切り替え">
        {TABS.map((t) => <button key={t.key} type="button" className={tab === t.key ? 'active' : ''} aria-pressed={tab === t.key} onClick={() => changeTab(t.key)}>{t.label}</button>)}
      </div>
      {tab !== 'all' && <p className="hint">{tab === 'expense' ? '経費の科目を使った仕訳です。' : '売上・雑収入の仕訳です。'}口座間の振替や固定資産の購入などは「すべて」に出ます。</p>}

      <div className="card">
        <div className="search journal-filters">
          <label className="span-all">
            検索
            <input type="search" value={query} placeholder="品名・取引先・科目・金額" onChange={(e) => setQuery(e.target.value)} />
          </label>
          <YearSelect year={year} onChange={setYear} />
          <label>
            月
            <select value={month} onChange={(e) => setMonth(e.target.value)}>
              <option value="">すべて</option>
              {Array.from({ length: 12 }, (_, i) => <option key={i} value={i + 1}>{i + 1}月</option>)}
            </select>
          </label>
          <label>
            科目
            <select value={accountId} onChange={(e) => setAccountId(e.target.value)}>
              <option value="">すべて</option>
              {accountOptions.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
        </div>
        {(tab !== 'income' || filtering) && <div className="row" style={{ marginTop: '0.75rem' }}>
          {tab !== 'income' && (
            <button type="button" className={`chip ${noReceipt ? 'active' : ''}`} onClick={() => setParams(noReceipt ? { tab } : { tab, filter: 'no-receipt', year: String(year) })}>
              <Icon name="clip" size={16} />証憑のない経費だけ
            </button>
          )}
          {filtering && <button type="button" className="chip" onClick={clearFilters}>条件をクリア</button>}
        </div>}
      </div>

      {breakdown && breakdown.slices.length > 0 && (
        <div className="card">
          <div className="card-head"><h2>{tab === 'expense' ? '支出の内訳（科目ごと）' : '収入の内訳（取引先ごと）'}</h2></div>
          {tab === 'expense' && <p className="hint">科目を押すと、下の一覧をその科目だけに絞り込みます。もう一度押すと戻ります。</p>}
          <BreakdownChart key={tab} data={breakdown} totalLabel={`${tabLabel}の合計`} selected={tab === 'expense' ? accountId || undefined : undefined}
            onSelect={tab === 'expense' ? (key) => setAccountId(key === accountId ? '' : key) : undefined} />
        </div>
      )}

      {/* 科目がわからないと収入・支出を分けられないので、0件・0円とは表示しない */}
      {accountsFailed && tab !== 'all' && (
        <div className="card">
          <EmptyState icon="alert" title="科目を読み込めなかったため、収入と支出を分けて表示できません">
            <div className="row"><button type="button" onClick={loadAccounts}>もう一度読み込む</button></div>
          </EmptyState>
        </div>
      )}

      {(accounts || tab === 'all') && <div className="summary-bar">
        <span><strong>{filtered.length}</strong> 件</span>
        {tab === 'all' ? (
          <>
            <span>売上 <strong>{yen(totals.income)}</strong></span>
            <span>経費 <strong>{yen(totals.expense)}</strong></span>
          </>
        ) : <span>{accountName ?? `${tabLabel}の合計`} <strong>{yen(tabTotal)}</strong></span>}
      </div>}

      {entries && accounts && filtered.length === 0 ? (
        <div className="card">
          <EmptyState icon={filtering ? 'search' : 'list'} title={filtering ? `条件に合う${tabLabel}はありません` : `${year}年の${tabLabel}はまだありません`}>
            {filtering ? '検索条件を変えてみてください。' : 'レシートを撮って登録するか、銀行・カードの明細を取り込みましょう。'}
            {!filtering && <div className="row"><Link className="button" to="/new">取引を登録</Link><Link className="button secondary" to="/import">明細を取り込む</Link></div>}
          </EmptyState>
        </div>
      ) : (
        groups.map(([m, list]) => (
          <div key={m}>
            <div className="month-head"><span>{year}年{m}月</span><span>{list.length} 件</span></div>
            <div className="card entry-table" style={{ padding: '0.25rem 0.75rem' }}>
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr><th>日付</th><th>品名・取引先</th><th><Term name="借方" /></th><th><Term name="貸方" /></th><th className="num">金額</th><th></th><th></th></tr>
                  </thead>
                  <tbody>
                    {list.map((e) => (
                      <tr key={e.id}>
                        <td>{e.entryDate.slice(5).replace('-', '/')}</td>
                        <td>
                          <Link to={`/journal/${e.id}`} state={from} style={{ color: 'inherit', textDecoration: 'none', fontWeight: 600 }}>{title(e)}</Link>
                          {e.kind !== 'NORMAL' && <span className="badge accent">自動</span>}
                          {subtitle(e) && <div className="hint" style={{ margin: 0 }}>{subtitle(e)}</div>}
                        </td>
                        <td>{e.lines.filter((l) => l.side === 'D').map((l) => l.accountName).join('、')}</td>
                        <td>{e.lines.filter((l) => l.side === 'C').map((l) => l.accountName).join('、')}</td>
                        <td className={`num ${isIncome(e) && tab !== 'expense' ? 'ok' : ''}`}><strong>{yen(shownAmount(e))}</strong></td>
                        <td>
                          {e.receiptIds.length > 0
                            ? e.receiptIds.map((id) => <a key={id} href={api.receiptFileUrl(id)} target="_blank" rel="noreferrer" title="証憑を開く"><Icon name="clip" size={18} /></a>)
                            : isExpense(e) && <span className="badge warn">証憑なし</span>}
                        </td>
                        <td className="actions">
                          <Link to={`/journal/${e.id}`} state={from}>{e.kind === 'NORMAL' ? '訂正' : '詳細'}</Link>
                          <button className="link" onClick={() => remove(e)}>削除</button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
            <div className="card entry-list" style={{ padding: '0 0.9rem' }}>
              {list.map((e) => (
                <Link key={e.id} to={`/journal/${e.id}`} state={from} className="entry-card">
                  <div className="main">
                    <div className="title">{title(e)}</div>
                    <div className="sub">
                      {e.entryDate.slice(5).replace('-', '/')}{subtitle(e) && ` ・ ${subtitle(e)}`} ・ {e.lines.filter((l) => l.side === 'D').map((l) => l.accountName).join('、')}
                      {e.receiptIds.length > 0 ? ' ・ 📎' : isExpense(e) ? ' ・ 証憑なし' : ''}
                    </div>
                  </div>
                  <div className={`amount-col ${isIncome(e) && tab !== 'expense' ? 'ok' : ''}`}>{isIncome(e) && shownAmount(e) > 0 && tab !== 'expense' ? '+' : ''}{yen(shownAmount(e))}</div>
                </Link>
              ))}
            </div>
          </div>
        ))
      )}
    </section>
  )
}

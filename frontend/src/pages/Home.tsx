import { useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, today, yen, type Account, type ConsumptionTaxResult, type JournalEntry, type MonthlyPayment, type TaxOutlookReport } from '../api'
import Icon from '../components/Icon'
import MonthlyChart from '../components/MonthlyChart'
import EmptyState from '../components/EmptyState'
import { currentTaxYear, filingDeadlines } from '../deadlines'
import { Term } from '../components/Term'
import { useSession } from '../session'
import { choresToAnswer, invoicesToAnswer } from '../weekly'
import { missingPayments, missingSummary } from '../monthlyPayments'

interface Todo {
  done: boolean
  title: string
  detail: string
  to: string
}

const isExpenseEntry = (e: JournalEntry, category: (id: number) => string | undefined) =>
  e.kind === 'NORMAL' && e.lines.some((l) => l.side === 'D' && category(l.accountId) === 'EXPENSE')

/** ホーム: 今年の数字、月別の推移、やること、申告期限、最近の取引 */
export default function Home() {
  const year = currentTaxYear()
  const [accounts, setAccounts] = useState<Account[]>([])
  const [entries, setEntries] = useState<JournalEntry[]>()
  const [tax, setTax] = useState<ConsumptionTaxResult>()
  const [assetCount, setAssetCount] = useState(0)
  const [ruleCount, setRuleCount] = useState(0)
  const [inboxCount, setInboxCount] = useState(0)
  const [monthly, setMonthly] = useState<MonthlyPayment[]>([])
  const [outlook, setOutlook] = useState<TaxOutlookReport>()
  const { company } = useSession()
  const isAdmin = company?.role === 'ADMIN'
  const [questions, setQuestions] = useState(0)
  const [error, setError] = useState('')

  useEffect(() => {
    let cancelled = false
    Promise.all([api.accounts(), api.journalEntries(year), api.consumptionTax(year, year >= 2027 ? 'SPECIAL_30' : 'SPECIAL_20'), api.fixedAssets(), api.householdRules()])
      .then(([a, e, t, f, h]) => {
        if (cancelled) return
        setAccounts(a)
        setEntries(e)
        setTax(t)
        setAssetCount(f.length)
        setRuleCount(h.length)
      })
      .catch((err) => !cancelled && setError(err.message))
    // 受信箱・毎月の支払い・税金の見込みは読めなくてもホームは出す
    api.taxOutlook(year).then((o) => !cancelled && setOutlook(o), () => undefined)
    api.inbox().then((l) => !cancelled && setInboxCount(l.length), () => undefined)
    if (isAdmin) {
      Promise.all([api.invoices(), api.chores()])
        .then(([i, c]) => !cancelled && setQuestions(invoicesToAnswer(i).length + choresToAnswer(c).length), () => undefined)
    }
    // 1〜3月は前の年の申告と今年の記帳が重なるので、両方の年を調べる
    const thisYear = Number(today().slice(0, 4))
    Promise.all([...new Set([year, thisYear])].map(api.monthlyPayments))
      .then((reports) => !cancelled && setMonthly(reports.flatMap((r) => r.payments)), () => undefined)
    return () => { cancelled = true }
  }, [year, isAdmin])

  const category = useMemo(() => {
    const map = new Map(accounts.map((a) => [a.id, a.category]))
    return (id: number) => map.get(id)
  }, [accounts])

  const stats = useMemo(() => {
    const monthly = Array.from({ length: 12 }, (_, i) => ({ month: i + 1, sales: 0, expenses: 0 }))
    for (const e of entries ?? []) {
      if (e.kind === 'OPENING') continue
      const m = monthly[Number(e.entryDate.slice(5, 7)) - 1]
      for (const l of e.lines) {
        const c = category(l.accountId)
        if (c === 'REVENUE') m.sales += l.side === 'C' ? l.amount : -l.amount
        if (c === 'EXPENSE') m.expenses += l.side === 'D' ? l.amount : -l.amount
      }
    }
    const sales = monthly.reduce((s, m) => s + m.sales, 0)
    const expenses = monthly.reduce((s, m) => s + m.expenses, 0)
    const missingReceipts = (entries ?? []).filter((e) => isExpenseEntry(e, category) && e.receiptIds.length === 0).length
    const kinds = new Set((entries ?? []).map((e) => e.kind))
    const recent = [...(entries ?? [])].filter((e) => e.kind === 'NORMAL').sort((a, b) => b.entryDate.localeCompare(a.entryDate) || b.id - a.id).slice(0, 6)
    return { monthly, sales, expenses, missingReceipts, kinds, recent }
  }, [entries, category])

  const missingMonthly = missingPayments(monthly, today())
  const usesHousehold = ruleCount > 0
  const todos: Todo[] = [
    ...(questions > 0 ? [{ done: false, title: '決めてほしいこと', detail: `${questions} 件が返事待ちです`, to: '/week/report' }] : []),
    ...(inboxCount > 0 ? [{ done: false, title: '受信箱のレシートを確認', detail: `${inboxCount} 件が「OK」待ちです`, to: '/inbox' }] : []),
    { done: stats.kinds.has('OPENING'), title: `${year}年の期首残高`, detail: stats.kinds.has('OPENING') ? '設定済み' : '1月1日時点の預金などを入力（前年から繰越もできます）', to: `/closing?year=${year}` },
    { done: stats.missingReceipts === 0, title: 'レシート・請求書の添付', detail: stats.missingReceipts ? `証憑のない経費が ${stats.missingReceipts} 件あります` : 'すべての経費に証憑があります', to: `/journal?filter=no-receipt&year=${year}` },
    ...(monthly.length > 0 ? [{
      done: missingMonthly.length === 0, title: '毎月の支払いの登録', to: `/monthly?year=${missingMonthly[0]?.month.slice(0, 4) ?? year}`,
      detail: missingMonthly.length > 0 ? missingSummary(missingMonthly, year) : '抜けはありません',
    }] : []),
    ...(assetCount > 0 ? [{ done: stats.kinds.has('DEPRECIATION'), title: '減価償却の仕訳', detail: stats.kinds.has('DEPRECIATION') ? '作成済み' : '年末に固定資産の償却費を計上', to: `/closing?year=${year}` }] : []),
    ...(usesHousehold ? [{ done: stats.kinds.has('HOUSEHOLD'), title: '家事按分の仕訳', detail: stats.kinds.has('HOUSEHOLD') ? '作成済み' : '年末に私用分を事業主貸へ振替', to: `/household?year=${year}` }] : []),
  ]
  const deadlines = filingDeadlines(year)
  const income = stats.sales - stats.expenses

  if (error) return <div className="notice error"><Icon name="alert" />{error}</div>

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>{year}年分の状況</h2>
          <p>令和{year - 2018}年分の確定申告に向けた記帳の進み具合です。言葉の意味が分からないときは<Link to="/guide">用語とつかい方</Link>へ</p>
        </div>
        <div className="row">
          <a className="button secondary" href="/manual" target="_blank" rel="noopener"><Icon name="book" size={18} />使い方マニュアル</a>
          <Link className="button secondary" to="/week"><Icon name="week" size={18} />今週のしごと</Link>
          <Link className="button secondary" to="/import"><Icon name="upload" size={18} />明細取込</Link>
          <Link className="button secondary" to="/new"><Icon name="plus" size={18} />取引を登録</Link>
          <Link className="button" to="/inbox"><Icon name="camera" size={18} />レシートを撮る</Link>
        </div>
      </div>

      <div className="kpis">
        <div className="kpi"><div className="kpi-label">売上（収入）</div><div className="kpi-value">{yen(stats.sales)}</div><div className="kpi-sub">税込</div></div>
        <div className="kpi"><div className="kpi-label">経費</div><div className="kpi-value">{yen(stats.expenses)}</div><div className="kpi-sub">家事按分・減価償却を含む</div></div>
        <div className="kpi"><div className="kpi-label"><Term name="所得" />の見込み</div><div className="kpi-value">{yen(income)}</div><div className="kpi-sub">青色申告特別控除前</div></div>
        <div className="kpi"><div className="kpi-label">消費税の見込み</div><div className="kpi-value">{yen(tax?.totalPayable ?? 0)}</div><div className="kpi-sub">{year >= 2027 ? '3割特例' : '2割特例'}で計算</div></div>
      </div>

      <div className="home-grid">
        <div>
          <div className="card chart-card">
            <div className="card-head"><h2>月別の売上と経費</h2></div>
            {entries && entries.length === 0 ? (
              <EmptyState icon="chart" title="まだ取引がありません">
                取引を登録すると、ここに月ごとの推移が表示されます。
                <div className="row"><Link className="button" to="/new">最初の取引を登録</Link></div>
              </EmptyState>
            ) : (
              <MonthlyChart data={stats.monthly} />
            )}
          </div>
          <div className="card">
            <div className="card-head"><h2>最近の取引</h2><Link to="/journal?tab=all">すべて見る</Link></div>
            <div className="recent">
              {stats.recent.length === 0 && <p className="hint">取引はまだありません。</p>}
              {stats.recent.map((e) => {
                const debit = e.lines.filter((l) => l.side === 'D')
                const isIncome = e.lines.some((l) => l.side === 'C' && category(l.accountId) === 'REVENUE')
                return (
                  <Link key={e.id} to={`/journal/${e.id}`}>
                    <span>
                      {e.description || e.partner || debit.map((l) => l.accountName).join('、')}
                      <small>{e.entryDate.replaceAll('-', '/')}{e.description && e.partner && ` ・ ${e.partner}`} ・ {isIncome ? '売上' : debit.map((l) => l.accountName).join('、')}{e.receiptIds.length > 0 && ' ・ 証憑あり'}</small>
                    </span>
                    <strong className={isIncome ? 'ok' : ''}>{isIncome ? '+' : ''}{yen(debit.reduce((s, l) => s + l.amount, 0))}</strong>
                  </Link>
                )
              })}
            </div>
          </div>
        </div>

        <div>
          {outlook && (
            <div className="card outlook-card">
              <div className="card-head"><h2>税金の見込み</h2><Icon name="sparkle" /></div>
              <div className="outlook-total">{yen(outlook.base.total)}</div>
              <p className="hint">{outlook.base.incomeTax.salaryRevenue > 0 ? '給与と事業を合わせた' : '事業の'}1年分の税金です（所得税・住民税{outlook.base.businessTax > 0 && '・個人事業税'}{outlook.base.consumptionTax !== null && '・消費税'}）。{outlook.inputsMissing && '給与や控除をまだ入れていないので、実際とは違います。'}</p>
              <Link className="button secondary block" to={`/tax-outlook?year=${year}`}><Icon name="calc" size={18} />内訳を見る・節税を試す</Link>
            </div>
          )}
          <div className="card">
            <div className="card-head"><h2>やること</h2></div>
            <ul className="todo">
              {todos.map((t) => (
                <li key={t.title}>
                  <span className={`todo-icon ${t.done ? 'good' : 'warn'}`}><Icon name={t.done ? 'check' : 'alert'} size={16} /></span>
                  <span className="todo-body">{t.title}<small>{t.detail}</small></span>
                  {!t.done && <Link to={t.to} aria-label={`${t.title}へ`}><Icon name="arrow" /></Link>}
                </li>
              ))}
            </ul>
          </div>
          <div className="card">
            <div className="card-head"><h2>申告の期限</h2><Icon name="calendar" /></div>
            {deadlines.map((d) => (
              <div key={d.label} className="deadline">
                <span>{d.label}<br /><small className="hint">{d.date.toLocaleDateString('ja-JP', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' })}</small></span>
                <strong className={d.daysLeft <= 30 ? 'error' : ''}>{d.daysLeft >= 0 ? `あと ${d.daysLeft} 日` : '期限切れ'}</strong>
              </div>
            ))}
            <Link className="button secondary block" style={{ marginTop: '0.75rem' }} to="/statement"><Icon name="doc" size={18} />決算書を見る</Link>
          </div>
        </div>
      </div>
    </section>
  )
}

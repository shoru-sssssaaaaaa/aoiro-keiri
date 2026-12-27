import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, today, yen, type Account, type MonthlyPayment, type MonthlyPaymentInput, type MonthlySuggestion } from '../api'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { PageGuide, Term, Tip } from '../components/Term'
import { useToast } from '../components/Toast'
import { dueDate, missingPayments, monthLabel, statusOf } from '../monthlyPayments'
import YearSelect from './YearSelect'

const errorText = (err: unknown) => (err instanceof Error ? err.message : String(err))
const dayLabel = (day: number | null) => (day == null ? '支払日は決めていない' : day === 31 ? '毎月末' : `毎月${day}日ごろ`)

/** よくある支払い。同じ科目のものは、キーワードで見分ける */
const PRESETS: { name: string; code: string; keyword: string }[] = [
  { name: '家賃', code: '516', keyword: '' },
  { name: '電気代', code: '503', keyword: '電' },
  { name: 'ガス代', code: '503', keyword: 'ガス' },
  { name: 'スマホ代', code: '505', keyword: 'スマホ' },
  { name: 'ネット代', code: '505', keyword: 'ネット' },
  { name: 'サーバー代', code: '505', keyword: 'サーバー' },
]

/** 毎月の支払い: 登録もれの月を見つけて、その場で登録する */
export default function MonthlyPayments() {
  const toast = useToast()
  const [params] = useSearchParams()
  const [year, setYear] = useState(() => Number(params.get('year')) || Number(today().slice(0, 4)))
  const [payments, setPayments] = useState<MonthlyPayment[]>()
  const [suggestions, setSuggestions] = useState<MonthlySuggestion[]>([])
  const [accounts, setAccounts] = useState<Account[]>([])
  const [editing, setEditing] = useState<MonthlyPayment | 'new'>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [version, setVersion] = useState(0)
  const reload = useCallback(() => setVersion((v) => v + 1), [])

  useEffect(() => { api.accounts().then(setAccounts, (err) => setError(errorText(err))) }, [])
  useEffect(() => {
    let cancelled = false
    api.monthlyPayments(year).then(
      (r) => { if (!cancelled) { setPayments(r.payments); setSuggestions(r.suggestions); setError('') } },
      (err) => { if (!cancelled) setError(errorText(err)) },
    )
    return () => { cancelled = true }
  }, [year, version])

  const now = today()
  const list = payments ?? []
  const missing = missingPayments(list, now)
  const expenseAccounts = useMemo(() => accounts.filter((a) => a.active && a.category === 'EXPENSE' && a.code !== '511'), [accounts])

  const run = async (action: () => Promise<unknown>, done: () => void) => {
    setBusy(true)
    try {
      await action()
      done()
      reload()
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      setBusy(false)
    }
  }
  const skip = (p: MonthlyPayment, month: string, skipped: boolean) => run(
    () => api.skipMonthlyPayment(p.id, month, skipped),
    () => skipped
      ? toast('success', `${p.name}の${monthLabel(month)}分を「支払いなし」にしました`, { label: '取り消す', run: () => void skip(p, month, false) })
      : toast('info', `${p.name}の${monthLabel(month)}分を、調べる対象に戻しました`),
  )
  const accept = (s: MonthlySuggestion) => run(
    () => api.createMonthlyPayment({ name: s.name, accountId: s.accountId, keyword: s.keyword, dueDay: s.dueDay, startMonth: s.startMonth, endMonth: null }),
    () => toast('success', `「${s.name}」を毎月の支払いに追加しました`),
  )

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>毎月の支払い</h2>
          <p>家賃や通信費など、毎月あるはずの経費の登録もれを見つけます</p>
        </div>
        <div className="row" style={{ alignItems: 'flex-end' }}>
          <YearSelect year={year} onChange={setYear} />
          <button type="button" disabled={expenseAccounts.length === 0} onClick={() => setEditing('new')}><Icon name="plus" size={18} />支払いを追加</button>
        </div>
      </div>

      <PageGuide id="monthly">
        <ol>
          <li><strong>追加する:</strong> 家賃、電気代、スマホ代など、毎月ある支払いを一度だけ追加します。</li>
          <li><strong>ふだんどおり登録する:</strong> <Link to="/new">取引登録</Link>や<Link to="/inbox">受信箱</Link>で登録すると、自動でその月に印が付きます。</li>
          <li><strong>抜けを埋める:</strong> 支払日から3日過ぎても登録がない月は「未登録」になり、ホームの「やること」にも出ます。</li>
        </ol>
        <p>ここの内容は抜けを見つけるための目印で、帳簿や税金の計算には影響しません。</p>
      </PageGuide>

      {error && <div className="notice error"><Icon name="alert" />{error}</div>}

      {payments && list.length === 0 && (
        <div className="card">
          <EmptyState icon="calendar" title="まだ毎月の支払いがありません">
            家賃やスマホ代などを追加すると、登録を忘れた月をお知らせします。
            <div className="row"><button type="button" disabled={expenseAccounts.length === 0} onClick={() => setEditing('new')}>最初の支払いを追加</button></div>
          </EmptyState>
        </div>
      )}

      {list.length > 0 && (
        <div className="card" id="monthly-missing">
          <div className="card-head"><h2>未登録の支払い</h2>{missing.length > 0 && <span className="badge warn">{missing.length}件</span>}</div>
          {missing.length === 0 ? (
            <p className="ok" style={{ margin: 0 }}><Icon name="check" size={18} /> {year}年の抜けはありません</p>
          ) : (
            <>
              {missing.map(({ payment: p, month }) => (
                <div key={`${p.id}-${month}`} className="equipment-row">
                  <div className="equipment-main">
                    <div className="title">{monthLabel(month)}分 {p.name}</div>
                    <div className="sub">
                      <span>{p.accountName}</span>
                      <span>{p.dueDay == null ? '月末までに登録なし' : `支払日のめやす ${dueDate(p, month).slice(5).replace('-', '/')}`}</span>
                    </div>
                  </div>
                  <Link className="button small" to={`/new?monthly=${p.id}&month=${month}`}><Icon name="plus" size={16} />登録する</Link>
                  <button type="button" className="secondary small" disabled={busy} onClick={() => void skip(p, month, true)}>支払いなし</button>
                </div>
              ))}
              <p className="hint" style={{ marginBottom: 0 }}>登録したのに「未登録」と出るときは、下の表の「編集」で、科目とキーワードが取引と合っているか確かめてください。</p>
            </>
          )}
        </div>
      )}

      {list.length > 0 && (
        <div className="card" id="monthly-table">
          <div className="card-head"><h2>{year}年の表</h2></div>
          <div className="table-wrap">
            <table className="monthly-table">
              <thead><tr><th>支払い</th>{list[0].months.map((m) => <th key={m.month}>{monthLabel(m.month)}</th>)}<th aria-label="操作" /></tr></thead>
              <tbody>
                {list.map((p) => (
                  <tr key={p.id}>
                    <th scope="row">
                      {p.name}
                      <small>{p.accountName}{p.keyword && `・「${p.keyword}」`}<br />{dayLabel(p.dueDay)}</small>
                    </th>
                    {p.months.map((m) => {
                      const status = statusOf(p, m, now)
                      const label = `${p.name} ${monthLabel(m.month)}`
                      const total = m.entries.reduce((s, e) => s + e.amount, 0)
                      return (
                        <td key={m.month}>
                          {status === 'paid' && (
                            <Link className="month-mark paid" to={`/journal/${m.entries[0].id}`} title={`${yen(total)}${m.entries.length > 1 ? `（${m.entries.length}件）` : ''}`}
                              aria-label={`${label} 登録済み ${yen(total)}`}><Icon name="check" size={16} /></Link>
                          )}
                          {status === 'missing' && <Link className="month-mark missing" to={`/new?monthly=${p.id}&month=${m.month}`} aria-label={`${label} 未登録。登録する`}>未</Link>}
                          {status === 'skipped' && <button type="button" className="month-mark skipped" disabled={busy} title="押すと、調べる対象に戻します" aria-label={`${label} 支払いなし。取り消す`} onClick={() => void skip(p, m.month, false)}>なし</button>}
                          {status === 'waiting' && <span className="month-mark" title="まだ支払日を過ぎていません" aria-label={`${label} これから`}>・</span>}
                        </td>
                      )
                    })}
                    <td><button type="button" className="link" aria-label={`${p.name} を編集`} onClick={() => setEditing(p)}>編集</button></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="hint" style={{ marginBottom: 0 }}>チェックは登録済み（押すと取引が開きます）、「未」は未登録、「なし」は支払いなしにした月、「・」はこれからの月です。</p>
        </div>
      )}

      {suggestions.length > 0 && (
        <div className="card" id="monthly-suggestions">
          <div className="card-head"><h2>毎月ありそうな支払い</h2></div>
          <p className="hint">帳簿の中から、同じ相手に月1回ずつ続けて払っているものを見つけました。</p>
          {suggestions.map((s) => (
            <div key={`${s.accountId}-${s.keyword}`} className="equipment-row">
              <div className="equipment-main">
                <div className="title">{s.name}</div>
                <div className="sub"><span>{s.accountName}</span><span>{dayLabel(s.dueDay)}</span><span>前回 {yen(s.amount)}</span></div>
              </div>
              <button type="button" className="secondary small" disabled={busy} aria-label={`${s.name} を追加`} onClick={() => void accept(s)}><Icon name="plus" size={16} />追加</button>
            </div>
          ))}
        </div>
      )}

      {editing && (
        <PaymentDialog
          item={editing === 'new' ? undefined : editing}
          year={year}
          accounts={expenseAccounts}
          onClose={() => setEditing(undefined)}
          onDone={(message) => { setEditing(undefined); toast('success', message); reload() }}
        />
      )}
    </section>
  )
}

function PaymentDialog({ item, year, accounts, onClose, onDone }: {
  item?: MonthlyPayment
  year: number
  accounts: Account[]
  onClose: () => void
  onDone: (message: string) => void
}) {
  const [form, setForm] = useState<MonthlyPaymentInput>(() => item ?? {
    name: '', accountId: (accounts.find((a) => a.code === '516') ?? accounts[0]).id, keyword: '', dueDay: null, startMonth: `${year}-01`, endMonth: null,
  })
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const set = (patch: Partial<MonthlyPaymentInput>) => setForm((f) => ({ ...f, ...patch }))
  // 使わなくした科目でも、編集で別の科目に変わらないようにする
  const choices = item && !accounts.some((a) => a.id === item.accountId) ? [{ id: item.accountId, name: item.accountName }, ...accounts] : accounts

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // 日本語の変換を取り消す Esc では閉じない
      if (e.key === 'Escape' && !e.isComposing && e.keyCode !== 229) onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const run = async (action: () => Promise<string>) => {
    setSaving(true)
    setError('')
    try {
      onDone(await action())
    } catch (err) {
      setError(errorText(err))
      setSaving(false)
    }
  }
  const submit = (e: FormEvent) => {
    e.preventDefault()
    const input: MonthlyPaymentInput = {
      name: form.name.trim(), accountId: form.accountId, keyword: form.keyword?.trim() || null, dueDay: form.dueDay, startMonth: form.startMonth, endMonth: form.endMonth || null,
    }
    void run(async () => {
      if (item) await api.updateMonthlyPayment(item.id, input)
      else await api.createMonthlyPayment(input)
      return `「${input.name}」を${item ? '保存' : '追加'}しました`
    })
  }
  const remove = () => {
    if (!item || !window.confirm(`「${item.name}」を毎月の支払いから削除しますか？\n登録した取引は消えません。解約したときは、削除せずに「最後の月」を入れると、これまでの表が残ります。`)) return
    void run(async () => { await api.deleteMonthlyPayment(item.id); return `「${item.name}」を削除しました` })
  }

  // 月の入力欄（type=month）は Safari などで使えないので、選択肢にする
  const years = [...new Set([year + 1, year, year - 1, year - 2, ...[form.startMonth, form.endMonth].flatMap((m) => (m ? [Number(m.slice(0, 4))] : []))])].sort((a, b) => b - a)
  const months = years.flatMap((y) => Array.from({ length: 12 }, (_, i) => `${y}-${String(12 - i).padStart(2, '0')}`))
  const monthOptions = months.map((m) => <option key={m} value={m}>{m.slice(0, 4)}年{monthLabel(m)}</option>)

  return (
    <div className="modal-backdrop" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="monthly-title">
        <div className="modal-head">
          <h3 id="monthly-title">{item ? '毎月の支払いの編集' : '毎月の支払いを追加'}</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>
        <form className="form-stack" onSubmit={submit}>
          {!item && (
            <div>
              <div className="field-label"><span>よくある支払いから選ぶ</span></div>
              <div className="chips">
                {PRESETS.map((p) => {
                  const account = accounts.find((a) => a.code === p.code)
                  return account && (
                    <button key={p.name} type="button" className={`chip ${form.name === p.name ? 'active' : ''}`} onClick={() => set({ name: p.name, accountId: account.id, keyword: p.keyword })}>{p.name}</button>
                  )
                })}
              </div>
            </div>
          )}
          <label>名前<input value={form.name} placeholder="例: 家賃" maxLength={100} required onChange={(e) => set({ name: e.target.value })} /></label>
          <div className="form-row">
            <label><span><Term name="勘定科目">科目</Term></span>
              <select value={form.accountId} onChange={(e) => set({ accountId: Number(e.target.value) })}>
                {choices.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
              </select>
            </label>
            <label><span>支払日のめやす<Tip label="支払日について">この日から3日過ぎても登録がないと「未登録」になります。決まっていないときは、月末まで待ちます。</Tip></span>
              <select value={form.dueDay ?? ''} onChange={(e) => set({ dueDay: e.target.value ? Number(e.target.value) : null })}>
                <option value="">決まっていない</option>
                {Array.from({ length: 30 }, (_, i) => <option key={i + 1} value={i + 1}>{i + 1}日</option>)}
                <option value={31}>月末</option>
              </select>
            </label>
          </div>
          <label>
            <span>キーワード<Tip label="キーワードについて">取引先か品名にこの言葉が入っている取引を、この支払いとみなします。空欄なら、この科目の取引すべてが対象です。</Tip></span>
            <input value={form.keyword ?? ''} placeholder="例: 取引先の名前。空欄なら科目全体" maxLength={100} onChange={(e) => set({ keyword: e.target.value })} />
          </label>
          <div className="form-row">
            <label>最初の月（この月から調べます）
              <select value={form.startMonth} onChange={(e) => set({ startMonth: e.target.value })}>{monthOptions}</select>
            </label>
            <label>最後の月（解約したとき）
              <select value={form.endMonth ?? ''} onChange={(e) => set({ endMonth: e.target.value || null })}><option value="">続いている</option>{monthOptions}</select>
            </label>
          </div>
          {error && <div className="notice error" style={{ margin: 0 }}><Icon name="alert" size={18} />{error}</div>}
          <div className="row">
            <button type="submit" disabled={saving}>{saving ? '処理中…' : item ? '保存' : '追加'}</button>
            <button type="button" className="secondary" onClick={onClose}>やめる</button>
            {item && <button type="button" className="link" disabled={saving} onClick={remove}>削除</button>}
          </div>
        </form>
      </div>
    </div>
  )
}

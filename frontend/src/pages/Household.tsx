import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import {
  api, ApiError, yen,
  type Account, type HouseholdAdjustment, type HouseholdRule, type HouseholdRuleInput, type PreviousReturnSummary, type RatioBasis,
} from '../api'
import Icon from '../components/Icon'
import { PageGuide, Term, Tip } from '../components/Term'
import { useToast } from '../components/Toast'
import YearSelect from './YearSelect'

const BASIS_LABEL: Record<RatioBasis, string> = { AREA: '広さで決める', TIME: '時間で決める', OTHER: '割合を直接入れる' }

/** 広さ・時間から割合（%）を出す。小数第2位まで */
const ratioFrom = (business: number, total: number) =>
  total > 0 ? Math.min(100, Math.round((business / total) * 10000) / 100) : 0

const describeBasis = (r: Pick<HouseholdRule, 'basis' | 'basisBusiness' | 'basisTotal'>) => {
  if (r.basis === 'AREA' && r.basisBusiness != null && r.basisTotal != null) return `仕事スペース ${r.basisBusiness}㎡ ÷ 全体 ${r.basisTotal}㎡`
  if (r.basis === 'TIME' && r.basisBusiness != null && r.basisTotal != null) return `仕事で使う ${r.basisBusiness}時間 ÷ 全体 ${r.basisTotal}時間`
  return '割合を直接指定'
}

const emptyInput = (accountId: number): HouseholdRuleInput => ({
  name: '', accountId, keyword: null, businessRatio: 50, basis: 'OTHER', basisBusiness: null, basisTotal: null, memo: null,
})

/** 自宅兼事務所でよくある支払い。keyword は取引先・摘要にこの言葉が入っている支払いだけを対象にする */
interface Preset {
  key: string
  name: string
  code: string
  keyword: string | null
  basis: RatioBasis
  note: string
}
const PRESETS: Preset[] = [
  { key: 'rent', name: '家賃', code: '516', keyword: null, basis: 'AREA', note: '賃貸の自宅' },
  { key: 'land', name: '土地代（地代）', code: '516', keyword: '地代', basis: 'AREA', note: '借地の地代' },
  { key: 'mgmt', name: 'マンション管理費', code: '516', keyword: '管理費', basis: 'AREA', note: '管理組合などへの支払い' },
  { key: 'tax', name: '固定資産税', code: '501', keyword: '固定資産税', basis: 'AREA', note: '持ち家の場合' },
  { key: 'loan', name: '住宅ローンの利息', code: '515', keyword: 'ローン', basis: 'AREA', note: '持ち家の場合（元本は対象外）' },
  { key: 'power', name: '電気代', code: '503', keyword: '電', basis: 'TIME', note: '電力会社への支払い' },
  { key: 'net', name: 'ネット・スマホ代', code: '505', keyword: null, basis: 'TIME', note: '通信費全体' },
  { key: 'car', name: '車の費用', code: '523', keyword: null, basis: 'OTHER', note: '車両費全体（ガソリン・車検など）' },
]

const fail = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : String(e))

/** 家事按分: ルールの設定（かんたん設定・前年の申告書から・手入力）と、年末の振替仕訳 */
export default function Household() {
  const [params] = useSearchParams()
  const [year, setYear] = useState(() => Number(params.get('year')) || new Date().getFullYear())
  const [accounts, setAccounts] = useState<Account[]>([])
  const [rules, setRules] = useState<HouseholdRule[]>([])
  const [preview, setPreview] = useState<HouseholdAdjustment[]>([])
  const [aiEnabled, setAiEnabled] = useState(false)
  const [error, setError] = useState('')
  const [creating, setCreating] = useState(false)
  const [editing, setEditing] = useState<number | 'new' | null>(null)
  const toast = useToast()

  const load = useCallback(() => {
    Promise.all([api.accounts(), api.householdRules(), api.householdPreview(year), api.aiStatus()])
      .then(([a, r, p, ai]) => { setAccounts(a); setRules(r); setPreview(p); setAiEnabled(ai.enabled); setError('') })
      .catch((e) => setError(fail(e)))
  }, [year])
  useEffect(load, [load])

  const expenseAccounts = useMemo(() => accounts.filter((a) => a.category === 'EXPENSE' && a.code !== '511' && a.active), [accounts])
  const accountName = (id: number) => accounts.find((a) => a.id === id)?.name ?? ''

  /** 同じ科目・キーワードのルールがあれば上書きする */
  const saveAll = async (inputs: HouseholdRuleInput[]) => {
    let saved = 0
    const errors: string[] = []
    for (const input of inputs) {
      const existing = rules.find((r) => r.accountId === input.accountId && (r.keyword ?? null) === (input.keyword ?? null))
      try {
        if (existing) await api.updateHouseholdRule(existing.id, input)
        else await api.createHouseholdRule(input)
        saved++
      } catch (e) {
        errors.push(`${input.name}: ${fail(e)}`)
      }
    }
    if (saved > 0) toast('success', `按分ルールを ${saved} 件保存しました`)
    if (errors.length > 0) setError(errors.join('\n'))
    load()
    return errors.length === 0
  }

  const remove = async (r: HouseholdRule) => {
    try {
      await api.deleteHouseholdRule(r.id)
      toast('info', `「${r.name}」を削除しました`)
      load()
    } catch (e) { setError(fail(e)) }
  }

  const createEntry = async () => {
    setCreating(true)
    try {
      await api.createHousehold(year)
      toast('success', `${year}年12月31日付で家事按分の仕訳を作成しました`)
      load()
    } catch (e) {
      setError(fail(e))
    } finally {
      setCreating(false)
    }
  }

  const totalPrivate = preview.reduce((s, p) => s + p.privatePortion, 0)

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>家事按分</h2>
          <p>仕事と生活の両方で使う支払いを、仕事で使った分だけ経費にします</p>
        </div>
        <div style={{ minWidth: 220 }}><YearSelect year={year} onChange={setYear} /></div>
      </div>

      <PageGuide id="household">
        <ol>
          <li>下の「かんたん設定」か「前年の確定申告から読み込む」で、支払いごとの<Term name="事業割合" />を決めます。</li>
          <li>ふだんは家賃や電気代を<strong>全額そのまま</strong>登録します（按分して入れる必要はありません）。</li>
          <li>年末に「家事按分の仕訳を作成」を押すと、私用分がまとめて<Term name="事業主貸" />に振り替わり、経費から外れます。</li>
        </ol>
      </PageGuide>

      {error && <div className="notice error"><Icon name="alert" />{error}</div>}

      <PreviousReturnImport aiEnabled={aiEnabled} accounts={accounts} expenseAccounts={expenseAccounts} rules={rules} onSave={saveAll} />

      <QuickSetup accounts={accounts} rules={rules} onSave={saveAll} />

      <div className="card">
        <div className="card-head">
          <h2>設定済みのルール</h2>
          {editing !== 'new' && expenseAccounts.length > 0 && (
            <button className="secondary" onClick={() => setEditing('new')}><Icon name="plus" size={18} />ルールを追加</button>
          )}
        </div>
        {editing === 'new' && (
          <RuleEditor accounts={expenseAccounts} initial={emptyInput(expenseAccounts[0]?.id ?? 0)}
            onCancel={() => setEditing(null)} onSave={async (input) => { if (await saveAll([input])) setEditing(null) }} />
        )}
        {rules.length === 0 && editing !== 'new' && <p className="hint">まだルールがありません。上の「かんたん設定」から始めると簡単です。</p>}
        <div className="rule-list">
          {rules.map((r) => editing === r.id ? (
            <RuleEditor key={r.id} accounts={expenseAccounts} initial={r} onCancel={() => setEditing(null)}
              onSave={async (input) => {
                try {
                  await api.updateHouseholdRule(r.id, input)
                  setEditing(null)
                  load()
                } catch (e) { setError(fail(e)) }
              }} />
          ) : (
            <div key={r.id} className="rule">
              <div>
                <div className="rule-name">{r.name}</div>
                <div className="rule-sub">
                  {accountName(r.accountId)}{r.keyword ? ` のうち「${r.keyword}」を含む支払い` : ' 全体'} ・ {describeBasis(r)}
                </div>
                {r.memo && <div className="rule-sub">{r.memo}</div>}
              </div>
              <div className="rule-ratio">{r.businessRatio}%<small>仕事で使う割合</small></div>
              <div className="ratio-bar" aria-hidden="true"><i style={{ width: `${r.businessRatio}%` }} /></div>
              <div className="rule-actions">
                <button className="secondary" onClick={() => setEditing(r.id)}>編集</button>
                <button className="link" onClick={() => remove(r)}>削除</button>
              </div>
            </div>
          ))}
        </div>
      </div>

      <div className="card">
        <h2>{year}年の振替予定</h2>
        <p className="hint">
          {year}年に記帳した支払いにルールを当てはめた結果です。「私用分」の合計が<Term name="事業主貸" />へ振り替わります。
        </p>
        {preview.length === 0 ? (
          <p className="hint">ルールを設定すると、ここに計算結果が出ます。</p>
        ) : (
          <>
            <div className="table-wrap">
              <table>
                <thead><tr><th>ルール</th><th>科目</th><th className="num">1年の支払い</th><th className="num">仕事の割合</th><th className="num">私用分</th></tr></thead>
                <tbody>
                  {preview.map((p) => (
                    <tr key={p.ruleId} className={p.total === 0 ? 'muted' : ''}>
                      <td>{p.ruleName}</td>
                      <td>{p.accountName}</td>
                      <td className="num">{p.total === 0 ? <span title="当てはまる支払いがまだありません">支払いなし</span> : yen(p.total)}</td>
                      <td className="num">{p.businessRatio}%</td>
                      <td className="num">{yen(p.privatePortion)}</td>
                    </tr>
                  ))}
                  <tr className="total"><td colSpan={4}>私用分の合計</td><td className="num">{yen(totalPrivate)}</td></tr>
                </tbody>
              </table>
            </div>
            {preview.some((p) => p.total === 0) && (
              <p className="hint">「支払いなし」のルールは、まだ支払いを記帳していないか、キーワードが取引先・摘要に入っていない可能性があります。</p>
            )}
            <div className="row">
              <button onClick={createEntry} disabled={creating || totalPrivate === 0}>{creating ? '作成中…' : '家事按分の仕訳を作成'}</button>
              <Tip label="仕訳の作成について">
                {year}年12月31日の日付で「事業主貸 / 各経費」の仕訳を1つ作ります。作ったあとに支払いを追加・修正したときは、仕訳帳でこの仕訳を削除してから作り直してください。
              </Tip>
              <Link to={`/closing?year=${year}`}>決算の画面へ</Link>
            </div>
          </>
        )}
      </div>
    </section>
  )
}

/** 1つのルールの入力欄。広さ・時間を入れると割合を計算する */
function RuleEditor({ accounts, initial, onSave, onCancel }: {
  accounts: Account[]
  initial: HouseholdRuleInput
  onSave: (input: HouseholdRuleInput) => void | Promise<void>
  onCancel: () => void
}) {
  const [v, setV] = useState<HouseholdRuleInput>(initial)
  const computed = v.basis !== 'OTHER' && v.basisBusiness != null && v.basisTotal ? ratioFrom(v.basisBusiness, v.basisTotal) : null
  const num = (s: string) => (s === '' ? null : Number(s))
  const unit = v.basis === 'AREA' ? '㎡' : '時間'

  const submit = (e: FormEvent) => {
    e.preventDefault()
    onSave({
      ...v,
      keyword: v.keyword?.trim() || null,
      memo: v.memo?.trim() || null,
      businessRatio: computed ?? v.businessRatio,
      basisBusiness: v.basis === 'OTHER' ? null : v.basisBusiness,
      basisTotal: v.basis === 'OTHER' ? null : v.basisTotal,
    })
  }

  return (
    <form className="basis-box form-stack" onSubmit={submit} style={{ marginBottom: '0.75rem' }}>
      <div className="form-row">
        <label>名前<input value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} placeholder="例: マンション管理費" required /></label>
        <label><span>科目<Tip label="科目について">支払いを登録したときの<Term name="勘定科目" />を選びます。家賃・地代・管理費はふつう「地代家賃」です。</Tip></span>
          <select value={v.accountId} onChange={(e) => setV({ ...v, accountId: Number(e.target.value) })}>
            {accounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
          </select>
        </label>
      </div>
      <label>
        <span>対象の支払い（キーワード）<Tip label="キーワードについて">
          空欄なら、この科目の支払い全部が対象です。同じ科目に割合の違う支払いがあるときは、取引先や摘要に入っている言葉（例: 管理組合、駐車場）を入れると、その支払いだけに別の割合を使えます。
        </Tip></span>
        <input value={v.keyword ?? ''} onChange={(e) => setV({ ...v, keyword: e.target.value })} placeholder="空欄なら科目全体" />
      </label>
      <div>
        <div className="field-label">割合の決め方</div>
        <div className="segmented">
          {(Object.keys(BASIS_LABEL) as RatioBasis[]).map((b) => (
            <button type="button" key={b} className={v.basis === b ? 'active' : ''} onClick={() => setV({ ...v, basis: b })}>{BASIS_LABEL[b]}</button>
          ))}
        </div>
      </div>
      {v.basis === 'OTHER' ? (
        <label>仕事で使う割合（%）
          <input type="number" inputMode="decimal" min={0} max={100} step="0.01" value={v.businessRatio}
            onChange={(e) => setV({ ...v, businessRatio: Number(e.target.value) })} required />
        </label>
      ) : (
        <div className="basis-row">
          <label>{v.basis === 'AREA' ? '仕事スペース' : '仕事で使う時間'}（{unit}）
            <input type="number" inputMode="decimal" min={0} step="0.01" value={v.basisBusiness ?? ''} onChange={(e) => setV({ ...v, basisBusiness: num(e.target.value) })} required />
          </label>
          <span className="op">÷</span>
          <label>{v.basis === 'AREA' ? '家全体の広さ' : '使う時間全体'}（{unit}）
            <input type="number" inputMode="decimal" min={0} step="0.01" value={v.basisTotal ?? ''} onChange={(e) => setV({ ...v, basisTotal: num(e.target.value) })} required />
          </label>
          <span className="op">= <strong>{computed ?? '—'}%</strong></span>
        </div>
      )}
      <label>メモ（根拠など）<input value={v.memo ?? ''} onChange={(e) => setV({ ...v, memo: e.target.value })} placeholder="例: 6畳の仕事部屋を専用で使用" /></label>
      <div className="row">
        <button type="submit">保存</button>
        <button type="button" className="secondary" onClick={onCancel}>やめる</button>
      </div>
    </form>
  )
}

/** かんたん設定: よくある支払いを選び、広さと時間を1回入れるだけでルールをまとめて作る */
function QuickSetup({ accounts, rules, onSave }: {
  accounts: Account[]
  rules: HouseholdRule[]
  onSave: (inputs: HouseholdRuleInput[]) => Promise<boolean>
}) {
  const [open, setOpen] = useState(false)
  const [selected, setSelected] = useState<Set<string>>(new Set(['rent', 'power', 'net']))
  const [area, setArea] = useState({ business: '', total: '' })
  const [time, setTime] = useState({ business: '', total: '' })
  const [other, setOther] = useState<Record<string, string>>({})
  const [saving, setSaving] = useState(false)
  const byCode = (code: string) => accounts.find((a) => a.code === code)
  const presets = PRESETS.filter((p) => byCode(p.code))
  const chosen = presets.filter((p) => selected.has(p.key))
  const areaRatio = Number(area.total) > 0 && area.business !== '' ? ratioFrom(Number(area.business), Number(area.total)) : null
  const timeRatio = Number(time.total) > 0 && time.business !== '' ? ratioFrom(Number(time.business), Number(time.total)) : null
  const ratioOf = (p: Preset) => p.basis === 'AREA' ? areaRatio : p.basis === 'TIME' ? timeRatio : (other[p.key] !== undefined && other[p.key] !== '' ? Number(other[p.key]) : null)
  const ready = chosen.length > 0 && chosen.every((p) => { const r = ratioOf(p); return r != null && r >= 0 && r <= 100 })

  const toggle = (key: string) => setSelected((s) => { const n = new Set(s); if (n.has(key)) n.delete(key); else n.add(key); return n })

  const save = async () => {
    setSaving(true)
    const inputs = chosen.map((p): HouseholdRuleInput => ({
      name: p.name,
      accountId: byCode(p.code)!.id,
      keyword: p.keyword,
      businessRatio: ratioOf(p)!,
      basis: p.basis,
      basisBusiness: p.basis === 'AREA' ? Number(area.business) : p.basis === 'TIME' ? Number(time.business) : null,
      basisTotal: p.basis === 'AREA' ? Number(area.total) : p.basis === 'TIME' ? Number(time.total) : null,
      memo: null,
    }))
    if (await onSave(inputs)) setOpen(false)
    setSaving(false)
  }

  return (
    <div className="card">
      <div className="card-head">
        <h2>かんたん設定</h2>
        {!open && <button className={rules.length === 0 ? '' : 'secondary'} onClick={() => setOpen(true)}>はじめる</button>}
      </div>
      <p className="hint" style={{ marginBottom: open ? '0.75rem' : 0 }}>
        自宅で仕事をしている人向けです。当てはまる支払いを選んで、仕事スペースの広さと仕事の時間を入れるだけで設定できます。
      </p>
      {open && (
        <div className="form-stack">
          <div>
            <div className="field-label">1. 仕事にも使っている支払いを選ぶ</div>
            <div className="preset-grid">
              {presets.map((p) => (
                <label key={p.key} className={`preset${selected.has(p.key) ? ' on' : ''}`}>
                  <input type="checkbox" checked={selected.has(p.key)} onChange={() => toggle(p.key)} />
                  <span>{p.name}<small>{p.note}</small></span>
                </label>
              ))}
            </div>
          </div>

          {chosen.some((p) => p.basis === 'AREA') && (
            <div className="basis-box">
              <div className="field-label">
                <span>2. 家の広さ（{chosen.filter((p) => p.basis === 'AREA').map((p) => p.name).join('・')}に使います）
                  <Tip label="広さの入れ方">間取り図の㎡数を入れます。仕事専用の部屋の広さ ÷ 家全体の広さ が割合になります。リビングの一角などを使う場合は、使っている部分のおおよその広さで構いません。畳数でもOKです（1畳 ≒ 1.62㎡）。</Tip>
                </span>
              </div>
              <div className="basis-row">
                <label>仕事スペース（㎡）<input type="number" inputMode="decimal" min={0} step="0.01" value={area.business} onChange={(e) => setArea({ ...area, business: e.target.value })} placeholder="例: 10" /></label>
                <span className="op">÷</span>
                <label>家全体（㎡）<input type="number" inputMode="decimal" min={0} step="0.01" value={area.total} onChange={(e) => setArea({ ...area, total: e.target.value })} placeholder="例: 60" /></label>
                <span className="op">= <span className="result-ratio">{areaRatio ?? '—'}%</span></span>
              </div>
            </div>
          )}

          {chosen.some((p) => p.basis === 'TIME') && (
            <div className="basis-box">
              <div className="field-label">
                <span>3. 使う時間（{chosen.filter((p) => p.basis === 'TIME').map((p) => p.name).join('・')}に使います）
                  <Tip label="時間の入れ方">1週間のうち仕事で使う時間 ÷ 起きていて使う時間全体 の考え方です。例: 平日8時間×5日=40時間、1週間で使うのが合計100時間なら 40 ÷ 100 = 40%。</Tip>
                </span>
              </div>
              <div className="basis-row">
                <label>仕事で使う（時間/週）<input type="number" inputMode="decimal" min={0} step="0.5" value={time.business} onChange={(e) => setTime({ ...time, business: e.target.value })} placeholder="例: 40" /></label>
                <span className="op">÷</span>
                <label>使う時間全体（時間/週）<input type="number" inputMode="decimal" min={0} step="0.5" value={time.total} onChange={(e) => setTime({ ...time, total: e.target.value })} placeholder="例: 100" /></label>
                <span className="op">= <span className="result-ratio">{timeRatio ?? '—'}%</span></span>
              </div>
            </div>
          )}

          {chosen.filter((p) => p.basis === 'OTHER').map((p) => (
            <label key={p.key}>{p.name}で仕事に使う割合（%）
              <input type="number" inputMode="decimal" min={0} max={100} value={other[p.key] ?? ''} onChange={(e) => setOther({ ...other, [p.key]: e.target.value })} placeholder="例: 走行距離のうち仕事の割合" />
            </label>
          ))}

          {chosen.length > 0 && (
            <div className="table-wrap">
              <table>
                <thead><tr><th>作るルール</th><th>対象</th><th className="num">仕事の割合</th></tr></thead>
                <tbody>
                  {chosen.map((p) => {
                    const exists = rules.some((r) => r.accountId === byCode(p.code)!.id && (r.keyword ?? null) === p.keyword)
                    return (
                      <tr key={p.key}>
                        <td>{p.name}{exists && <span className="badge warn">上書き</span>}</td>
                        <td>{byCode(p.code)!.name}{p.keyword ? `（「${p.keyword}」を含む支払い）` : '（全体）'}</td>
                        <td className="num">{ratioOf(p) ?? '—'}%</td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          )}
          <p className="hint">対象の言葉は、あとで「設定済みのルール」の編集で変えられます。支払いを登録するときは取引先や摘要に「管理費」などの言葉が入るようにしてください。</p>
          <div className="row">
            <button onClick={save} disabled={!ready || saving}>{saving ? '保存中…' : `${chosen.length}件のルールを保存`}</button>
            <button className="secondary" onClick={() => setOpen(false)}>やめる</button>
          </div>
        </div>
      )}
    </div>
  )
}

interface EditableProposal extends HouseholdRuleInput {
  use: boolean
  source: string
}

/** 前年の確定申告書類（PDF・写真・CSV）をAIで読み取り、按分ルールの案を出す */
function PreviousReturnImport({ aiEnabled, accounts, expenseAccounts, rules, onSave }: {
  aiEnabled: boolean
  accounts: Account[]
  expenseAccounts: Account[]
  rules: HouseholdRule[]
  onSave: (inputs: HouseholdRuleInput[]) => Promise<boolean>
}) {
  const [files, setFiles] = useState<File[]>([])
  const [reading, setReading] = useState(false)
  const [result, setResult] = useState<PreviousReturnSummary>()
  const [items, setItems] = useState<EditableProposal[]>([])
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)

  const read = async () => {
    setReading(true)
    setError('')
    try {
      const r = await api.previousReturn(files)
      setResult(r)
      setItems(r.proposals.flatMap((p) => {
        const account = accounts.find((a) => a.code === p.accountCode)
        if (!account) return []
        return [{
          use: true, source: p.source, name: p.name, accountId: account.id, keyword: p.keyword, businessRatio: p.businessRatio,
          basis: 'OTHER' as const, basisBusiness: null, basisTotal: null, memo: `前年の申告から: ${p.source}`,
        }]
      }))
    } catch (e) {
      setError(fail(e))
    } finally {
      setReading(false)
    }
  }

  const update = (i: number, patch: Partial<EditableProposal>) => setItems((list) => list.map((it, j) => (j === i ? { ...it, ...patch } : it)))

  const save = async () => {
    setSaving(true)
    const ok = await onSave(items.filter((i) => i.use).map(({ use: _use, source: _source, ...input }) => input))
    setSaving(false)
    if (ok) { setResult(undefined); setItems([]); setFiles([]) }
  }

  return (
    <div className="card">
      <h2>前年の確定申告から読み込む</h2>
      <p className="hint">
        前年の<Term name="青色申告決算書" />（PDF・写真）や、按分の割合をまとめたメモ（CSV・テキスト）をアップロードすると、
        「地代家賃の内訳」などから按分の割合を読み取って、ルールの案を作ります。保存する前に確認・修正できます。
      </p>
      {!aiEnabled ? (
        <div className="notice warn">
          <Icon name="alert" />
          <span>この機能はAI読み取りを使います。サーバーの設定（.env）に ANTHROPIC_API_KEY を入れると使えるようになります。それまでは「かんたん設定」か「ルールを追加」で設定してください。</span>
        </div>
      ) : (
        <>
          <div className="row">
            <label className="button secondary" style={{ flexDirection: 'row' }}>
              <Icon name="upload" size={18} />ファイルを選ぶ
              <input type="file" multiple accept="application/pdf,image/*,.csv,.txt,.xml,.xtx" style={{ display: 'none' }}
                onChange={(e) => { setFiles([...(e.target.files ?? [])]); setResult(undefined) }} />
            </label>
            {files.length > 0 && <span className="hint" style={{ margin: 0 }}>{files.map((f) => f.name).join('、')}</span>}
            <button onClick={read} disabled={files.length === 0 || reading}>
              {reading ? <><span className="spinner" />読み取り中…</> : <><Icon name="sparkle" size={18} />読み取る</>}
            </button>
          </div>
          <p className="hint">書類の画像はAnthropic社のAI（Claude）に送られて読み取られます。マイナンバーが写っているページは含めないでください。</p>
        </>
      )}
      {error && <div className="notice error"><Icon name="alert" />{error}</div>}

      {result && (
        <div className="form-stack" style={{ marginTop: '0.75rem' }}>
          {result.year && <p className="ok" style={{ margin: 0 }}>{result.year}年分（令和{result.year - 2018}年分）の書類として読み取りました。</p>}
          {result.notes.map((n) => <p key={n} className="hint" style={{ margin: 0 }}>{n}</p>)}
          {items.map((it, i) => {
            const exists = rules.some((r) => r.accountId === it.accountId && (r.keyword ?? null) === (it.keyword?.trim() || null))
            return (
              <div key={i} className="proposal">
                <input type="checkbox" checked={it.use} onChange={(e) => update(i, { use: e.target.checked })} aria-label={`${it.name}を保存する`} />
                <div className="fields">
                  <label>名前<input value={it.name} onChange={(e) => update(i, { name: e.target.value })} /></label>
                  <label>科目
                    <select value={it.accountId} onChange={(e) => update(i, { accountId: Number(e.target.value) })}>
                      {expenseAccounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
                    </select>
                  </label>
                  <label>キーワード<input value={it.keyword ?? ''} placeholder="空欄なら科目全体" onChange={(e) => update(i, { keyword: e.target.value || null })} /></label>
                  <label>仕事の割合（%）<input type="number" min={0} max={100} step="0.01" value={it.businessRatio} onChange={(e) => update(i, { businessRatio: Number(e.target.value) })} /></label>
                </div>
                <div className="src">根拠: {it.source}{exists && <span className="badge warn">今のルールを上書き</span>}</div>
              </div>
            )
          })}
          {items.length > 0 && (
            <div className="row">
              <button onClick={save} disabled={saving || !items.some((i) => i.use)}>{saving ? '保存中…' : '選んだルールを保存'}</button>
            </div>
          )}
          {result.expenses.length > 0 && (
            <details className="more">
              <summary>前年の経費（参考）</summary>
              <table>
                <tbody>
                  {result.expenses.map((e) => <tr key={e.label}><td>{e.label}</td><td className="num">{yen(e.amount)}</td></tr>)}
                </tbody>
              </table>
            </details>
          )}
        </div>
      )}
    </div>
  )
}

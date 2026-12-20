import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type Invoice, type InvoiceInput, type InvoiceIssuer, type JournalEntry } from '../api'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { useToast } from '../components/Toast'
import { Term, Tip } from '../components/Term'
import { endOfNextMonth, invoiceTotals, monthRange, shiftMonth } from '../invoice'
import { InvoiceBadges } from './Invoices'

const EMPTY_ISSUER: InvoiceIssuer = {
  name: '', address: '', phone: '', email: '', registrationNo: '',
  bankName: '', branchName: '', accountType: '普通', accountNumber: '', accountHolder: '', feeBearer: '振込側負担',
}

/** 金額は入力中の文字列で持つ（空欄・マイナスを扱うため） */
interface ItemDraft { name: string; amount: string }

const thisMonth = () => {
  const d = new Date()
  return { year: d.getFullYear(), month: d.getMonth() + 1 }
}

function blankInvoice(invoiceNo: string, issuer: InvoiceIssuer): InvoiceInput {
  const { year, month } = thisMonth()
  const range = monthRange(year, month)
  const issueDate = today()
  return {
    invoiceNo,
    title: `${year}年${month}月分`,
    issueDate,
    clientName: '',
    clientHonorific: '御中',
    periodFrom: range.from,
    periodTo: range.to,
    items: [{ name: '', amount: 0 }],
    taxMode: 'EXCLUSIVE',
    taxRate: 10,
    withholding: false,
    withholdingAmount: null,
    dueDate: endOfNextMonth(issueDate),
    notes: '',
    issuer,
  }
}

const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : String(err))
const date = (s: string) => s.replaceAll('-', '/')

/** 請求書の作成・編集。保存すると PDF を作って証憑にし、売上の記帳・ひも付けまでこの画面でできる */
export default function InvoiceEditor() {
  const { id } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const toast = useToast()
  const [invoice, setInvoice] = useState<Invoice>()
  const [form, setForm] = useState<InvoiceInput>()
  const [items, setItems] = useState<ItemDraft[]>([])
  const [withholdingText, setWithholdingText] = useState('')
  const [saveIssuer, setSaveIssuer] = useState(true)
  const [issuerOpen, setIssuerOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  const load = (inv: Invoice) => {
    setInvoice(inv)
    setForm(inv.input)
    setItems(inv.input.items.map((i) => ({ name: i.name, amount: String(i.amount) })))
    setWithholdingText(inv.input.withholdingAmount != null ? String(inv.input.withholdingAmount) : '')
  }

  useEffect(() => {
    setError('')
    if (id) {
      api.invoice(Number(id)).then(load).catch((err) => setError(errorText(err)))
      return
    }
    const from = params.get('from')
    Promise.all([api.nextInvoiceNumber(), api.invoiceIssuer(), from ? api.invoice(Number(from)) : Promise.resolve(undefined)])
      .then(([{ invoiceNo }, issuer, source]) => {
        const input = source ? { ...shiftMonth(source.input), invoiceNo, issuer } : blankInvoice(invoiceNo, { ...EMPTY_ISSUER, ...issuer })
        setInvoice(undefined)
        setForm(input)
        setItems(input.items.map((i) => ({ name: i.name, amount: i.amount ? String(i.amount) : '' })))
        setWithholdingText('')
        setIssuerOpen(!issuer.name || !issuer.bankName)
      })
      .catch((err) => setError(errorText(err)))
  }, [id, params])

  const input: InvoiceInput | undefined = useMemo(() => form && {
    ...form,
    items: items.filter((i) => i.name.trim() || i.amount).map((i) => ({ name: i.name, amount: Number(i.amount || 0) })),
    withholdingAmount: form.withholding && withholdingText !== '' ? Number(withholdingText) : null,
  }, [form, items, withholdingText])
  const totals = input ? invoiceTotals(input) : undefined

  if (!form || !input || !totals) {
    return <section>{error ? <div className="notice error">{error}</div> : <div className="hint">読み込み中…</div>}</section>
  }

  const set = <K extends keyof InvoiceInput>(k: K, v: InvoiceInput[K]) => setForm({ ...form, [k]: v })
  const setIssuer = (k: keyof InvoiceIssuer, v: string) => setForm({ ...form, issuer: { ...form.issuer, [k]: v } })
  const setPeriodMonth = (offset: number) => {
    const { year, month } = thisMonth()
    const d = new Date(year, month - 1 + offset, 1)
    const range = monthRange(d.getFullYear(), d.getMonth() + 1)
    setForm({ ...form, periodFrom: range.from, periodTo: range.to, title: `${d.getFullYear()}年${d.getMonth() + 1}月分` })
  }
  const dirty = !invoice || JSON.stringify(invoice.input) !== JSON.stringify(input)

  /** 保存して PDF を作る。作った PDF は証憑として残る */
  const save = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      let saved = invoice
      if (dirty || !saved) {
        saved = saved
          ? await api.updateInvoice(saved.id, saved.version, input, saveIssuer)
          : await api.createInvoice(input, saveIssuer)
        // PDF の作成に失敗しても、保存できた内容で続きからやり直せるようにする
        load(saved)
      }
      const issued = saved.issued ? saved : await api.issueInvoice(saved.id)
      load(issued)
      toast('success', `請求書 ${issued.input.invoiceNo} の PDF を作りました（証憑に保存）`)
      if (!id) navigate(`/invoices/${issued.id}`, { replace: true })
    } catch (err) {
      setError(errorText(err))
    } finally {
      setBusy(false)
    }
  }

  const preview = async () => {
    // ポップアップがブロックされないよう、先に窓を開けておく
    const w = window.open('', '_blank')
    try {
      const { blob } = await api.previewInvoice(input)
      const url = URL.createObjectURL(blob)
      if (w) w.location.href = url
      else window.location.href = url
      setTimeout(() => URL.revokeObjectURL(url), 60_000)
    } catch (err) {
      w?.close()
      setError(errorText(err))
    }
  }

  const remove = async () => {
    if (!invoice || !window.confirm(`請求書 ${invoice.input.invoiceNo} を削除しますか？`)) return
    try {
      await api.deleteInvoice(invoice.id)
      toast('info', '請求書を削除しました')
      navigate('/invoices')
    } catch (err) {
      setError(errorText(err))
    }
  }

  return (
    <form onSubmit={save}>
      <div className="page-head">
        <div>
          <h2>{invoice ? `請求書 ${invoice.input.invoiceNo}` : '新しい請求書'}</h2>
          <p>{invoice ? <InvoiceBadges invoice={invoice} /> : '入力して「保存して PDF を作る」を押すと、PDF ができて証憑に保存されます。'}</p>
        </div>
        <Link className="button secondary" to="/invoices">一覧へ</Link>
      </div>

      {error && <div className="notice error" role="alert">{error}</div>}

      {invoice && <AfterIssue invoice={invoice} dirty={dirty} onChange={load} />}

      <div className="card form-stack">
        <div className="card-head"><h2>宛先と期間</h2></div>
        <div className="form-grid">
          <label className="wide"><span>請求先（取引先の名前）</span>
            <div className="row">
              <input value={form.clientName} onChange={(e) => set('clientName', e.target.value)} placeholder="例: 株式会社サンプル" required style={{ flex: 1 }} />
              <select value={form.clientHonorific} onChange={(e) => set('clientHonorific', e.target.value)} aria-label="敬称" style={{ width: 'auto' }}>
                <option>御中</option><option>様</option>
              </select>
            </div>
          </label>
          <label><span>請求書番号</span><input value={form.invoiceNo} onChange={(e) => set('invoiceNo', e.target.value)} required /></label>
          <label><span>発行日</span><input type="date" value={form.issueDate} onChange={(e) => set('issueDate', e.target.value)} required /></label>
          <label><span>表題（例: 2026年11月分）</span><input value={form.title} onChange={(e) => set('title', e.target.value)} /></label>
          <label><span>支払期日</span><input type="date" value={form.dueDate ?? ''} onChange={(e) => set('dueDate', e.target.value || null)} /></label>
          <label><span>対象期間（から）</span><input type="date" value={form.periodFrom ?? ''} onChange={(e) => set('periodFrom', e.target.value || null)} /></label>
          <label><span>対象期間（まで）</span><input type="date" value={form.periodTo ?? ''} onChange={(e) => set('periodTo', e.target.value || null)} /></label>
        </div>
        <div className="chips">
          <button type="button" className="chip" onClick={() => setPeriodMonth(0)}>今月分にする</button>
          <button type="button" className="chip" onClick={() => setPeriodMonth(-1)}>先月分にする</button>
          {form.issueDate && <button type="button" className="chip" onClick={() => set('dueDate', endOfNextMonth(form.issueDate))}>期日を翌月末に</button>}
        </div>
      </div>

      <div className="card form-stack">
        <div className="card-head"><h2>請求明細</h2></div>
        <div className="invoice-items">
          {items.map((item, i) => (
            <div key={i} className="invoice-item">
              <input value={item.name} onChange={(e) => setItems(items.map((x, j) => (j === i ? { ...x, name: e.target.value } : x)))}
                placeholder="請求項目（例: ソフトウェア開発業務）" aria-label={`${i + 1}行目の請求項目`} />
              <AmountInput value={item.amount} onChange={(v) => setItems(items.map((x, j) => (j === i ? { ...x, amount: v } : x)))} allowNegative />
              {items.length > 1 && <button type="button" className="link" onClick={() => setItems(items.filter((_, j) => j !== i))} aria-label={`${i + 1}行目を消す`}>消す</button>}
            </div>
          ))}
        </div>
        <div className="row">
          <button type="button" className="secondary" onClick={() => setItems([...items, { name: '', amount: '' }])}><Icon name="plus" size={16} />行を追加</button>
          <span className="hint" style={{ margin: 0 }}>値引きはマイナスの金額で入れます</span>
        </div>
        <div className="form-grid">
          <div>
            <div className="field-label"><span>明細の金額は（外税・内税）</span></div>
            <div className="segmented">
              <button type="button" className={form.taxMode === 'EXCLUSIVE' ? 'active' : ''} onClick={() => set('taxMode', 'EXCLUSIVE')}>税抜で入力</button>
              <button type="button" className={form.taxMode === 'INCLUSIVE' ? 'active' : ''} onClick={() => set('taxMode', 'INCLUSIVE')}>税込で入力</button>
            </div>
          </div>
          <label><span>消費税率</span>
            <select value={form.taxRate} onChange={(e) => set('taxRate', Number(e.target.value))}>
              <option value={10}>10%</option>
              <option value={8}>8%（軽減税率）</option>
              <option value={0}>0%（対象外・海外向けなど）</option>
            </select>
          </label>
        </div>
        <label className="inline">
          <input type="checkbox" checked={form.withholding} onChange={(e) => set('withholding', e.target.checked)} />
          <span><Term name="源泉徴収">源泉徴収</Term>される報酬（デザイン・原稿料・講演料など）</span>
          <Tip label="源泉徴収について">個人に払う一部の報酬は、払う側が所得税を差し引きます。ソフトウェア開発の請負は、ふつう源泉徴収の対象外です。分からなければ取引先に確認してください。</Tip>
        </label>
        {form.withholding && (
          <label style={{ maxWidth: 260 }}><span>源泉徴収税額（空欄なら自動: 税抜 × 10.21%）</span>
            <AmountInput value={withholdingText} onChange={setWithholdingText} placeholder={String(invoiceTotals({ ...input, withholdingAmount: null }).withholdingTax)} />
          </label>
        )}
        <div className="invoice-totals">
          <div><span>税抜金額</span><strong>{yen(totals.subtotal)}</strong></div>
          <div><span>消費税（{form.taxRate}%）</span><strong>{yen(totals.tax)}</strong></div>
          <div className="big"><span>税込金額</span><strong>{yen(totals.total)}</strong></div>
          {form.withholding && <div><span>源泉徴収税額</span><strong>− {yen(totals.withholdingTax)}</strong></div>}
          {form.withholding && <div className="big"><span>差引請求額</span><strong>{yen(totals.billed)}</strong></div>}
        </div>
      </div>

      <div className="card form-stack">
        <div className="card-head">
          <h2>請求元と振込先</h2>
          <button type="button" className="secondary" onClick={() => setIssuerOpen(!issuerOpen)}>{issuerOpen ? '閉じる' : '変更する'}</button>
        </div>
        {!issuerOpen ? (
          <div className="hint" style={{ margin: 0, whiteSpace: 'pre-line' }}>
            {form.issuer.name || '（名前が未入力）'}　{form.issuer.registrationNo || '登録番号なし'}{'\n'}
            {[form.issuer.bankName, form.issuer.branchName, form.issuer.accountType, form.issuer.accountNumber, form.issuer.accountHolder].filter(Boolean).join(' ') || '振込先が未入力'}
          </div>
        ) : (
          <>
            <div className="form-grid">
              <label><span>正式名称（氏名・屋号）</span><input value={form.issuer.name} onChange={(e) => setIssuer('name', e.target.value)} placeholder="青色 太郎" /></label>
              <label><span><Term name="登録番号">適格請求書発行事業者の登録番号</Term></span><input value={form.issuer.registrationNo} onChange={(e) => setIssuer('registrationNo', e.target.value)} placeholder="T1234567890123" /></label>
              <label className="wide"><span>住所（改行で2行目に）</span><textarea rows={2} value={form.issuer.address} onChange={(e) => setIssuer('address', e.target.value)} /></label>
              <label><span>電話</span><input value={form.issuer.phone} onChange={(e) => setIssuer('phone', e.target.value)} inputMode="tel" /></label>
              <label><span>メール</span><input value={form.issuer.email} onChange={(e) => setIssuer('email', e.target.value)} inputMode="email" /></label>
              <label><span>金融機関名</span><input value={form.issuer.bankName} onChange={(e) => setIssuer('bankName', e.target.value)} placeholder="〇〇銀行" /></label>
              <label><span>支店名</span><input value={form.issuer.branchName} onChange={(e) => setIssuer('branchName', e.target.value)} placeholder="〇〇支店" /></label>
              <label><span>預金種別</span>
                <select value={form.issuer.accountType} onChange={(e) => setIssuer('accountType', e.target.value)}>
                  <option>普通</option><option>当座</option><option>貯蓄</option>
                </select>
              </label>
              <label><span>口座番号</span><input value={form.issuer.accountNumber} onChange={(e) => setIssuer('accountNumber', e.target.value)} inputMode="numeric" /></label>
              <label><span>口座名義</span><input value={form.issuer.accountHolder} onChange={(e) => setIssuer('accountHolder', e.target.value)} /></label>
              <label><span>振込手数料の負担</span>
                <select value={form.issuer.feeBearer} onChange={(e) => setIssuer('feeBearer', e.target.value)}>
                  <option>振込側負担</option><option>当方負担</option><option value="">書かない</option>
                </select>
              </label>
            </div>
            <label className="inline"><input type="checkbox" checked={saveIssuer} onChange={(e) => setSaveIssuer(e.target.checked)} />この請求元・振込先を次の請求書でも使う</label>
          </>
        )}
      </div>

      <div className="card form-stack">
        <label><span>備考（PDF の最後に出ます）</span><textarea rows={3} value={form.notes} onChange={(e) => set('notes', e.target.value)} placeholder="例: 恐れ入りますが、振込手数料はご負担ください。" /></label>
      </div>

      <div className="row invoice-actions">
        <button type="submit" className="big" disabled={busy || (!dirty && !!invoice?.issued)}>
          <Icon name="doc" size={18} />{busy ? '作成中…' : dirty || !invoice?.issued ? '保存して PDF を作る' : 'PDF は最新です'}
        </button>
        <button type="button" className="secondary" onClick={preview} disabled={busy}>プレビュー</button>
        {invoice && invoice.receiptCount === 0 && <button type="button" className="link" onClick={remove}>この請求書を削除</button>}
      </div>
    </form>
  )
}

/** 保存後: PDF を開く・売上として記帳・登録済みの売上にひも付け・入金の記録 */
function AfterIssue({ invoice, dirty, onChange }: { invoice: Invoice; dirty: boolean; onChange: (inv: Invoice) => void }) {
  const toast = useToast()
  const [bookDate, setBookDate] = useState(invoice.input.issueDate)
  const [payment, setPayment] = useState<'RECEIVABLE' | 'BANK'>('RECEIVABLE')
  const [payDate, setPayDate] = useState(() => (invoice.input.dueDate && invoice.input.dueDate < today() ? invoice.input.dueDate : today()))
  const [candidates, setCandidates] = useState<JournalEntry[]>()
  const [accounts, setAccounts] = useState<Account[]>([])
  const [selected, setSelected] = useState('')
  const [busy, setBusy] = useState(false)
  const booked = invoice.entry && !invoice.entry.deleted ? invoice.entry : null
  const paid = invoice.paidEntry && !invoice.paidEntry.deleted ? invoice.paidEntry : null

  useEffect(() => {
    if (booked) return
    const year = Number(invoice.input.issueDate.slice(0, 4))
    Promise.all([api.accounts(), api.journalEntries(year), api.journalEntries(year + 1)])
      .then(([acc, a, b]) => {
        setAccounts(acc)
        const revenue = new Set(acc.filter((x) => x.category === 'REVENUE').map((x) => x.id))
        const list = [...a, ...b].filter((e) => !e.deleted && e.lines.some((l) => l.side === 'C' && revenue.has(l.accountId)))
        setCandidates(list)
        const total = invoice.totals.total
        const best = list.find((e) => e.lines.some((l) => l.side === 'C' && revenue.has(l.accountId) && l.amount === total) && e.partner === invoice.input.clientName)
        setSelected(best ? String(best.id) : '')
      })
      .catch(() => setCandidates([]))
  }, [booked, invoice])

  const run = async (action: () => Promise<Invoice>, message: string) => {
    setBusy(true)
    try {
      onChange(await action())
      toast('success', message)
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      setBusy(false)
    }
  }

  const revenueIds = new Set(accounts.filter((x) => x.category === 'REVENUE').map((x) => x.id))
  const revenueOf = (e: JournalEntry) => e.lines.filter((l) => l.side === 'C' && revenueIds.has(l.accountId)).reduce((s, l) => s + l.amount, 0)

  return (
    <div className="card form-stack invoice-after">
      <div className="card-head"><h2>PDF と売上</h2></div>
      {dirty && <div className="notice warn">内容を変えました。下の「保存して PDF を作る」を押すと、新しい PDF ができます（前の PDF も証憑として残ります）。</div>}
      {!dirty && !invoice.issued && <div className="notice warn">今の内容の PDF はまだありません。下の「保存して PDF を作る」を押してください。</div>}
      {invoice.receiptId && (
        <div className="row">
          <a className="button secondary" href={api.receiptFileUrl(invoice.receiptId)} target="_blank" rel="noreferrer"><Icon name="doc" size={18} />PDF を開く</a>
          <a className="button secondary" href={api.receiptFileUrl(invoice.receiptId)} download={`${invoice.input.clientName}_請求書_${invoice.input.title || invoice.input.invoiceNo}.pdf`}>ダウンロード</a>
          {invoice.receiptCount > 1 && <span className="hint" style={{ margin: 0 }}>これまでに {invoice.receiptCount} 回作成（古い PDF も<Link to="/receipts">証憑</Link>に残っています）</span>}
        </div>
      )}

      {booked ? (
        <>
          <div className="row">
            <Icon name="check" size={18} />
            <span>{date(booked.entryDate)} に売上 {yen(booked.amount)} として記帳済み（PDF はこの仕訳の証憑です）</span>
            <Link className="button secondary small" to={`/journal/${booked.id}`}>仕訳を開く</Link>
            <button type="button" className="link" disabled={busy} onClick={() => run(() => api.unlinkInvoice(invoice.id), 'ひも付けを外しました（仕訳は残っています）')}>ひも付けを外す</button>
          </div>
          {booked.amount !== invoice.totals.total && (
            <div className="notice warn">記帳した売上 {yen(booked.amount)} と、請求書の税込金額 {yen(invoice.totals.total)} が違います。仕訳を開いて直してください。</div>
          )}
          {paid ? (
            <div className="row"><Icon name="check" size={18} /><span>{date(paid.entryDate)} に入金 {yen(paid.amount)} を記録済み</span><Link className="button secondary small" to={`/journal/${paid.id}`}>仕訳を開く</Link></div>
          ) : booked.receivable > 0 && (
            <div className="form-stack">
              <div className="hint" style={{ margin: 0 }}>入金されたら記録します（<Term name="普通預金" /> / <Term name="売掛金" /> {yen(booked.receivable)}）。<b>明細取込でこの入金を登録済みなら押さないでください</b>（二重になります）。</div>
              <div className="row">
                <input type="date" value={payDate} onChange={(e) => setPayDate(e.target.value)} aria-label="入金日" style={{ width: 'auto' }} />
                <button type="button" disabled={busy || !payDate} onClick={() => run(() => api.invoicePayment(invoice.id, payDate, 'BANK'), '入金を記録しました')}>口座への入金を記録</button>
              </div>
            </div>
          )}
        </>
      ) : (
        <>
          <div className="form-stack">
            <div className="field-label"><span>売上として記帳する</span></div>
            <div className="segmented" style={{ maxWidth: 460 }}>
              <button type="button" className={payment === 'RECEIVABLE' ? 'active' : ''} onClick={() => setPayment('RECEIVABLE')}>まだ入金されていない</button>
              <button type="button" className={payment === 'BANK' ? 'active' : ''} onClick={() => setPayment('BANK')}>もう口座に入金された</button>
            </div>
            <div className="hint" style={{ margin: 0 }}>
              {payment === 'RECEIVABLE'
                ? <>請求した日に <Term name="売掛金" /> {yen(invoice.totals.billed)} / 売上高 {yen(invoice.totals.total)} で記帳し、入金されたらこの画面で入金を記録します。</>
                : <>入金日に <Term name="普通預金" /> {yen(invoice.totals.billed)} / 売上高 {yen(invoice.totals.total)} で記帳します。</>}
              {invoice.totals.withholdingTax > 0 && <> 源泉徴収税額 {yen(invoice.totals.withholdingTax)} は「源泉所得税」で記帳します（確定申告で差し引けます）。</>}
            </div>
            <div className="row">
              <label className="inline">{payment === 'RECEIVABLE' ? '記帳日' : '入金日'}<input type="date" value={bookDate} onChange={(e) => setBookDate(e.target.value)} /></label>
              <button type="button" disabled={busy || !bookDate} onClick={() => run(() => api.bookInvoice(invoice.id, bookDate, payment), `売上 ${yen(invoice.totals.total)} を記帳し、PDF をひも付けました`)}>
                売上 {yen(invoice.totals.total)} を記帳
              </button>
            </div>
          </div>
          {candidates && candidates.length > 0 && (
            <div className="form-stack">
              <div className="field-label"><span>または、登録済みの売上にひも付ける</span></div>
              <div className="row">
                <select value={selected} onChange={(e) => setSelected(e.target.value)} aria-label="ひも付ける売上" style={{ flex: 1, minWidth: 220 }}>
                  <option value="">売上の仕訳を選ぶ…</option>
                  {candidates.map((e) => (
                    <option key={e.id} value={e.id}>{date(e.entryDate)} {e.partner ?? ''} {e.description} {yen(revenueOf(e))}</option>
                  ))}
                </select>
                <button type="button" className="secondary" disabled={busy || !selected} onClick={() => run(() => api.linkInvoice(invoice.id, Number(selected)), 'PDF を売上の仕訳にひも付けました')}>ひも付ける</button>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  )
}

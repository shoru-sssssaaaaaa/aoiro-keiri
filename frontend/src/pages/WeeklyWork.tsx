import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type Errand, type InboxItem, type Invoice, type TaxCategory } from '../api'
import EmptyState from '../components/EmptyState'
import Icon, { type IconName } from '../components/Icon'
import { useToast } from '../components/Toast'
import WeeklyTabs from '../components/WeeklyTabs'
import { draftEntry, draftFrom, draftProblem } from '../inboxDraft'
import { invoiceTotals } from '../invoice'
import { lastPayment, PAYMENTS } from '../payments'
import { RECEIPT_ACCEPT, sendToInbox } from '../receiptUpload'
import { draftNotes, dueLabel, invoicesToSend, monthlyNumber, nextInvoiceDrafts, splitDeadlines, type InvoiceDraft } from '../weekly'

const POLL_MS = 2500
const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : err instanceof Error ? err.message : String(err))
const date = (s: string) => s.replaceAll('-', '/')
const monthLabel = (m: string) => `${Number(m.slice(0, 4))}年${Number(m.slice(5))}月分`
const working = (i: InboxItem) => i.status === 'PENDING' || i.status === 'ANALYZING'

/** OK を付けたものを、下のボタンでまとめて実行する1件 */
interface Task { key: string; run: () => Promise<unknown> }

/**
 * 今週のしごと。準備できているもの（レシート・請求書の下書き・期限）に OK を付け、最後にまとめて登録する。
 * OK を付けただけでは何も保存しない。
 */
export default function WeeklyWork() {
  const toast = useToast()
  const [inbox, setInbox] = useState<InboxItem[]>()
  const [invoices, setInvoices] = useState<Invoice[]>()
  const [errands, setErrands] = useState<Errand[]>()
  const [accounts, setAccounts] = useState<Account[]>()
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [checked, setChecked] = useState<Set<string>>(new Set())
  const [failed, setFailed] = useState<Record<string, string>>({})
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  const loadInbox = useCallback(() => api.inbox().then(setInbox), [])
  const load = useCallback(
    () => Promise.all([api.accounts().then(setAccounts), api.taxCategories().then(setTaxes), loadInbox(), api.invoices().then(setInvoices), api.errands().then(setErrands)])
      .then(() => setError(''), (e) => setError(errorText(e))),
    [loadInbox],
  )
  useEffect(() => {
    void load()
  }, [load])

  const anyWorking = inbox?.some(working) ?? false
  useEffect(() => {
    if (!anyWorking) return
    const t = setInterval(() => void loadInbox().catch(() => undefined), POLL_MS)
    return () => clearInterval(t)
  }, [anyWorking, loadInbox])

  const now = today()
  const expenseAccounts = (accounts ?? []).filter((a) => a.active && a.category === 'EXPENSE' && a.code !== '511')
  const receipts = (inbox ?? []).map((item) => {
    const draft = working(item) || !accounts ? undefined : draftFrom(item, expenseAccounts, taxes, lastPayment(), now)
    // 日付が読めなかったときの今日の日付は仮のものなので、確かめるまで OK にさせない（年をまたぐと別の年の経費になる）
    const problem = draft && (draftProblem(draft) ?? (item.suggestion?.transactionDate ? null : '日付を読み取れませんでした'))
    return { key: `receipt-${item.id}`, item, draft, problem }
  })
  const toSend = invoicesToSend(invoices ?? [])
  const drafts = nextInvoiceDrafts(invoices ?? [], now)
  const buys = (errands ?? []).filter((e) => e.kind === 'BUY')
  const deadlines = splitDeadlines(errands ?? [], now)

  const createDraft = async (d: InvoiceDraft) => {
    const monthly = monthlyNumber(d.source.input, d.month)
    const invoiceNo = monthly && !invoices?.some((i) => i.input.invoiceNo === monthly) ? monthly : (await api.nextInvoiceNumber()).invoiceNo
    return api.createNextInvoice(d.source.id, { ...d.input, invoiceNo })
  }
  const tasks: Task[] = [
    ...receipts.flatMap((r) => {
      const entry = r.draft && !r.problem && draftEntry(r.draft, accounts ?? [])
      return entry ? [{ key: r.key, run: () => api.inboxPost(r.item.id, entry) }] : []
    }),
    ...drafts.map((d) => ({ key: `invoice-${d.source.id}`, run: () => createDraft(d) })),
    ...deadlines.soon.map((e) => ({ key: `errand-${e.id}`, run: () => api.errandDone(e.id) })),
  ]
  const selected = tasks.filter((t) => checked.has(t.key))

  const setAll = (keys: string[], on: boolean) => setChecked((s) => {
    const n = new Set(s)
    for (const k of keys) if (on) n.add(k); else n.delete(k)
    return n
  })
  const ok = (key: string, label: string) => (
    <OkButton on={checked.has(key)} disabled={busy} label={label} onClick={() => setAll([key], !checked.has(key))} />
  )

  const runAll = async () => {
    setBusy(true)
    const errors: Record<string, string> = {}
    // 請求書番号は1枚ずつ決まるので、順番に実行する
    for (const t of selected) {
      try {
        await t.run()
      } catch (err) {
        errors[t.key] = errorText(err)
      }
    }
    setFailed(errors)
    setChecked(new Set())
    await load()
    setBusy(false)
    const bad = Object.keys(errors).length
    const good = selected.length - bad
    if (good > 0) toast('success', `${good}件を終わらせました。おつかれさまでした`)
    if (bad > 0) toast('error', `${bad}件はできませんでした。理由を確かめてください`)
  }

  const act = async (action: () => Promise<unknown>, message: string, undo?: () => Promise<unknown>) => {
    setBusy(true)
    try {
      await action()
      toast('success', message, undo && { label: '取り消す', run: () => void undo().then(load, (e) => toast('error', errorText(e))) })
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      await load()
      setBusy(false)
    }
  }

  // 写真は送れたのに完了にできなかったとき、撮り直して二重に送らないよう、送った証憑を覚えておく
  const [sent, setSent] = useState<Record<number, number>>({})
  const buyWithReceipt = (e: Errand, file?: File) => act(async () => {
    let receiptId = sent[e.id]
    if (file) {
      receiptId = (await sendToInbox(file)).receiptId
      setSent((s) => ({ ...s, [e.id]: receiptId }))
    }
    try {
      await api.errandDone(e.id, receiptId)
    } catch (err) {
      throw new Error(`レシートは保存できましたが、完了にできませんでした。撮り直さずに「完了にする」を押してください（${errorText(err)}）`, { cause: err })
    }
  }, `「${e.title}」を完了にしました。レシートは読み取りが終わったら、上の「レシート」に出ます`)

  const loaded = accounts && inbox && invoices && errands
  const nothing = loaded && receipts.length + drafts.length + toSend.length + buys.length + deadlines.soon.length === 0
  const okReceipts = receipts.filter((r) => r.draft && !r.problem).map((r) => r.key)
  const allReceipts = okReceipts.length > 1 && okReceipts.every((k) => checked.has(k))

  return (
    <section className="weekly">
      <WeeklyTabs />
      <div className="page-head">
        <div>
          <h2>今週のしごと</h2>
          <p>準備はできています。好きな時間にどうぞ</p>
        </div>
      </div>

      {error && <div className="notice error" role="alert"><Icon name="alert" size={18} />{error}</div>}
      {!loaded && !error && <p className="hint">読み込み中…</p>}

      {nothing && (
        <div className="card">
          <EmptyState icon="sparkle" title="今週のしごとは、全部終わっています">
            新しいレシートは、撮って送るとここに並びます。
            <div className="row"><Link className="button" to="/inbox"><Icon name="camera" size={18} />レシートを撮る</Link></div>
          </EmptyState>
        </div>
      )}

      {loaded && receipts.length > 0 && (
        <WeeklyCard icon="receipt" title={`レシート ${receipts.length}件`} hint="品名と金額は入力済みです。写真と合っていれば OK を押します"
          action={okReceipts.length > 1 && <OkButton on={allReceipts} disabled={busy} label="全部OK" onClick={() => setAll(okReceipts, !allReceipts)} />}>
          {receipts.map(({ key, item, draft, problem }) => (
            <WeeklyRow key={key} error={failed[key]}
              title={draft ? draft.description || draft.partner || '品名なし' : '読み取り中…'}
              amount={draft && Number(draft.amount) > 0 ? yen(Number(draft.amount)) : undefined}
              sub={draft ? [
                date(draft.date),
                draft.description && draft.partner,
                expenseAccounts.find((a) => a.id === draft.accountId)?.name,
                PAYMENTS.find((p) => p.code === draft.paymentCode)?.label,
              ] : ['AIが読み取っています。画面を閉じても続きます']}
              notes={item.suggestion?.notes}
              action={draft && (problem
                ? <Link className="button secondary small" to="/inbox">入力する</Link>
                : ok(key, 'OK'))}>
              <a href={api.receiptFileUrl(item.receiptId)} target="_blank" rel="noreferrer">写真を見る</a>
              {draft && !problem && <Link to="/inbox">直す</Link>}
              {problem && <span className="field-error">{problem}</span>}
            </WeeklyRow>
          ))}
        </WeeklyCard>
      )}

      {drafts.length > 0 && (
        <WeeklyCard icon="doc" title="請求書の下書き" hint="前の請求書と同じ内容で用意しました。OK で下書きを保存します（取引先には送りません）">
          {drafts.map((d) => {
            const key = `invoice-${d.source.id}`
            return (
              <WeeklyRow key={key} error={failed[key]}
                title={`${d.input.clientName} ${d.input.clientHonorific}`}
                amount={yen(invoiceTotals(d.input).billed)}
                sub={[d.input.title || monthLabel(d.month), d.input.items.map((i) => i.name).join('、'), `発行日 ${date(d.input.issueDate)}`]}
                notes={draftNotes(d)}
                action={ok(key, 'OK')}>
                <Link to={`/invoices/new?from=${d.source.id}&month=${d.month}`}>金額や内容を変えて作る</Link>
                <button type="button" className="link" disabled={busy}
                  onClick={() => void act(() => api.skipNextInvoice(d.source.id, d.month), `${monthLabel(d.month)}は作らないことにしました`, () => api.skipNextInvoice(d.source.id, d.source.nextSkippedMonth))}>
                  この月は作らない
                </button>
              </WeeklyRow>
            )
          })}
        </WeeklyCard>
      )}

      {toSend.length > 0 && (
        <WeeklyCard icon="external" title="送ってよい請求書" hint="「送ってOK」の返事が来ました。PDFをメールなどで送ったら「送った」を押します">
          {toSend.map((i) => (
            <WeeklyRow key={i.id} title={`${i.input.clientName} ${i.input.clientHonorific}`} amount={yen(i.totals.billed)} sub={[i.input.title, `発行日 ${date(i.input.issueDate)}`]}
              action={i.issued
                ? <button type="button" className="small" disabled={busy} onClick={() => void act(() => api.markInvoiceSent(i, true), '請求書を送ったと記録しました', () => api.markInvoiceSent(i, false))}>送った</button>
                : <button type="button" className="small" disabled={busy} onClick={() => void act(() => api.issueInvoice(i.id), 'PDFを作りました。「PDFを開く」から保存して送ってください')}>PDFを作る</button>}>
              {i.issued && i.receiptId && <a href={api.receiptFileUrl(i.receiptId)} target="_blank" rel="noreferrer">PDFを開く</a>}
              <Link to={`/invoices/${i.id}`}>請求書を見る</Link>
            </WeeklyRow>
          ))}
        </WeeklyCard>
      )}

      {buys.length > 0 && (
        <WeeklyCard icon="cart" title={`買う物 ${buys.length}件`} hint="買ったらレシートを撮ると完了です">
          {buys.map((e) => (
            <WeeklyRow key={e.id} title={e.title} sub={[e.dueOn && `${date(e.dueOn)}まで（${dueLabel(e.dueOn, now)}）`, e.note]}
              action={sent[e.id] ? <button type="button" className="small" disabled={busy} onClick={() => void buyWithReceipt(e)}>完了にする</button> : (
                <label className={`button small ${busy ? 'disabled' : ''}`}>
                  <Icon name="camera" size={16} />レシート
                  <input type="file" accept={RECEIPT_ACCEPT} hidden disabled={busy} onChange={(ev) => {
                    const file = ev.target.files?.[0]
                    ev.target.value = ''
                    if (file) void buyWithReceipt(e, file)
                  }} />
                </label>
              )}>
              {e.url && <a href={e.url} target="_blank" rel="noopener noreferrer">買うページを開く</a>}
              {!sent[e.id] && <button type="button" className="link" disabled={busy} onClick={() => void act(() => api.errandDone(e.id), `「${e.title}」を完了にしました`, () => api.reopenErrand(e.id))}>レシートなしで完了</button>}
              <RemoveErrand errand={e} busy={busy} act={act} />
            </WeeklyRow>
          ))}
        </WeeklyCard>
      )}

      {deadlines.soon.length > 0 && (
        <WeeklyCard icon="calendar" title="期限が近い用事" hint="頼んだ人の「今週の報告」にも出ます。直接知らせたら押します">
          {deadlines.soon.map((e) => (
            <WeeklyRow key={e.id} error={failed[`errand-${e.id}`]} title={e.title} sub={[date(e.dueOn!), dueLabel(e.dueOn!, now), e.note]} action={ok(`errand-${e.id}`, '知らせた')}>
              {e.url && <a href={e.url} target="_blank" rel="noopener noreferrer">ページを開く</a>}
              <RemoveErrand errand={e} busy={busy} act={act} />
            </WeeklyRow>
          ))}
        </WeeklyCard>
      )}

      {selected.length > 0 && (
        <div className="weekly-submit">
          <button type="button" className="big block" disabled={busy} onClick={() => void runAll()}>
            <Icon name="check" size={20} />{busy ? '登録しています…' : `確認した${selected.length}件をまとめてOK`}
          </button>
        </div>
      )}

      {loaded && deadlines.later.length > 0 && (
        <details className="card more">
          <summary>まだ先の期限 {deadlines.later.length}件（30日前になったら上に出ます）</summary>
          {deadlines.later.map((e) => (
            <WeeklyRow key={e.id} title={e.title} sub={[date(e.dueOn!), dueLabel(e.dueOn!, now), e.note]}>
              <RemoveErrand errand={e} busy={busy} act={act} />
            </WeeklyRow>
          ))}
        </details>
      )}

      {loaded && <AddErrand onAdded={load} />}
    </section>
  )
}

function OkButton({ on, disabled, label, onClick }: { on: boolean; disabled: boolean; label: string; onClick: () => void }) {
  return (
    <button type="button" className={`chip weekly-ok ${on ? 'active' : ''}`} aria-pressed={on} disabled={disabled} onClick={onClick}>
      {on && <Icon name="check" size={16} />}{label}
    </button>
  )
}

function WeeklyCard({ icon, title, hint, action, children }: { icon: IconName; title: string; hint: string; action?: ReactNode; children: ReactNode }) {
  return (
    <div className="card weekly-card">
      <div className="weekly-card-head">
        <span className="weekly-icon"><Icon name={icon} /></span>
        <div><h3>{title}</h3><p className="hint">{hint}</p></div>
        {action}
      </div>
      {children}
    </div>
  )
}

function WeeklyRow({ title, amount, sub, notes, error, action, children }: {
  title: string
  amount?: string
  sub: (string | null | undefined | false)[]
  notes?: string[]
  error?: string
  action?: ReactNode
  children?: ReactNode
}) {
  return (
    <div className="weekly-row">
      <div className="weekly-main">
        <div className="title">{title}{amount && <strong>{amount}</strong>}</div>
        <div className="sub">{sub.filter(Boolean).map((s) => <span key={String(s)}>{s}</span>)}</div>
        {notes?.map((n) => <div key={n} className="weekly-note"><Icon name="alert" size={14} />{n}</div>)}
        {error && <div className="field-error" role="alert">{error}</div>}
        <div className="weekly-links">{children}</div>
      </div>
      {action}
    </div>
  )
}

function RemoveErrand({ errand, busy, act }: { errand: Errand; busy: boolean; act: (action: () => Promise<unknown>, message: string) => Promise<void> }) {
  return (
    <button type="button" className="link" disabled={busy} onClick={() => {
      if (window.confirm(`「${errand.title}」を一覧から消しますか？`)) void act(() => api.deleteErrand(errand.id), `「${errand.title}」を消しました`)
    }}>消す</button>
  )
}

/** 買う物・期限のある用事を足す。どちらの人からでも入れられる */
function AddErrand({ onAdded }: { onAdded: () => Promise<void> }) {
  const toast = useToast()
  const empty = { title: '', url: '', dueOn: '', note: '' }
  const [kind, setKind] = useState<Errand['kind']>('BUY')
  const [form, setForm] = useState(empty)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const set = (patch: Partial<typeof empty>) => setForm({ ...form, ...patch })

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      await api.createErrand({ kind, title: form.title, url: form.url || null, dueOn: form.dueOn || null, note: form.note || null })
      toast('success', `「${form.title.trim()}」を足しました`)
      setForm(empty)
      await onAdded()
    } catch (err) {
      setError(errorText(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="card form-stack" onSubmit={submit}>
      <div className="card-head"><h2>買う物・期限のある用事を足す</h2></div>
      <div className="segmented">
        <button type="button" className={kind === 'BUY' ? 'active' : ''} aria-pressed={kind === 'BUY'} onClick={() => setKind('BUY')}>買う物</button>
        <button type="button" className={kind === 'DEADLINE' ? 'active' : ''} aria-pressed={kind === 'DEADLINE'} onClick={() => setKind('DEADLINE')}>期限のある用事</button>
      </div>
      <div className="form-grid">
        <label><span>{kind === 'BUY' ? '買う物' : '用事'}</span>
          <input value={form.title} maxLength={100} required placeholder={kind === 'BUY' ? '例: プリンターのインク' : '例: ドメインの更新'} onChange={(e) => set({ title: e.target.value })} />
        </label>
        <label><span>{kind === 'BUY' ? 'いつまでに（なくても可）' : '期限'}</span>
          <input type="date" value={form.dueOn} required={kind === 'DEADLINE'} onChange={(e) => set({ dueOn: e.target.value })} />
        </label>
        <label><span>リンク（なくても可）</span>
          <input type="url" value={form.url} placeholder="https://" onChange={(e) => set({ url: e.target.value })} />
        </label>
        <label><span>メモ（なくても可）</span>
          <input value={form.note} maxLength={500} placeholder={kind === 'BUY' ? '例: 型番、個数' : ''} onChange={(e) => set({ note: e.target.value })} />
        </label>
      </div>
      {error && <div className="field-error" role="alert">{error}</div>}
      <div><button type="submit" className="secondary" disabled={busy}><Icon name="plus" size={18} />足す</button></div>
    </form>
  )
}

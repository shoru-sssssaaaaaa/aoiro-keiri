import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type InboxItem, type TaxCategory } from '../api'
import AmountInput from '../components/AmountInput'
import CameraCapture from '../components/CameraCapture'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { PageGuide, Term } from '../components/Term'
import { useToast } from '../components/Toast'
import { cameraSupported } from '../camera'
import { LAST_PAYMENT_KEY, lastPayment, PAYMENTS } from '../payments'
import { canInstall, install, isIos, isStandalone, onInstallChange, takeSharedFiles } from '../pwa'
import { sendToInbox } from '../receiptUpload'
import EntryPicker from '../components/EntryPicker'
import EquipmentIssueField from '../components/EquipmentIssueField'
import { issuedNote } from '../equipment'
import { draftEntry, draftFrom, draftProblem, type Draft } from '../inboxDraft'

const POLL_MS = 2500

interface Upload {
  key: number
  file: File
  state: 'waiting' | 'sending' | 'error'
  message?: string
}

const working = (i: InboxItem) => i.status === 'PENDING' || i.status === 'ANALYZING'
const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : err instanceof Error ? err.message : String(err))

/**
 * 撮るだけ受信箱。レシートを撮る・選ぶ・共有すると、すぐ証憑として保存され、AI が裏で読み取る。
 * 読み取った内容を確かめて「OK」を押すと仕訳になる。
 */
export default function Inbox() {
  const toast = useToast()
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const [items, setItems] = useState<InboxItem[]>()
  const [accounts, setAccounts] = useState<Account[]>([])
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [aiEnabled, setAiEnabled] = useState<boolean>()
  const [drafts, setDrafts] = useState<Record<number, Draft>>({})
  const [uploads, setUploads] = useState<Upload[]>([])
  const [busy, setBusy] = useState<Set<number>>(new Set())
  const [bulkBusy, setBulkBusy] = useState(false)
  const [cameraOpen, setCameraOpen] = useState(false)
  const [linking, setLinking] = useState<InboxItem>()
  const [error, setError] = useState('')
  const [installable, setInstallable] = useState(canInstall())
  const uploadKey = useRef(0)
  const queue = useRef<Promise<void>>(Promise.resolve())

  const expenseAccounts = useMemo(() => accounts.filter((a) => a.active && a.category === 'EXPENSE' && a.code !== '511'), [accounts])

  const load = useCallback(() => api.inbox().then((list) => { setItems(list); setError('') }).catch((e) => setError(errorText(e))), [])

  useEffect(() => {
    Promise.all([api.accounts(), api.taxCategories()])
      .then(([a, t]) => { setAccounts(a); setTaxes(t) })
      .catch((e) => setError(errorText(e)))
    api.aiStatus().then((s) => setAiEnabled(s.enabled)).catch(() => setAiEnabled(false))
    void load()
  }, [load])

  useEffect(() => onInstallChange(() => setInstallable(canInstall())), [])

  // 読み取り中のものがある間は、結果が出たか数秒ごとに見る
  const anyWorking = items?.some(working) ?? false
  useEffect(() => {
    if (!anyWorking) return
    const t = setInterval(() => void load(), POLL_MS)
    return () => clearInterval(t)
  }, [anyWorking, load])

  // 入力内容: 直したものは drafts に持ち、まだ触っていないものは AI の読み取り結果から作る
  const draftOf = (it: InboxItem): Draft | undefined => {
    if (working(it) || accounts.length === 0) return undefined
    return drafts[it.id] ?? draftFrom(it, expenseAccounts, taxes, lastPayment(), today())
  }

  // ---- 送信（撮影・写真選択・共有） ----
  const send = useCallback(async (u: Upload) => {
    setUploads((list) => list.map((x) => (x.key === u.key ? { ...x, state: 'sending', message: undefined } : x)))
    try {
      const item = await sendToInbox(u.file)
      setUploads((list) => list.filter((x) => x.key !== u.key))
      setItems((list) => (list ? [...list.filter((x) => x.id !== item.id), item] : [item]))
    } catch (err) {
      setUploads((list) => list.map((x) => (x.key === u.key ? { ...x, state: 'error', message: errorText(err) } : x)))
    }
  }, [])

  const enqueue = useCallback((files: File[]) => {
    const added = files.map((file) => ({ key: ++uploadKey.current, file, state: 'waiting' as const }))
    if (added.length === 0) return
    setUploads((list) => [...list, ...added])
    // 1枚ずつ順に送る（スマホの回線でも詰まらないように）
    for (const u of added) queue.current = queue.current.then(() => send(u))
  }, [send])

  const retryUpload = (u: Upload) => { queue.current = queue.current.then(() => send(u)) }
  const dropUpload = (u: Upload) => setUploads((list) => list.filter((x) => x.key !== u.key))

  // 送信中に画面を閉じようとしたら確かめる
  const sending = uploads.some((u) => u.state !== 'error')
  useEffect(() => {
    if (!sending) return
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [sending])

  // スマホの「共有」から届いた写真（sw.js が一時保存したもの）を受け取る
  const shared = params.get('shared')
  useEffect(() => {
    if (shared === null) return
    let cancelled = false
    void takeSharedFiles().then((files) => {
      if (cancelled) return
      if (files.length > 0) enqueue(files)
      else if (shared !== '0') toast('error', '共有された写真を受け取れませんでした。もう一度共有するか、「写真を選ぶ」から選んでください')
      navigate('/inbox', { replace: true })
    })
    return () => { cancelled = true }
  }, [shared, enqueue, navigate, toast])

  // ---- 確認して登録 ----
  const setDraft = (it: InboxItem, patch: Partial<Draft>) => {
    const base = draftOf(it)
    if (base) setDrafts((d) => ({ ...d, [it.id]: { ...(d[it.id] ?? base), ...patch } }))
  }
  const mark = (id: number, on: boolean) => setBusy((s) => { const n = new Set(s); if (on) n.add(id); else n.delete(id); return n })
  const remove = (id: number) => setItems((list) => list?.filter((x) => x.id !== id))

  const post = async (item: InboxItem) => {
    const d = draftOf(item)
    const problem = d ? draftProblem(d) : '読み込み中です'
    const entry = d && draftEntry(d, accounts)
    if (problem || !entry) { toast('error', problem ?? '支払方法を選んでください'); return }
    mark(item.id, true)
    try {
      const res = await api.inboxPost(item.id, entry)
      localStorage.setItem(LAST_PAYMENT_KEY, d.paymentCode)
      remove(item.id)
      const issued = d.issue ? await issuedNote(res.entry.id) : ''
      const name = d.description.trim() || accounts.find((a) => a.id === d.accountId)?.name || ''
      toast('success', `${name} ${yen(Number(d.amount))} を登録しました${issued}`, {
        label: '取り消す',
        run: () => api.inboxUndo(item.id, res.entry.version)
          .then(() => { toast('info', '登録を取り消して受信箱に戻しました（削除の履歴は残ります）'); return load() })
          .catch((err) => toast('error', errorText(err))),
      })
    } catch (err) {
      toast('error', errorText(err))
      void load()
    } finally {
      mark(item.id, false)
    }
  }

  const dismiss = async (item: InboxItem) => {
    mark(item.id, true)
    try {
      await api.inboxDismiss(item.id)
      remove(item.id)
      toast('info', '経費にしないことにしました（写真は「証憑」に残ります）')
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      mark(item.id, false)
    }
  }

  const deleteItem = async (item: InboxItem) => {
    mark(item.id, true)
    try {
      await api.deleteReceipt(item.receiptId)
      remove(item.id)
      toast('success', 'レシートを削除しました', {
        label: '元に戻す',
        run: () => api.restoreReceipt(item.receiptId).then(() => { toast('info', '受信箱に戻しました'); return load() }).catch((err) => toast('error', errorText(err))),
      })
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      mark(item.id, false)
    }
  }

  // もう登録してある取引に、このレシートをひも付ける（仕訳は増やさない）
  const linkTo = async (item: InboxItem, entryId: number, label: string) => {
    setLinking(undefined)
    mark(item.id, true)
    try {
      await api.attachReceipt(item.receiptId, entryId)
      remove(item.id)
      toast('success', `「${label}」にひも付けました`, {
        label: '取り消す',
        run: () => api.detachReceipt(item.receiptId, entryId)
          .then(() => { toast('info', 'ひも付けを外して受信箱に戻しました'); return load() })
          .catch((err) => toast('error', errorText(err))),
      })
    } catch (err) {
      toast('error', errorText(err))
      void load()
    } finally {
      mark(item.id, false)
    }
  }

  const retry = async (item: InboxItem) => {
    mark(item.id, true)
    try {
      const next = await api.inboxRetry(item.id)
      setDrafts((d) => { const n = { ...d }; delete n[item.id]; return n })
      setItems((list) => list?.map((x) => (x.id === item.id ? next : x)))
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      mark(item.id, false)
    }
  }

  const reviewable = (items ?? []).filter((i) => !working(i))
  const postable = reviewable.filter((i) => { const d = draftOf(i); return d && !draftProblem(d) && !busy.has(i.id) })

  const postAll = async () => {
    setBulkBusy(true)
    let ok = 0
    let total = 0
    let issued = 0
    const failed: string[] = []
    for (const item of postable) {
      const d = draftOf(item)
      const entry = d && draftEntry(d, accounts)
      if (!d || !entry) continue
      mark(item.id, true)
      try {
        await api.inboxPost(item.id, entry)
        localStorage.setItem(LAST_PAYMENT_KEY, d.paymentCode)
        remove(item.id)
        ok++
        total += Number(d.amount)
        issued += entry.equipment?.quantity ?? 0
      } catch (err) {
        failed.push(errorText(err))
      } finally {
        mark(item.id, false)
      }
    }
    setBulkBusy(false)
    if (ok > 0) toast('success', `${ok}件（合計 ${yen(total)}）を登録しました。取り消すときは仕訳帳から削除してください${issued > 0 ? `。資産管理番号を${issued}個付けました（「備品管理」で確かめて、テープに書いて貼ってください）` : ''}`)
    if (failed.length > 0) toast('error', `${failed.length}件は登録できませんでした: ${failed[0]}`)
  }

  const ios = isIos()
  const standalone = isStandalone()

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>受信箱</h2>
          <p>レシートは撮って送るだけ。AIが読み取った内容を確かめて「OK」で帳簿に登録します</p>
        </div>
        <Link className="button secondary" to="/new"><Icon name="plus" size={18} />手で登録</Link>
      </div>

      <PageGuide id="inbox" title="撮るだけ受信箱のつかい方">
        <p>①レシートを撮る（何枚でも続けて撮れます）→ ②AIが品名・金額・日付・<Term name="勘定科目">科目</Term>を読み取る → ③内容を確かめて「OK」。読み取りはサーバーで進むので、撮ったら画面を閉じても大丈夫です。</p>
        <p>撮るだけ撮って、登録はあとでも大丈夫です。<Link to="/new">取引登録</Link>の「アップロード済みの証憑から選ぶ」や、仕訳の画面からひも付けられます。</p>
        <p>写真は届いた時点で<Term name="証憑" />として保存されます。私用の買い物などは「経費にしない」を押してください（写真は「証憑」に残ります）。まちがえて送ったものは「削除」で消せます。</p>
      </PageGuide>

      <div className="card inbox-capture">
        <div className="inbox-capture-buttons">
          {cameraSupported() ? (
            <button type="button" className="big" onClick={() => setCameraOpen(true)}><Icon name="camera" size={22} />続けて撮影</button>
          ) : (
            <label className="button big">
              <Icon name="camera" size={22} />撮影する
              <input type="file" accept="image/*" capture="environment" hidden onChange={(e) => { enqueue([...(e.target.files ?? [])]); e.target.value = '' }} />
            </label>
          )}
          <label className="button secondary big">
            <Icon name="images" size={22} />写真・PDFを選ぶ（複数可）
            <input type="file" accept="image/*,application/pdf" multiple hidden onChange={(e) => { enqueue([...(e.target.files ?? [])]); e.target.value = '' }} />
          </label>
        </div>
        {aiEnabled === false && (
          <p className="hint" style={{ marginBottom: 0 }}>AI読み取りは使えない設定です（ANTHROPIC_API_KEY が未設定）。写真は保存されるので、内容を手で入れて「OK」を押してください。</p>
        )}
        {!standalone && (installable ? (
          <div className="inbox-install">
            <Icon name="sparkle" size={18} />
            <span>ホーム画面に追加すると、アプリのように開けて、写真アプリの「共有」からそのまま送れます。</span>
            <button type="button" className="chip" onClick={() => void install()}>ホーム画面に追加</button>
          </div>
        ) : ios ? (
          <p className="hint" style={{ marginBottom: 0 }}>iPhone は Safari の共有ボタン →「ホーム画面に追加」でアプリのように開けます（iPhone は写真アプリの「共有」から送る仕組みに未対応のため、ここで撮影・選択してください）。</p>
        ) : null)}
      </div>

      {cameraOpen && <CameraCapture continuous onCapture={(f) => enqueue([f])} onClose={() => setCameraOpen(false)} />}

      {linking && (
        <EntryPicker
          hint={{ amount: linking.suggestion?.totalAmount, date: linking.suggestion?.transactionDate, partner: linking.suggestion?.partner }}
          onPick={(e, label) => void linkTo(linking, e.id, label)}
          onClose={() => setLinking(undefined)}
        />
      )}

      {uploads.length > 0 && (
        <div className="card inbox-uploads" role="status">
          {uploads.map((u) => (
            <div key={u.key} className={`inbox-upload ${u.state}`}>
              {u.state === 'error' ? <Icon name="alert" size={18} /> : <span className="spinner" aria-hidden="true" />}
              <span className="name">{u.file.name}</span>
              {u.state === 'error' ? (
                <>
                  <span className="field-error">{u.message}</span>
                  <button type="button" className="chip" onClick={() => retryUpload(u)}>再送信</button>
                  <button type="button" className="chip" onClick={() => dropUpload(u)}>外す</button>
                </>
              ) : <span className="hint" style={{ margin: 0 }}>{u.state === 'sending' ? '送信中…' : '順番待ち'}</span>}
            </div>
          ))}
        </div>
      )}

      {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}

      {postable.length > 1 && (
        <div className="inbox-bulk">
          <span>{postable.length}件 確認できます</span>
          <button type="button" disabled={bulkBusy} onClick={() => void postAll()}><Icon name="check" size={18} />{bulkBusy ? '登録中…' : `${postable.length}件をまとめてOK`}</button>
        </div>
      )}

      {items && items.length === 0 && uploads.length === 0 ? (
        <div className="card">
          <EmptyState icon="inbox" title="受信箱は空です">
            レシートを撮ると、ここに届きます。AIが読み取ったら「OK」を押すだけで登録できます。
          </EmptyState>
        </div>
      ) : (
        <div className="inbox-list">
          {items?.map((item) => (
            <InboxCard
              key={item.id}
              item={item}
              draft={draftOf(item)}
              accounts={expenseAccounts}
              taxes={taxes}
              busy={busy.has(item.id) || bulkBusy}
              aiEnabled={aiEnabled === true}
              onChange={(patch) => setDraft(item, patch)}
              onPost={() => void post(item)}
              onDismiss={() => void dismiss(item)}
              onDelete={() => void deleteItem(item)}
              onLink={() => setLinking(item)}
              onRetry={() => void retry(item)}
            />
          ))}
        </div>
      )}
    </section>
  )
}

function InboxCard({ item, draft, accounts, taxes, busy, aiEnabled, onChange, onPost, onDismiss, onDelete, onLink, onRetry }: {
  item: InboxItem
  draft?: Draft
  accounts: Account[]
  taxes: TaxCategory[]
  busy: boolean
  aiEnabled: boolean
  onChange: (patch: Partial<Draft>) => void
  onPost: () => void
  onDismiss: () => void
  onDelete: () => void
  onLink: () => void
  onRetry: () => void
}) {
  const url = api.receiptFileUrl(item.receiptId)
  const thumb = (
    <a className="inbox-thumb" href={url} target="_blank" rel="noreferrer" aria-label="写真を大きく見る">
      {item.contentType.startsWith('image/') && item.contentType !== 'image/heic' && item.contentType !== 'image/heif'
        ? <img src={url} alt="レシート" loading="lazy" />
        : <div className="pdf"><Icon name="doc" size={28} /><small>{item.originalFilename}</small></div>}
    </a>
  )

  if (working(item) || !draft) {
    return (
      <div className="card inbox-card working">
        {thumb}
        <div className="inbox-body">
          <div className="ai-banner loading" role="status"><span className="spinner" aria-hidden="true" />AIが読み取っています…（画面を閉じても続きます）</div>
          <div className="inbox-actions">
            <button type="button" className="link receipt-delete" disabled={busy} onClick={onDelete}><Icon name="trash" size={14} />削除</button><button type="button" className="secondary" disabled={busy} onClick={onDismiss}>経費にしない</button>
          </div>
        </div>
      </div>
    )
  }

  const sg = item.suggestion
  const problem = draftProblem(draft)
  const amount = Number(draft.amount)
  const id = `inbox-${item.id}`
  return (
    <div className="card inbox-card">
      {thumb}
      <div className="inbox-body">
        {item.status === 'FAILED' ? (
          <div className="ai-banner error">
            <Icon name="alert" size={18} />
            <div>{item.error ?? '読み取れませんでした'}。内容を入れて「OK」を押せば登録できます。</div>
            {aiEnabled && <button type="button" className="chip" disabled={busy} onClick={onRetry}>もう一度読み取る</button>}
          </div>
        ) : sg ? (
          <div className="ai-banner">
            <Icon name="sparkle" size={18} />
            <div>
              <strong>AIが読み取りました。</strong>違っていたら直してから「OK」を押してください。
              {sg.notes.map((n) => <div key={n} className="hint" style={{ margin: '0.2rem 0 0' }}>{n}</div>)}
            </div>
          </div>
        ) : null}

        <div className="inbox-fields">
          <label className="wide">
            <span>品名</span>
            <input value={draft.description} maxLength={200} placeholder="例: コピー用紙" onChange={(e) => onChange({ description: e.target.value })} />
          </label>
          <div>
            <div className="field-label"><span>金額（税込）</span></div>
            <AmountInput value={draft.amount} onChange={(v) => onChange({ amount: v })} />
          </div>
          <label>
            <span>日付</span>
            <input type="date" value={draft.date} onChange={(e) => onChange({ date: e.target.value })} />
          </label>
          <label>
            <span><Term name="勘定科目">科目</Term></span>
            <select value={draft.accountId ?? ''} onChange={(e) => {
              const a = accounts.find((x) => x.id === Number(e.target.value))
              onChange({ accountId: a?.id, taxCode: a?.defaultTaxCode ?? 'OUT' })
            }}>
              {accounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
          <label>
            <span><Term name="取引先" /></span>
            <input value={draft.partner} placeholder="例: 文具のミナト" onChange={(e) => onChange({ partner: e.target.value })} />
          </label>
          <div className="wide">
            <div className="field-label"><span>支払方法</span></div>
            <div className="segmented">
              {PAYMENTS.map((p) => (
                <button key={p.code} type="button" className={draft.paymentCode === p.code ? 'active' : ''} onClick={() => onChange({ paymentCode: p.code })}>{p.label}</button>
              ))}
            </div>
          </div>
          <div className="wide"><EquipmentIssueField value={draft.issue} onChange={(issue) => onChange({ issue })} showNumber={false} /></div>
          <details className="more wide" open={!!draft.invoiceNo || draft.taxCode === 'PURCH8' || undefined}>
            <summary>登録番号・税区分</summary>
            <div className="inbox-fields">
              <label htmlFor={`${id}-inv`}>
                <span><Term name="登録番号" /></span>
                <input id={`${id}-inv`} value={draft.invoiceNo} placeholder="T1234567890123" onChange={(e) => onChange({ invoiceNo: e.target.value.normalize('NFKC').toUpperCase() })} />
              </label>
              <label>
                <span><Term name="税区分" /></span>
                <select value={draft.taxCode} onChange={(e) => onChange({ taxCode: e.target.value })}>
                  {taxes.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
                </select>
              </label>
            </div>
          </details>
        </div>

        <div className="inbox-actions">
          <button type="button" className="link receipt-delete" disabled={busy} onClick={onDelete}><Icon name="trash" size={14} />削除</button><button type="button" className="secondary" disabled={busy} onClick={onDismiss}>経費にしない</button>
          <button type="button" className="secondary" disabled={busy} onClick={onLink}><Icon name="clip" size={18} />登録済みの取引にひも付け</button>
          <button type="button" disabled={busy || !!problem} title={problem ?? undefined} onClick={onPost}>
            <Icon name="check" size={18} />{busy ? '登録中…' : amount > 0 ? `OK ${yen(amount)} を登録` : 'OK で登録'}
          </button>
        </div>
        {problem && <p className="field-error" style={{ textAlign: 'right', margin: '0.3rem 0 0' }}>{problem}</p>}
      </div>
    </div>
  )
}

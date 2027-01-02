import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type HistoryItem, type JournalEntry, type Receipt, type Side, type TaxCategory } from '../api'
import { Term } from '../components/Term'
import Icon from '../components/Icon'
import ReceiptPicker, { ReceiptThumb } from '../components/ReceiptPicker'
import { useToast } from '../components/Toast'
import EquipmentIssueField from '../components/EquipmentIssueField'
import EntryEquipment from '../components/EntryEquipment'
import { issuedNote, issueProblem, toIssue, type IssueDraft } from '../equipment'
import { checkReceiptFile, RECEIPT_ACCEPT } from '../receiptUpload'
import type { PickedReceipt } from '../receiptPick'

interface LineState {
  side: Side
  accountId: number | ''
  amount: string
  taxCode: string
  memo: string
}

const OPERATION_LABEL: Record<HistoryItem['operation'], string> = { CREATE: '作成', UPDATE: '訂正', DELETE: '削除' }

const emptyLine = (side: Side): LineState => ({ side, accountId: '', amount: '', taxCode: 'OUT', memo: '' })

/** 複数行の仕訳の新規作成・訂正。訂正の履歴も表示する */
export default function JournalEditor() {
  const { id } = useParams()
  const entryId = id ? Number(id) : undefined
  const navigate = useNavigate()
  const toast = useToast()
  // 仕訳帳から来たときは、見ていたタブに戻す
  const from = (useLocation().state as { from?: string } | null)?.from ?? '?tab=all'
  const [accounts, setAccounts] = useState<Account[]>([])
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [entry, setEntry] = useState<JournalEntry>()
  const [history, setHistory] = useState<HistoryItem[]>([])
  const [date, setDate] = useState(today())
  const [partner, setPartner] = useState('')
  const [invoiceNo, setInvoiceNo] = useState('')
  const [description, setDescription] = useState('')
  const [lines, setLines] = useState<LineState[]>([emptyLine('D'), emptyLine('C')])
  const [message, setMessage] = useState('')
  const [saving, setSaving] = useState(false)
  const [pickerOpen, setPickerOpen] = useState(false)
  const [receipts, setReceipts] = useState<{ id: number; info?: Receipt }[]>([])
  const [attaching, setAttaching] = useState(false)
  const [issue, setIssue] = useState<IssueDraft>()

  // PDF か写真かで表示を変えるため、証憑の情報も読む
  const receiptKey = entry?.receiptIds.join(',') ?? ''
  useEffect(() => {
    let cancelled = false
    const ids = receiptKey === '' ? [] : receiptKey.split(',').map(Number)
    // 情報を読めなかった証憑も、ファイルへのリンクは出す
    void Promise.all(ids.map(async (rid) => ({ id: rid, info: await api.getReceipt(rid).catch(() => undefined) })))
      .then((list) => { if (!cancelled) setReceipts(list) })
    return () => { cancelled = true }
  }, [receiptKey])

  useEffect(() => {
    let cancelled = false
    Promise.all([api.accounts(), api.taxCategories(), entryId ? api.getEntry(entryId) : Promise.resolve(undefined), entryId ? api.entryHistory(entryId) : Promise.resolve([])])
      .then(([a, t, e, h]) => {
        if (cancelled) return
        setAccounts(a)
        setTaxes(t)
        setHistory(h)
        if (e) {
          setEntry(e)
          setDate(e.entryDate)
          setPartner(e.partner ?? '')
          setInvoiceNo(e.partnerInvoiceNo ?? '')
          setDescription(e.description)
          setLines(e.lines.map((l) => ({ side: l.side, accountId: l.accountId, amount: String(l.amount), taxCode: l.taxCode, memo: l.memo ?? '' })))
        }
      })
      .catch((err) => !cancelled && setMessage(err.message))
    return () => { cancelled = true }
  }, [entryId])

  const totals = useMemo(() => {
    const sum = (side: Side) => lines.filter((l) => l.side === side).reduce((s, l) => s + (Number(l.amount) || 0), 0)
    return { debit: sum('D'), credit: sum('C') }
  }, [lines])

  const setLine = (i: number, patch: Partial<LineState>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)))

  const onAccount = (i: number, accountId: number) => {
    const account = accounts.find((a) => a.id === accountId)
    setLine(i, { accountId, taxCode: account?.defaultTaxCode ?? 'OUT' })
  }

  const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : err instanceof Error ? err.message : String(err))

  // 証憑だけを読み直す（入力途中の訂正はそのまま残す）
  const changeReceipts = async (target: JournalEntry, done: string, run: () => Promise<unknown>) => {
    setAttaching(true)
    try {
      await run()
      if (done) toast('success', done)
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      await api.getEntry(target.id).then(
        (e) => setEntry((cur) => (cur?.id === e.id ? { ...cur, receiptIds: e.receiptIds } : cur)),
        (err) => toast('error', errorText(err)),
      )
      setAttaching(false)
    }
  }

  const uploadFiles = (target: JournalEntry, files: File[]) => {
    if (files.length === 0) return
    void changeReceipts(target, '', async () => {
      const amount = target.lines.filter((l) => l.side === 'D').reduce((s, l) => s + l.amount, 0)
      const failed: string[] = []
      for (const f of files) {
        try {
          await api.uploadReceipt(checkReceiptFile(f), { entryId: target.id, transactionDate: target.entryDate, amount, partner: target.partner ?? undefined })
        } catch (err) {
          failed.push(`${f.name}: ${errorText(err)}`)
        }
      }
      if (failed.length > 0) toast('error', `${failed.length}件はアップロードできませんでした\n${failed.join('\n')}`)
      if (files.length > failed.length) toast('success', `${files.length - failed.length}件の証憑をひも付けました`)
    })
  }

  const detach = (target: JournalEntry, r: { id: number }) => {
    if (!window.confirm('この証憑のひも付けを外しますか？\nファイルは消えず「ひも付け待ち」に戻ります。')) return
    void changeReceipts(target, 'ひも付けを外しました（証憑の「ひも付け待ち」に戻りました）', () => api.detachReceipt(r.id, target.id))
  }

  const removeReceipt = (target: JournalEntry, r: { id: number }) => {
    if (!window.confirm('この証憑を削除しますか？\nこの仕訳は残ります。証憑は「証憑」の画面の「削除済み」から元に戻せます。')) return
    void changeReceipts(target, '証憑を削除しました（「証憑」の「削除済み」から元に戻せます）', () => api.deleteReceipt(r.id))
  }

  // 番号を付けるのは物を買った仕訳だけ（売上や口座間の振替には出さない）
  const isPurchase = (target: JournalEntry) => target.lines.some((l) => {
    const a = accounts.find((x) => x.id === l.accountId)
    return l.side === 'D' && (a?.category === 'EXPENSE' || a?.code === '110' || a?.code === '111')
  })

  const readOnly = entry?.deleted || (entry && entry.kind !== 'NORMAL')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (lines.some((l) => l.accountId === '' || !Number.isInteger(Number(l.amount)) || Number(l.amount) <= 0)) {
      setMessage('すべての行に科目と1円以上の金額を入力してください')
      return
    }
    const problem = entry ? null : issueProblem(issue)
    if (problem) {
      setMessage(problem)
      return
    }
    const input = {
      entryDate: date,
      description,
      partner,
      partnerInvoiceNo: invoiceNo.trim() || undefined,
      lines: lines.map((l) => ({ side: l.side, accountId: Number(l.accountId), amount: Number(l.amount), taxCode: l.taxCode, memo: l.memo || undefined })),
    }
    setSaving(true)
    try {
      if (entry) await api.updateEntry(entry.id, entry.version, input)
      else {
        const created = await api.createEntry({ ...input, equipment: toIssue(issue) })
        if (issue) toast('success', `登録しました${await issuedNote(created.id)}`)
      }
      // 新しい仕訳は収入・支出のどちらとも限らないので「すべて」で見せる
      navigate(`/journal${entry ? from : '?tab=all'}`)
    } catch (err) {
      setMessage(err instanceof ApiError ? err.errors.join('\n') : String(err))
    } finally {
      setSaving(false)
    }
  }

  return (
    <section>
      <form className="card wide" onSubmit={submit}>
        <h2>{entry ? `仕訳の訂正（#${entry.id}）` : '仕訳の入力'}</h2>
        {!entry && <p className="hint">ふだんの取引は「取引登録」の方がかんたんです。ここは<Term name="借方" />・<Term name="貸方" />を自分で指定したいとき（複数の科目に分ける、振替など）に使います。左右の合計は同じ金額にしてください。</p>}
        {entry?.deleted && <p className="error">この仕訳は削除済みです。</p>}
        {entry && entry.kind !== 'NORMAL' && !entry.deleted && <p className="info">自動作成された仕訳（期首残高・家事按分・減価償却）は、各画面で作り直してください。</p>}
        <div className="search">
          <label><span><Term name="品名">品名・摘要</Term></span><input value={description} placeholder="例: コピー用紙 A4 500枚" maxLength={200} onChange={(e) => setDescription(e.target.value)} /></label>
          <label>日付<input type="date" value={date} onChange={(e) => setDate(e.target.value)} required /></label>
          <label><span><Term name="取引先" /></span><input value={partner} onChange={(e) => setPartner(e.target.value)} /></label>
          <label><span><Term name="登録番号" /></span><input value={invoiceNo} placeholder="T1234567890123" onChange={(e) => setInvoiceNo(e.target.value)} /></label>
        </div>
        <table>
          <thead><tr><th><Term name="借方">借</Term>/<Term name="貸方">貸</Term></th><th><Term name="勘定科目">科目</Term></th><th className="num">金額</th><th><Term name="税区分" /></th><th>メモ</th><th></th></tr></thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={i}>
                <td>
                  <select value={l.side} onChange={(e) => setLine(i, { side: e.target.value as Side })}>
                    <option value="D">借方</option>
                    <option value="C">貸方</option>
                  </select>
                </td>
                <td>
                  <select value={l.accountId} onChange={(e) => (e.target.value === '' ? setLine(i, { accountId: '' }) : onAccount(i, Number(e.target.value)))}>
                    <option value="">選択</option>
                    {accounts.filter((a) => a.active).map((a) => <option key={a.id} value={a.id}>{a.code} {a.name}</option>)}
                  </select>
                </td>
                <td className="num"><input className="amount" type="number" inputMode="numeric" value={l.amount} onChange={(e) => setLine(i, { amount: e.target.value })} /></td>
                <td>
                  <select value={l.taxCode} onChange={(e) => setLine(i, { taxCode: e.target.value })}>
                    {taxes.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
                  </select>
                </td>
                <td><input value={l.memo} onChange={(e) => setLine(i, { memo: e.target.value })} /></td>
                <td>{lines.length > 2 && <button type="button" className="link" onClick={() => setLines(lines.filter((_, j) => j !== i))}>削除</button>}</td>
              </tr>
            ))}
            <tr className="total">
              <td colSpan={2}>借方 {yen(totals.debit)} / 貸方 {yen(totals.credit)}</td>
              <td colSpan={4} className={totals.debit === totals.credit ? 'ok' : 'error'}>
                {totals.debit === totals.credit ? '貸借一致' : `差額 ${yen(Math.abs(totals.debit - totals.credit))}`}
              </td>
            </tr>
          </tbody>
        </table>
        {!entry && <EquipmentIssueField value={issue} onChange={setIssue} />}
        <div className="row">
          <button type="button" className="secondary" onClick={() => setLines([...lines, emptyLine('D')])}>借方行を追加</button>
          <button type="button" className="secondary" onClick={() => setLines([...lines, emptyLine('C')])}>貸方行を追加</button>
          <button type="submit" disabled={saving || !!readOnly}>{saving ? '保存中…' : entry ? '訂正を保存' : '登録'}</button>
          <Link to={`/journal${from}`}>戻る</Link>
        </div>
        {message && <p className="error">{message}</p>}
      </form>

      {entry && (entry.receiptIds.length > 0 || !entry.deleted) && (
        <div className="card">
          <div className="card-head">
            <h2><Term name="証憑" /></h2>
            {!entry.deleted && (
              <div className="row">
                <label className="button secondary">
                  <Icon name="upload" size={18} />{attaching ? '処理中…' : 'ファイルをアップロード'}
                  <input type="file" accept={RECEIPT_ACCEPT} multiple hidden disabled={attaching} onChange={(e) => { uploadFiles(entry, [...(e.target.files ?? [])]); e.target.value = '' }} />
                </label>
                <button type="button" className="secondary" disabled={attaching} onClick={() => setPickerOpen(true)}><Icon name="images" size={18} />アップロード済みから選ぶ</button>
              </div>
            )}
          </div>
          {entry.receiptIds.length === 0 && <p className="hint">まだ証憑がありません。PDF や写真をここでアップロードするか、先に送っておいたものから選んでひも付けられます。</p>}
          <div className="grid">
            {receipts.map((r) => (
              <div key={r.id} className="receipt">
                <a href={api.receiptFileUrl(r.id)} target="_blank" rel="noreferrer" aria-label={`${r.info?.originalFilename ?? '証憑'} を開く`}>
                  {r.info ? <ReceiptThumb receipt={r.info} /> : <div className="pdf"><Icon name="doc" size={28} /><small>証憑を開く</small></div>}
                </a>
                {!entry.deleted && <div className="meta"><button type="button" className="link" disabled={attaching} onClick={() => detach(entry, r)}>ひも付けを外す</button><button type="button" className="link receipt-delete" disabled={attaching} onClick={() => removeReceipt(entry, r)}><Icon name="trash" size={14} />削除</button></div>}
              </div>
            ))}
          </div>
        </div>
      )}
      {entry && entry.kind === 'NORMAL' && <EntryEquipment key={entry.id} entry={entry} canIssue={!entry.deleted && isPurchase(entry)} />}
      {pickerOpen && entry && <ReceiptPicker onClose={() => setPickerOpen(false)} onPick={(p: PickedReceipt) => {
        setPickerOpen(false)
        void changeReceipts(entry, '証憑をひも付けました', () => api.attachReceipt(p.receipt.id, entry.id))
      }} />}

      {history.length > 0 && (
        <div className="card">
          <h2>訂正・削除の履歴</h2>
          <table>
            <thead><tr><th>版</th><th>操作</th><th>日時</th><th>内容</th></tr></thead>
            <tbody>
              {history.map((h) => {
                const snap = JSON.parse(h.snapshot) as JournalEntry
                return (
                  <tr key={h.version + h.operation}>
                    <td>{h.version}</td>
                    <td>{OPERATION_LABEL[h.operation]}</td>
                    <td>{new Date(h.changedAt).toLocaleString('ja-JP')}</td>
                    <td>{snap.entryDate} {snap.lines.map((l) => `${l.side === 'D' ? '借' : '貸'} ${l.accountName} ${yen(l.amount)}`).join('、')}</td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

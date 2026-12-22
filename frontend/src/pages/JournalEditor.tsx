import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type HistoryItem, type JournalEntry, type Side, type TaxCategory } from '../api'
import { Term } from '../components/Term'
import Icon from '../components/Icon'
import ReceiptPicker from '../components/ReceiptPicker'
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

  const readOnly = entry?.deleted || (entry && entry.kind !== 'NORMAL')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (lines.some((l) => l.accountId === '' || !Number.isInteger(Number(l.amount)) || Number(l.amount) <= 0)) {
      setMessage('すべての行に科目と1円以上の金額を入力してください')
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
      else await api.createEntry(input)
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
              <button type="button" className="secondary" onClick={() => setPickerOpen(true)}><Icon name="images" size={18} />アップロード済みの写真を添付</button>
            )}
          </div>
          {entry.receiptIds.length === 0 && <p className="hint">まだ証憑がありません。スマホから送っておいた写真を選んで添付できます。</p>}
          <div className="grid">
            {entry.receiptIds.map((rid) => (
              <a key={rid} className="receipt" href={api.receiptFileUrl(rid)} target="_blank" rel="noreferrer">
                <img src={api.receiptFileUrl(rid)} alt="証憑" loading="lazy" />
              </a>
            ))}
          </div>
        </div>
      )}
      {pickerOpen && entry && <ReceiptPicker onClose={() => setPickerOpen(false)} onPick={(p: PickedReceipt) => {
        setPickerOpen(false)
        api.attachReceipt(p.receipt.id, entry.id)
          .then(() => api.getEntry(entry.id))
          .then((e) => { setEntry(e); setMessage('') })
          .catch((err) => setMessage(err instanceof ApiError ? err.errors.join('\n') : String(err)))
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

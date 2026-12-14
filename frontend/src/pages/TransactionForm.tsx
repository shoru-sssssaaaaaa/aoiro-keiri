import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { api, ApiError, today, yen, type Account, type TaxCategory } from '../api'

type Kind = 'expense' | 'income'

const MAX_FILE_BYTES = 20 * 1024 * 1024

// 支払・入金に使う科目コード
const PAYMENT_CODES = ['101', '102', '290', '202', '103']

/** 経費・売上をかんたん入力して、そのままレシートを添付する画面 */
export default function TransactionForm() {
  const [accounts, setAccounts] = useState<Account[]>([])
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [kind, setKind] = useState<Kind>('expense')
  const [date, setDate] = useState(today())
  const [amount, setAmount] = useState('')
  const [accountId, setAccountId] = useState<number>()
  const [paymentId, setPaymentId] = useState<number>()
  const [taxCode, setTaxCode] = useState('')
  const [partner, setPartner] = useState('')
  const [invoiceNo, setInvoiceNo] = useState('')
  const [description, setDescription] = useState('')
  const [file, setFile] = useState<File | null>(null)
  const [message, setMessage] = useState<{ ok: boolean; text: string }>()
  const [saving, setSaving] = useState(false)
  // 仕訳は登録済みでレシートだけ失敗したとき、その仕訳に再送信する
  const [pendingReceipt, setPendingReceipt] = useState<{ entryId: number; date: string; amount: number; partner: string }>()
  const [fileInputKey, setFileInputKey] = useState(0)
  const [previewUrl, setPreviewUrl] = useState<string>()

  useEffect(() => {
    if (!file || !file.type.startsWith('image/')) {
      setPreviewUrl(undefined)
      return
    }
    const url = URL.createObjectURL(file)
    setPreviewUrl(url)
    return () => URL.revokeObjectURL(url)
  }, [file])

  useEffect(() => {
    Promise.all([api.accounts(), api.taxCategories()])
      .then(([a, t]) => {
        setAccounts(a)
        setTaxes(t)
      })
      .catch((e) => setMessage({ ok: false, text: e.message }))
  }, [])

  const targetAccounts = useMemo(
    () => accounts.filter((a) => a.active && a.category === (kind === 'expense' ? 'EXPENSE' : 'REVENUE')),
    [accounts, kind],
  )
  const paymentAccounts = useMemo(
    () => PAYMENT_CODES.map((c) => accounts.find((a) => a.code === c)).filter((a): a is Account => !!a),
    [accounts],
  )

  // 区分を切り替えたら科目・支払方法・税区分の初期値を入れ直す
  useEffect(() => {
    const first = targetAccounts[0]
    setAccountId(first?.id)
    setTaxCode(first?.defaultTaxCode ?? 'OUT')
    const defaultPayment = paymentAccounts.find((a) => a.code === (kind === 'expense' ? '290' : '102'))
    setPaymentId(defaultPayment?.id)
  }, [targetAccounts, paymentAccounts, kind])

  const onAccountChange = (id: number) => {
    setAccountId(id)
    setTaxCode(accounts.find((a) => a.id === id)?.defaultTaxCode ?? 'OUT')
  }

  const resetForm = () => {
    setAmount('')
    setPartner('')
    setInvoiceNo('')
    setDescription('')
    setFile(null)
    setFileInputKey((k) => k + 1)
    setPendingReceipt(undefined)
  }

  const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : String(err))

  const retryReceipt = async (e: FormEvent) => {
    e.preventDefault()
    if (!pendingReceipt || !file) return
    setSaving(true)
    try {
      await api.uploadReceipt(file, { ...pendingReceipt })
      setMessage({ ok: true, text: `レシートを添付しました（${pendingReceipt.date} ${yen(pendingReceipt.amount)}）` })
      resetForm()
    } catch (err) {
      setMessage({ ok: false, text: `レシートの送信に失敗しました。別のファイルを選んで再送信できます。\n${errorText(err)}` })
    } finally {
      setSaving(false)
    }
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (file && file.size > MAX_FILE_BYTES) {
      setMessage({ ok: false, text: 'ファイルが大きすぎます（20MBまで）' })
      return
    }
    const value = Number(amount)
    if (!accountId || !paymentId || !Number.isInteger(value) || value <= 0) {
      setMessage({ ok: false, text: '金額と科目を入力してください' })
      return
    }
    setSaving(true)
    setMessage(undefined)
    try {
      const lines =
        kind === 'expense'
          ? [
              { side: 'D' as const, accountId, amount: value, taxCode },
              { side: 'C' as const, accountId: paymentId, amount: value },
            ]
          : [
              { side: 'D' as const, accountId: paymentId, amount: value },
              { side: 'C' as const, accountId, amount: value, taxCode },
            ]
      const entry = await api.createEntry({
        entryDate: date,
        description,
        partner,
        partnerInvoiceNo: invoiceNo.trim() || undefined,
        lines,
      })
      if (file) {
        try {
          await api.uploadReceipt(file, { entryId: entry.id, transactionDate: date, amount: value, partner })
        } catch (err) {
          setPendingReceipt({ entryId: entry.id, date, amount: value, partner })
          setMessage({
            ok: false,
            text: `取引は登録しました（${date} ${yen(value)}）が、レシートの送信に失敗しました。ファイルを選び直して「レシートだけ再送信」を押してください。\n${errorText(err)}`,
          })
          return
        }
      }
      setMessage({ ok: true, text: `登録しました（${date} ${yen(value)}${file ? '、証憑あり' : ''}）` })
      resetForm()
    } catch (err) {
      setMessage({ ok: false, text: errorText(err) })
    } finally {
      setSaving(false)
    }
  }

  return (
    <form className="card" onSubmit={pendingReceipt ? retryReceipt : submit}>
      <div className="tabs">
        <button type="button" className={kind === 'expense' ? 'active' : ''} onClick={() => setKind('expense')}>経費</button>
        <button type="button" className={kind === 'income' ? 'active' : ''} onClick={() => setKind('income')}>売上・収入</button>
      </div>

      <label>
        レシート・請求書
        <input key={fileInputKey} type="file" accept="image/*,application/pdf" capture="environment"
          onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
      </label>
      {previewUrl && <img className="preview" src={previewUrl} alt="プレビュー" />}

      <label>日付<input type="date" value={date} onChange={(e) => setDate(e.target.value)} required /></label>
      <label>金額（税込）<input type="number" inputMode="numeric" min={1} value={amount} onChange={(e) => setAmount(e.target.value)} required /></label>
      <label>
        科目
        <select value={accountId ?? ''} onChange={(e) => onAccountChange(Number(e.target.value))}>
          {targetAccounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
        </select>
      </label>
      <label>
        {kind === 'expense' ? '支払方法' : '入金先'}
        <select value={paymentId ?? ''} onChange={(e) => setPaymentId(Number(e.target.value))}>
          {paymentAccounts.map((a) => (
            <option key={a.id} value={a.id}>{a.code === '290' ? '事業主借（個人のお金で支払）' : a.name}</option>
          ))}
        </select>
      </label>
      <label>
        税区分
        <select value={taxCode} onChange={(e) => setTaxCode(e.target.value)}>
          {taxes.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
        </select>
      </label>
      <label>取引先<input value={partner} onChange={(e) => setPartner(e.target.value)} /></label>
      <label>登録番号（インボイス）<input value={invoiceNo} placeholder="T1234567890123" onChange={(e) => setInvoiceNo(e.target.value)} /></label>
      <label>摘要<input value={description} onChange={(e) => setDescription(e.target.value)} /></label>

      {pendingReceipt ? (
        <div className="row">
          <button type="submit" disabled={saving || !file}>{saving ? '送信中…' : 'レシートだけ再送信'}</button>
          <button type="button" className="secondary" onClick={resetForm}>レシートなしで終える</button>
        </div>
      ) : (
        <button type="submit" disabled={saving}>{saving ? '登録中…' : '登録'}</button>
      )}
      {message && <p className={message.ok ? 'ok' : 'error'}>{message.text}</p>}
    </form>
  )
}

import { useEffect, useRef, useState, type FormEvent } from 'react'
import { api, ApiError, type InvoiceIssuer } from '../api'
import { Term } from './Term'
import { useToast } from './Toast'

/**
 * 請求書の発行元（会社の設定）。正式名称・住所・電話・登録番号・振込先は、ここで決めたものがすべての請求書に入る。
 * 変更できるのは会社管理者だけ。
 */
export default function InvoiceIssuerSettings({ editable }: { editable: boolean }) {
  const toast = useToast()
  const [saved, setSaved] = useState<InvoiceIssuer>()
  const [isSaved, setIsSaved] = useState(true)
  const [f, setF] = useState<InvoiceIssuer>()
  const [busy, setBusy] = useState(false)
  const ref = useRef<HTMLFormElement>(null)
  const loaded = f !== undefined

  // 請求書の画面の「会社の設定で変更」から来たら、この欄まで移動する
  useEffect(() => {
    if (loaded && window.location.hash === '#invoice-issuer') ref.current?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }, [loaded])

  useEffect(() => {
    api.invoiceIssuer().then((r) => { setSaved(r.issuer); setF(r.issuer); setIsSaved(r.saved) }).catch((e) => toast('error', e.message))
  }, [toast])

  if (!f) return null
  const set = (k: keyof InvoiceIssuer, v: string) => setF({ ...f, [k]: v })
  const changed = !isSaved || JSON.stringify(f) !== JSON.stringify(saved)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    try {
      const next = await api.saveInvoiceIssuer(f)
      setSaved(next.issuer)
      setF(next.issuer)
      setIsSaved(true)
      toast('success', '請求書の発行元を保存しました。これから作る請求書に入ります')
    } catch (err) {
      toast('error', err instanceof ApiError ? err.errors.join('\n') : String(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form id="invoice-issuer" ref={ref} className="card form-stack" onSubmit={submit}>
      <h2>請求書の発行元</h2>
      <p className="hint" style={{ margin: 0 }}>
        ここで決めた名前・住所・連絡先・登録番号・振込先が、請求書に自動で入ります（請求書の画面では入力しません）。変えると、これから PDF を作る請求書に反映されます。作成済みの PDF は変わりません。
        {!editable && ' 変更できるのは会社管理者です。'}
      </p>
      {!isSaved && (
        <div className="notice warn" style={{ margin: 0 }}>
          まだ保存されていないので、請求書の PDF は作れません。{editable ? '確定申告の申告者情報から下書きしました。請求書に載せてよい内容か確かめて「保存」を押してください。' : '会社管理者に設定を頼んでください。'}
        </div>
      )}
      <fieldset disabled={!editable} style={{ border: 0, padding: 0, margin: 0 }}>
        <div className="form-grid">
          <label><span>正式名称（氏名・屋号）</span><input value={f.name} onChange={(e) => set('name', e.target.value)} placeholder="青色 太郎" maxLength={200} /></label>
          <label><span><Term name="登録番号">適格請求書発行事業者の登録番号</Term></span><input value={f.registrationNo} onChange={(e) => set('registrationNo', e.target.value)} placeholder="T1234567890123" /></label>
          <label className="wide"><span>住所（改行で2行目に）</span><textarea rows={2} value={f.address} onChange={(e) => set('address', e.target.value)} maxLength={200} /></label>
          <label><span>電話</span><input value={f.phone} onChange={(e) => set('phone', e.target.value)} inputMode="tel" maxLength={200} /></label>
          <label><span>メール</span><input value={f.email} onChange={(e) => set('email', e.target.value)} inputMode="email" maxLength={200} /></label>
          <label><span>金融機関名</span><input value={f.bankName} onChange={(e) => set('bankName', e.target.value)} placeholder="〇〇銀行" maxLength={200} /></label>
          <label><span>支店名</span><input value={f.branchName} onChange={(e) => set('branchName', e.target.value)} placeholder="〇〇支店" maxLength={200} /></label>
          <label><span>預金種別</span>
            <select value={f.accountType} onChange={(e) => set('accountType', e.target.value)}>
              <option>普通</option><option>当座</option><option>貯蓄</option>
            </select>
          </label>
          <label><span>口座番号</span><input value={f.accountNumber} onChange={(e) => set('accountNumber', e.target.value)} inputMode="numeric" maxLength={200} /></label>
          <label><span>口座名義</span><input value={f.accountHolder} onChange={(e) => set('accountHolder', e.target.value)} maxLength={200} /></label>
          <label><span>振込手数料の負担</span>
            <select value={f.feeBearer} onChange={(e) => set('feeBearer', e.target.value)}>
              <option>振込側負担</option><option>当方負担</option><option value="">書かない</option>
            </select>
          </label>
        </div>
      </fieldset>
      {editable && <div><button type="submit" disabled={busy || !changed}>{busy ? '保存中…' : '保存'}</button></div>}
    </form>
  )
}

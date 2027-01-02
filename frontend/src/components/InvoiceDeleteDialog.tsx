import { useEffect, useState } from 'react'
import { api, yen, type Invoice } from '../api'
import { Term } from './Term'
import Icon from './Icon'
import { useToast } from './Toast'

const date = (s: string) => s.replaceAll('-', '/')
const errorText = (err: unknown) => (err instanceof Error ? err.message : String(err))

/** 請求書を PDF ごと削除する。売上に記帳してあれば、売上の仕訳も消すかを選ぶ。onChange は削除・元に戻したあとに呼ぶ */
export default function InvoiceDeleteDialog({ invoice, onChange, onClose }: { invoice: Invoice; onChange: (deleted: boolean) => void; onClose: () => void }) {
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const entry = invoice.entry && !invoice.entry.deleted ? invoice.entry : null
  const paid = invoice.paidEntry && !invoice.paidEntry.deleted ? invoice.paidEntry : null
  const entries = [entry, paid].filter((e) => e !== null)
  const entryLabel = entry && paid ? '売上・入金' : entry ? '売上' : '入金'

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose() }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const remove = async (withEntries: boolean) => {
    setBusy(true)
    try {
      await api.deleteInvoice(invoice.id, entries.map((e) => e.id), withEntries)
      if (withEntries) toast('success', `請求書 ${invoice.input.invoiceNo} と${entryLabel}の仕訳を削除しました`)
      else {
        toast('success', `請求書 ${invoice.input.invoiceNo} を削除しました`, {
          label: '元に戻す',
          run: () => { api.restoreInvoice(invoice.id).then(() => { toast('info', '請求書を元に戻しました'); onChange(false) }, (err) => toast('error', errorText(err))) },
        })
      }
      onClose()
      onChange(true)
    } catch (err) {
      toast('error', errorText(err))
      setBusy(false)
    }
  }

  return (
    <div className="modal-backdrop" onClick={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="invoice-delete-title">
        <div className="modal-head">
          <h3 id="invoice-delete-title">請求書 {invoice.input.invoiceNo} を削除しますか？</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>
        <p style={{ marginTop: 0 }}>{invoice.input.clientName} {invoice.input.clientHonorific} ・ {yen(invoice.totals.billed)}</p>
        {entries.length > 0 && (
          <div className="notice warn">
            <span>
              {entry
                ? <>この請求書は {date(entry.entryDate)} の売上 {yen(entry.amount)} に記帳済みです{paid && `（${date(paid.entryDate)} の入金 ${yen(paid.amount)} も記録済み）`}。</>
                : <>売上の仕訳は削除済みですが、{date(paid!.entryDate)} の入金 {yen(paid!.amount)} の仕訳が残っています。</>}
              請求そのものがまちがいなら、<Term name="仕訳">仕訳</Term>も一緒に削除してください。{entry && '残すと、売上として税金の計算に入ったままになります。'}
            </span>
          </div>
        )}
        <p className="hint">{invoice.receiptCount > 0 && '作った PDF も「証憑」から消えます。'}削除したものは「削除済み」に残り、元に戻せます。{entries.length > 0 && '仕訳は元に戻せないので、必要になったら記帳し直します。'}</p>
        <div className="delete-actions">
          {entries.length > 0 ? (
            <>
              <button type="button" disabled={busy} onClick={() => void remove(true)}>請求書と{entryLabel}の仕訳を削除</button>
              <button type="button" className="secondary" disabled={busy} onClick={() => void remove(false)}>請求書だけ削除（{entryLabel}は残す）</button>
            </>
          ) : <button type="button" disabled={busy} onClick={() => void remove(false)}><Icon name="trash" size={18} />削除する</button>}
          <button type="button" className="secondary" disabled={busy} onClick={onClose}>やめる</button>
        </div>
      </div>
    </div>
  )
}

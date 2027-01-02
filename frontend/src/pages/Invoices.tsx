import { useCallback, useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, yen, type Invoice } from '../api'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import InvoiceDeleteDialog from '../components/InvoiceDeleteDialog'
import { useToast } from '../components/Toast'

const date = (s: string) => s.replaceAll('-', '/')

/** 請求書のいまの状態（PDF・売上の記帳・入金） */
export function InvoiceBadges({ invoice }: { invoice: Invoice }) {
  const booked = invoice.entry && !invoice.entry.deleted
  const paid = invoice.paidEntry && !invoice.paidEntry.deleted
  return (
    <>
      {invoice.issued ? <span className="badge good">PDFあり</span> : <span className="badge warn">{invoice.receiptCount > 0 ? 'PDFの作り直しが必要' : 'PDF未作成'}</span>}
      {booked ? <span className="badge good">売上に記帳済み</span> : <span className="badge warn">売上に未記帳</span>}
      {paid || (booked && invoice.entry!.receivable === 0) ? <span className="badge good">入金済み</span> : booked && <span className="badge">入金待ち</span>}
    </>
  )
}

/** 請求書の一覧。作った PDF は証憑として保存され、売上の仕訳にひも付く */
export default function Invoices() {
  const toast = useToast()
  const [items, setItems] = useState<Invoice[]>()

  const [showDeleted, setShowDeleted] = useState(false)
  const [latest, setLatest] = useState<Invoice>()
  const [deleting, setDeleting] = useState<Invoice>()

  // 通知の「元に戻す」をあとから押しても、いま出しているほうの一覧を読み直す
  const shown = useRef(false)
  const load = useCallback(() => {
    const deleted = shown.current
    api.invoices(deleted).then((list) => {
      if (!deleted) setLatest(list[0])
      if (shown.current === deleted) setItems(list)
    }).catch((err) => toast('error', err.message))
  }, [toast])
  useEffect(load, [load])
  const toggleDeleted = () => {
    shown.current = !showDeleted
    setShowDeleted(!showDeleted)
    setItems(undefined)
    load()
  }

  const restore = (inv: Invoice) => {
    api.restoreInvoice(inv.id).then(() => { toast('success', `請求書 ${inv.input.invoiceNo} を元に戻しました`); load() }, (err) => toast('error', err.message))
  }

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>請求書</h2>
          <p>請求書を作って PDF にし、そのまま売上として記帳できます。作った PDF は証憑として保存され、売上の仕訳にひも付きます。</p>
        </div>
        <div className="row">
          {latest && <Link className="button secondary" to={`/invoices/new?from=${latest.id}`}><Icon name="clip" size={18} />前回をコピーして作成</Link>}
          <Link className="button" to="/invoices/new"><Icon name="plus" size={18} />新しい請求書</Link>
        </div>
      </div>

      <div className="row" style={{ marginBottom: '0.75rem' }}>
        <button type="button" className={`chip ${showDeleted ? 'active' : ''}`} aria-pressed={showDeleted} onClick={toggleDeleted}>削除済み</button>
      </div>

      {items && items.length === 0 ? (
        <div className="card">
          {showDeleted ? <EmptyState icon="doc" title="削除した請求書はありません" /> : (
            <EmptyState icon="doc" title="まだ請求書がありません">
              「新しい請求書」から作れます。請求元（あなたの名前・住所・登録番号）と振込先は、一度入れると次から自動で入ります。
            </EmptyState>
          )}
        </div>
      ) : items && (
        <div className="card invoice-list">
          {items.map((inv) => (
            <div key={inv.id} className="invoice-row">
              <Link to={`/invoices/${inv.id}`} className="invoice-main">
                <div className="title">{inv.input.clientName} {inv.input.clientHonorific}<span className="hint">{inv.input.title}</span></div>
                <div className="sub">
                  <span>{inv.input.invoiceNo}</span>
                  <span>発行 {date(inv.input.issueDate)}</span>
                  {inv.input.dueDate && <span>期日 {date(inv.input.dueDate)}</span>}
                </div>
                <div className="sub">{inv.deletedAt ? <span className="badge">{new Date(inv.deletedAt).toLocaleDateString('ja-JP')} に削除{inv.deletedBy && `（${inv.deletedBy}）`}</span> : <InvoiceBadges invoice={inv} />}</div>
              </Link>
              <div className="invoice-side">
                <strong className="num">{yen(inv.totals.billed)}</strong>
                {inv.receiptId && <a className="button secondary small" href={api.receiptFileUrl(inv.receiptId)} target="_blank" rel="noreferrer"><Icon name="doc" size={16} />PDF</a>}
                {inv.deletedAt
                  ? <button type="button" className="secondary small" onClick={() => restore(inv)}>元に戻す</button>
                  : <button type="button" className="link receipt-delete" aria-label={`請求書 ${inv.input.invoiceNo} を削除`} onClick={() => setDeleting(inv)}><Icon name="trash" size={14} />削除</button>}
              </div>
            </div>
          ))}
        </div>
      )}
      {deleting && <InvoiceDeleteDialog invoice={deleting} onChange={load} onClose={() => setDeleting(undefined)} />}
    </section>
  )
}

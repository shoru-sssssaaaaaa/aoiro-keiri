import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, yen, type Invoice } from '../api'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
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

  useEffect(() => {
    api.invoices().then(setItems).catch((err) => toast('error', err.message))
  }, [toast])

  const latest = items?.[0]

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

      {items && items.length === 0 ? (
        <div className="card">
          <EmptyState icon="doc" title="まだ請求書がありません">
            「新しい請求書」から作れます。請求元（あなたの名前・住所・登録番号）と振込先は、一度入れると次から自動で入ります。
          </EmptyState>
        </div>
      ) : (
        <div className="card invoice-list">
          {items?.map((inv) => (
            <div key={inv.id} className="invoice-row">
              <Link to={`/invoices/${inv.id}`} className="invoice-main">
                <div className="title">{inv.input.clientName} {inv.input.clientHonorific}<span className="hint">{inv.input.title}</span></div>
                <div className="sub">
                  <span>{inv.input.invoiceNo}</span>
                  <span>発行 {date(inv.input.issueDate)}</span>
                  {inv.input.dueDate && <span>期日 {date(inv.input.dueDate)}</span>}
                </div>
                <div className="sub"><InvoiceBadges invoice={inv} /></div>
              </Link>
              <div className="invoice-side">
                <strong className="num">{yen(inv.totals.billed)}</strong>
                {inv.receiptId && <a className="button secondary small" href={api.receiptFileUrl(inv.receiptId)} target="_blank" rel="noreferrer"><Icon name="doc" size={16} />PDF</a>}
              </div>
            </div>
          ))}
        </div>
      )}
    </section>
  )
}

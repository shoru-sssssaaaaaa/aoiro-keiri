import { useEffect, useState, type FormEvent } from 'react'
import { api, yen, type Receipt } from '../api'

/** 電子帳簿保存法の検索要件（取引年月日・金額・取引先）に沿った証憑検索 */
export default function Receipts() {
  const [q, setQ] = useState({ dateFrom: '', dateTo: '', amountMin: '', amountMax: '', partner: '' })
  const [items, setItems] = useState<Receipt[]>([])
  const [error, setError] = useState('')

  const search = (e?: FormEvent) => {
    e?.preventDefault()
    api.searchReceipts(q).then(setItems).catch((err) => setError(err.message))
  }
  useEffect(() => search(), [])

  const set = (k: keyof typeof q) => (e: React.ChangeEvent<HTMLInputElement>) => setQ({ ...q, [k]: e.target.value })

  return (
    <section>
      <form className="card search" onSubmit={search}>
        <label>日付（から）<input type="date" value={q.dateFrom} onChange={set('dateFrom')} /></label>
        <label>日付（まで）<input type="date" value={q.dateTo} onChange={set('dateTo')} /></label>
        <label>金額（以上）<input type="number" value={q.amountMin} onChange={set('amountMin')} /></label>
        <label>金額（以下）<input type="number" value={q.amountMax} onChange={set('amountMax')} /></label>
        <label>取引先<input value={q.partner} onChange={set('partner')} /></label>
        <button type="submit">検索</button>
      </form>
      {error && <p className="error">{error}</p>}
      <div className="grid">
        {items.map((r) => (
          <a key={r.id} className="receipt" href={api.receiptFileUrl(r.id)} target="_blank" rel="noreferrer">
            {r.contentType.startsWith('image/') ? <img src={api.receiptFileUrl(r.id)} alt={r.originalFilename} loading="lazy" /> : <div className="pdf">PDF</div>}
            <div>{r.transactionDate ?? '日付なし'}</div>
            <div>{r.amount != null ? yen(r.amount) : ''}</div>
            <div>{r.partner}</div>
          </a>
        ))}
      </div>
    </section>
  )
}

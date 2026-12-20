import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api, yen, type Receipt } from '../api'
import AmountInput from '../components/AmountInput'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { useToast } from '../components/Toast'
import { Term } from '../components/Term'
import { ReceiptThumb } from '../components/ReceiptPicker'

const EMPTY = { dateFrom: '', dateTo: '', amountMin: '', amountMax: '', partner: '', unlinked: '' }

/** 電子帳簿保存法の検索要件（取引年月日・金額・取引先）に沿った証憑検索 */
export default function Receipts() {
  const toast = useToast()
  const [q, setQ] = useState(EMPTY)
  const [items, setItems] = useState<Receipt[]>()

  const search = useCallback((cond: typeof EMPTY) => {
    api.searchReceipts(cond).then(setItems).catch((err) => toast('error', err.message))
  }, [toast])

  useEffect(() => search(EMPTY), [search])

  const submit = (e: FormEvent) => {
    e.preventDefault()
    search(q)
  }
  const set = (k: keyof typeof q) => (v: string) => setQ({ ...q, [k]: v })
  const filtering = Object.values(q).some((v) => v !== '')

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>証憑</h2>
          <p>保存したレシート・請求書（<Term name="証憑" />）を、取引日・金額・取引先で探せます。登録後は変更・削除できません（<Term name="電子帳簿保存法" />のため）</p>
        </div>
        <Link className="button" to="/new"><Icon name="camera" size={18} />レシートを撮影</Link>
      </div>

      <form className="card" onSubmit={submit}>
        <div className="search">
          <label>取引日（から）<input type="date" value={q.dateFrom} onChange={(e) => set('dateFrom')(e.target.value)} /></label>
          <label>取引日（まで）<input type="date" value={q.dateTo} onChange={(e) => set('dateTo')(e.target.value)} /></label>
          <label>金額（以上）<AmountInput value={q.amountMin} onChange={set('amountMin')} placeholder="" /></label>
          <label>金額（以下）<AmountInput value={q.amountMax} onChange={set('amountMax')} placeholder="" /></label>
          <label>取引先<input value={q.partner} onChange={(e) => set('partner')(e.target.value)} /></label>
        </div>
        <div className="row" style={{ marginTop: '0.75rem' }}>
          <button type="submit"><Icon name="search" size={18} />検索</button>
          <button type="button" className={`chip ${q.unlinked ? 'active' : ''}`} aria-pressed={!!q.unlinked} onClick={() => { const next = { ...q, unlinked: q.unlinked ? '' : 'true' }; setQ(next); search(next) }}>
            ひも付け待ちだけ
          </button>
          {filtering && <button type="button" className="secondary" onClick={() => { setQ(EMPTY); search(EMPTY) }}>クリア</button>}
          {items && <span className="hint" style={{ margin: 0 }}>{items.length} 件{items.length === 500 ? '（最大500件まで表示）' : ''}</span>}
        </div>
      </form>

      {items && items.length === 0 ? (
        <div className="card">
          <EmptyState icon="receipt" title={filtering ? '条件に合う証憑はありません' : 'まだ証憑がありません'}>
            {q.unlinked && !Object.entries(q).some(([k, v]) => k !== 'unlinked' && v !== '') ? 'すべての写真が取引にひも付いています。'
              : filtering ? '条件を変えて検索してください。' : '取引登録や受信箱でレシートを撮影すると、ここに保存されます。'}
          </EmptyState>
        </div>
      ) : (
        <div className="grid">
          {items?.map((r) => (
            <div key={r.id} className="receipt">
              <a href={api.receiptFileUrl(r.id)} target="_blank" rel="noreferrer" aria-label={`${r.partner ?? ''} ${r.transactionDate ?? ''} のレシートを開く`}>
                <ReceiptThumb receipt={r} />
              </a>
              <div className="meta">
                <strong>{r.amount != null ? yen(r.amount) : '金額なし'}</strong>
                <span>{r.transactionDate?.replaceAll('-', '/') ?? '日付なし'}{r.partner ? ` ・ ${r.partner}` : ''}</span>
                {(r.entryId == null || q.unlinked) && (
                  <div><span className="badge warn">ひも付け待ち</span> <Link to={`/new?receipt=${r.id}`}>取引を作る</Link></div>
                )}
              </div>
            </div>
          ))}
        </div>
      )}
    </section>
  )
}

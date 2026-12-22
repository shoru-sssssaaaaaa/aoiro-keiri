import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api, yen, type InboxItem, type Receipt } from '../api'
import AmountInput from '../components/AmountInput'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { useToast } from '../components/Toast'
import { Term } from '../components/Term'
import { ReceiptThumb } from '../components/ReceiptPicker'
import EntryPicker from '../components/EntryPicker'
import { RECEIPT_ACCEPT, sendToInbox } from '../receiptUpload'

const EMPTY = { dateFrom: '', dateTo: '', amountMin: '', amountMax: '', partner: '', unlinked: '' }

/** 電子帳簿保存法の検索要件（取引年月日・金額・取引先）に沿った証憑検索 */
export default function Receipts() {
  const toast = useToast()
  const [q, setQ] = useState(EMPTY)
  const [items, setItems] = useState<Receipt[]>()

  const [uploading, setUploading] = useState<{ done: number; total: number }>()
  const [linking, setLinking] = useState<{ receipt: Receipt; inbox?: InboxItem }>()

  const search = useCallback((cond: typeof EMPTY) => {
    api.searchReceipts(cond).then(setItems).catch((err) => toast('error', err.message))
  }, [toast])

  useEffect(() => search(EMPTY), [search])

  const submit = (e: FormEvent) => {
    e.preventDefault()
    search(q)
  }
  const showUnlinked = () => { const next = { ...EMPTY, unlinked: 'true' }; setQ(next); search(next) }

  // 1つずつ送り、送れなかったものだけ知らせる。送ったものは「ひも付け待ち」の先頭に出る
  const upload = async (files: File[]) => {
    if (files.length === 0) return
    const failed: string[] = []
    for (const [i, f] of files.entries()) {
      setUploading({ done: i, total: files.length })
      try {
        await sendToInbox(f)
      } catch (err) {
        failed.push(`${f.name}: ${err instanceof Error ? err.message : String(err)}`)
      }
    }
    setUploading(undefined)
    const ok = files.length - failed.length
    if (failed.length > 0) toast('error', `${failed.length}件はアップロードできませんでした\n${failed.join('\n')}`)
    if (ok > 0) {
      toast('success', `${ok}件をアップロードしました。「ひも付ける」か「取引を作る」を選んでください`)
      showUnlinked()
    }
  }

  // AI が読み取った金額・日付があれば、近い取引を上に出す
  const openLink = (receipt: Receipt) => {
    api.inbox().catch(() => [] as InboxItem[]).then((list) => setLinking({ receipt, inbox: list.find((i) => i.receiptId === receipt.id) }))
  }

  const linkTo = (receipt: Receipt, entryId: number, label: string) => {
    setLinking(undefined)
    api.attachReceipt(receipt.id, entryId)
      .then(() => {
        toast('success', `「${label}」にひも付けました`, {
          label: '取り消す',
          run: () => { api.detachReceipt(receipt.id, entryId).then(() => { toast('info', 'ひも付けを外しました'); search(q) }, (err) => toast('error', err.message)) },
        })
        search(q)
      })
      .catch((err) => toast('error', err.message))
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
        <div className="row">
          <Link className="button" to="/new"><Icon name="camera" size={18} />レシートを撮影</Link>
          <label className="button secondary">
            <Icon name="upload" size={18} />{uploading ? `送信中… ${uploading.done + 1}/${uploading.total}` : 'ファイルをアップロード'}
            <input type="file" accept={RECEIPT_ACCEPT} multiple hidden disabled={!!uploading} onChange={(e) => { void upload([...(e.target.files ?? [])]); e.target.value = '' }} />
          </label>
        </div>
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
            {q.unlinked && !Object.entries(q).some(([k, v]) => k !== 'unlinked' && v !== '') ? 'すべての証憑が取引にひも付いています。'
              : filtering ? '条件を変えて検索してください。' : 'レシートを撮影するか、PDF などのファイルをアップロードすると、ここに保存されます。'}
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
                {r.linkable && (
                  <>
                    <span className="badge warn">ひも付け待ち</span>
                    <div className="receipt-actions">
                      <button type="button" className="small" onClick={() => openLink(r)}><Icon name="clip" size={14} />ひも付ける</button>
                      <Link className="button secondary small" to={`/new?receipt=${r.id}`}>取引を作る</Link>
                    </div>
                  </>
                )}
                {!r.linkable && r.entryId != null && <div><Link to={`/journal/${r.entryId}`}>取引を見る</Link></div>}
              </div>
            </div>
          ))}
        </div>
      )}
      {linking && (
        <EntryPicker
          hint={{
            amount: linking.receipt.amount ?? linking.inbox?.suggestion?.totalAmount,
            date: linking.receipt.transactionDate ?? linking.inbox?.suggestion?.transactionDate,
            partner: linking.receipt.partner ?? linking.inbox?.suggestion?.partner,
          }}
          onPick={(e, label) => linkTo(linking.receipt, e.id, label)}
          onClose={() => setLinking(undefined)}
        />
      )}
    </section>
  )
}

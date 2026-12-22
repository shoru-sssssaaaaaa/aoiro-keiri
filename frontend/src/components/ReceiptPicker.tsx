import { useEffect, useState } from 'react'
import { api, type Receipt } from '../api'
import { loadUnlinked, receiptLabel, type PickedReceipt } from '../receiptPick'
import Icon from './Icon'

const isPreviewable = (type: string) => type.startsWith('image/') && type !== 'image/heic' && type !== 'image/heif'

/** 写真の小さな表示。HEIC・PDF は画像で出せないのでアイコンにする */
export function ReceiptThumb({ receipt }: { receipt: Receipt }) {
  return isPreviewable(receipt.contentType)
    ? <img src={api.receiptFileUrl(receipt.id)} alt="レシート" loading="lazy" />
    : <div className="pdf"><Icon name="doc" size={28} /><small>{receipt.originalFilename}</small></div>
}

/** スマホなどから先に送っておいた写真（まだ取引にひも付いていない証憑）から1枚選ぶ */
export default function ReceiptPicker({ onPick, onClose }: { onPick: (p: PickedReceipt) => void; onClose: () => void }) {
  const [items, setItems] = useState<PickedReceipt[]>()
  const [error, setError] = useState('')

  useEffect(() => {
    loadUnlinked().then(setItems, (e) => setError(e instanceof Error ? e.message : String(e)))
  }, [])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose() }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  return (
    <div className="modal-backdrop" onClick={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="picker-title">
        <div className="modal-head">
          <h3 id="picker-title">アップロード済みの証憑から選ぶ</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>
        <p className="hint" style={{ marginTop: 0 }}>先にアップロードして、まだ取引にひも付いていない写真・PDFです。新しいものから並んでいます。</p>
        {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
        {items === undefined && !error && <p className="hint"><span className="spinner" aria-hidden="true" /> 読み込み中…</p>}
        {items && items.length === 0 && <p className="hint">ひも付け待ちの証憑はありません。証憑の画面や受信箱からアップロードすると、ここに出ます。</p>}
        <div className="grid picker-grid">
          {items?.map((p) => {
            const { title, sub } = receiptLabel(p)
            return (
              <button key={p.receipt.id} type="button" className="receipt picker-item" onClick={() => onPick(p)}>
                <ReceiptThumb receipt={p.receipt} />
                <div className="meta"><strong>{title}</strong><span>{sub}</span></div>
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )
}

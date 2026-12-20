import { api, yen, type InboxItem, type Receipt } from './api'

export interface PickedReceipt {
  receipt: Receipt
  /** 受信箱に入っているもの（AI の読み取り結果つき）。受信箱を通っていない証憑は undefined */
  inbox?: InboxItem
}

/** 一覧に出す日付・金額・お店。証憑に記録がなければ AI の読み取り結果を使う */
export function receiptLabel(p: PickedReceipt): { title: string; sub: string } {
  const sg = p.inbox?.suggestion
  const amount = p.receipt.amount ?? sg?.totalAmount
  const date = p.receipt.transactionDate ?? sg?.transactionDate
  const partner = p.receipt.partner ?? sg?.partner
  const uploaded = new Date(p.receipt.uploadedAt).toLocaleDateString('ja-JP', { month: 'numeric', day: 'numeric' })
  return {
    title: amount != null ? yen(amount) : (sg?.description ?? '金額未読み取り'),
    sub: [date?.replaceAll('-', '/') ?? `${uploaded} に送信`, partner].filter(Boolean).join(' ・ '),
  }
}

/** ひも付け待ちの証憑を読み込む（受信箱の読み取り結果も合わせる） */
export async function loadUnlinked(): Promise<PickedReceipt[]> {
  const [receipts, inbox] = await Promise.all([api.unlinkedReceipts(), api.inbox().catch(() => [] as InboxItem[])])
  const byReceipt = new Map(inbox.map((i) => [i.receiptId, i]))
  return receipts.map((receipt) => ({ receipt, inbox: byReceipt.get(receipt.id) }))
}


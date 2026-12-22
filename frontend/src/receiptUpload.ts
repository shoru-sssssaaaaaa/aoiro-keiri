import { api, type InboxItem } from './api'
import { prepareForAi, withFileType } from './receiptImage'

export const RECEIPT_ACCEPT = 'image/*,application/pdf,.pdf'
/** サーバーが証憑として受け付ける種類 */
const TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'application/pdf']
const MAX_FILE_BYTES = 20 * 1024 * 1024

/** 証憑にできるファイルか確かめ、種類が空なら拡張子から補って返す */
export function checkReceiptFile(file: File): File {
  const f = withFileType(file)
  if (f.size > MAX_FILE_BYTES) throw new Error('ファイルが大きすぎます（20MBまで）')
  if (!TYPES.includes(f.type)) throw new Error('PDFか画像（JPEG・PNG・WebP・HEIC）を選んでください')
  return f
}

/** 証憑として保存し、受信箱に入れて AI に読ませる。取引へのひも付けはあとで行う */
export async function sendToInbox(file: File): Promise<InboxItem> {
  const f = checkReceiptFile(file)
  // AI には縮小した画像を送る（原本はそのまま証憑として保存）。縮小できない形式は原本だけ送る
  const ai = f.type.startsWith('image/') ? await prepareForAi(f).then((r) => r.blob, () => undefined) : undefined
  return api.inboxUpload(f, ai)
}

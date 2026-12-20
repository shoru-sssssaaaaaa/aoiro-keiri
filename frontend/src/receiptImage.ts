/** AIに送る前に画像を縮小する（通信量を減らし、APIの上限5MBに収める）。PDFはそのまま送る */
const MAX_EDGE = 1600
const MAX_PDF_BYTES = 20 * 1024 * 1024

export async function prepareForAi(file: File): Promise<{ blob: Blob; name: string }> {
  if (file.type === 'application/pdf') {
    if (file.size > MAX_PDF_BYTES) throw new Error('PDFが大きすぎます（20MBまで）')
    return { blob: file, name: file.name }
  }
  let bitmap: ImageBitmap
  try {
    bitmap = await createImageBitmap(file)
  } catch {
    throw new Error('この画像形式はAIで読み取れません（JPEG・PNGなどで撮り直してください）')
  }
  const scale = Math.min(1, MAX_EDGE / Math.max(bitmap.width, bitmap.height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.round(bitmap.width * scale)
  canvas.height = Math.round(bitmap.height * scale)
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('画像を処理できませんでした')
  ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
  bitmap.close()
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.85))
  if (!blob) throw new Error('画像を処理できませんでした')
  return { blob, name: 'receipt.jpg' }
}

const TYPES_BY_EXT: Record<string, string> = {
  jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', heic: 'image/heic', heif: 'image/heif', pdf: 'application/pdf',
}

/** ブラウザや共有元によっては種類が空や octet-stream になる（HEIC など）ので、拡張子から補う */
export function withFileType(file: File): File {
  if (file.type && file.type !== 'application/octet-stream') return file
  const type = TYPES_BY_EXT[file.name.split('.').pop()?.toLowerCase() ?? '']
  return type ? new File([file], file.name, { type, lastModified: file.lastModified }) : file
}

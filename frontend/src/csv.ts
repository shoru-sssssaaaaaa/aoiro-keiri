/** RFC 4180 形式の CSV を行の配列にする（ダブルクォート・改行入りセル対応） */
export function parseCsv(text: string): string[][] {
  const rows: string[][] = []
  let row: string[] = []
  let cell = ''
  let quoted = false
  const src = text.replace(/^﻿/, '')
  for (let i = 0; i < src.length; i++) {
    const c = src[i]
    if (quoted) {
      if (c === '"') {
        if (src[i + 1] === '"') {
          cell += '"'
          i++
        } else {
          quoted = false
        }
      } else {
        cell += c
      }
    } else if (c === '"' && cell === '') {
      // クォートはセルの先頭でだけ意味を持つ（途中の " は文字として扱う）
      quoted = true
    } else if (c === ',') {
      row.push(cell)
      cell = ''
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && src[i + 1] === '\n') i++
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
    } else {
      cell += c
    }
  }
  if (cell !== '' || row.length > 0) {
    row.push(cell)
    rows.push(row)
  }
  return rows.filter((r) => r.some((c) => c.trim() !== ''))
}

/** UTF-8 として読めなければ Shift_JIS（銀行・カード会社の CSV に多い）として読む */
export async function decodeCsvFile(file: File): Promise<string> {
  const buf = await file.arrayBuffer()
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(buf)
  } catch {
    return new TextDecoder('shift_jis').decode(buf)
  }
}

/** 2026/1/5、2026-01-05、2026年1月5日、20260105 などを yyyy-MM-dd に。和暦 R8.1.5 にも対応 */
export function normalizeDate(value: string): string | null {
  const v = value.trim()
  let m = v.match(/^(\d{4})[/\-.年](\d{1,2})[/\-.月](\d{1,2})(?!\d)日?/)
  if (!m) {
    const compact = v.match(/^(\d{4})(\d{2})(\d{2})$/)
    if (compact) m = compact
  }
  if (!m) {
    const wareki = v.match(/^R(?:EIWA)?\s*(\d{1,2})[/\-.年](\d{1,2})[/\-.月](\d{1,2})(?!\d)/i)
    if (wareki) m = [wareki[0], String(2018 + Number(wareki[1])), wareki[2], wareki[3]] as RegExpMatchArray
  }
  if (!m) return null
  const [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])]
  const date = new Date(Date.UTC(y, mo - 1, d))
  if (date.getUTCFullYear() !== y || date.getUTCMonth() !== mo - 1 || date.getUTCDate() !== d) return null
  return `${y}-${String(mo).padStart(2, '0')}-${String(d).padStart(2, '0')}`
}

/** "1,234"、"¥1,234"、"1234円"、"-1,234"、"(1,234)" を整数に。空欄は null */
export function parseAmount(value: string): number | null {
  // 全角数字・全角記号を半角に、各種マイナス記号（− U+2212 など）を - にそろえる
  const v = value.normalize('NFKC').trim().replace(/[¥\\,円\s]/g, '').replace(/[−‒–—ー]/g, '-')
  if (v === '') return null
  const negative = /^\(.*\)$/.test(v) || v.startsWith('-') || v.startsWith('▲')
  const digits = v.replace(/[()\-▲+]/g, '')
  if (!/^\d+$/.test(digits)) return null
  const n = Number(digits)
  return negative ? -n : n
}

/** 取込キー: 取込元・日付・金額・摘要と、同じ内容の何件目か。再取込で同じ明細を重複登録しない */
export function importKeys(sourceAccountId: number, rows: { date: string; amount: number; description: string }[]): string[] {
  const seen = new Map<string, number>()
  return rows.map((r) => {
    const base = `${sourceAccountId}|${r.date}|${r.amount}|${r.description.trim()}`
    const n = (seen.get(base) ?? 0) + 1
    seen.set(base, n)
    return `${base}|${n}`
  })
}

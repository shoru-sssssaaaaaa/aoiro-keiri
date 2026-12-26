import { api, type Equipment, type EquipmentIssue } from './api'

export const MAX_QUANTITY = 50

/** 「資産管理番号を付ける」にチェックを入れたときの入力内容 */
export interface IssueDraft {
  quantity: string
  /** 空なら自動の番号 */
  assetNo: string
}

export const newIssue = (): IssueDraft => ({ quantity: '1', assetNo: '' })

/** 登録できない内容なら理由を返す */
export function issueProblem(d: IssueDraft | undefined): string | null {
  if (!d) return null
  const n = Number(d.quantity)
  return Number.isInteger(n) && n >= 1 && n <= MAX_QUANTITY ? null : `資産管理番号を付ける個数は1〜${MAX_QUANTITY}で入れてください`
}

export function toIssue(d: IssueDraft | undefined): EquipmentIssue | undefined {
  if (!d) return undefined
  const quantity = Number(d.quantity)
  return { quantity, assetNo: quantity === 1 ? d.assetNo.trim() || undefined : undefined }
}

/** 「A-0003」「A-0003〜A-0005」。連番でないとき（あとから足した・直した番号）は並べる */
export function numbersLabel(numbers: string[]): string {
  if (numbers.length <= 2) return numbers.join('、')
  const parts = numbers.map((n) => /^(.*?)(\d+)$/.exec(n))
  const first = parts[0]
  const serial = first && parts.every((p, i) => p && p[1] === first[1] && Number(p[2]) === Number(first[2]) + i)
  return serial ? `${numbers[0]}〜${numbers.at(-1)}` : numbers.join('、')
}

/** 登録のお知らせに足す、付いた番号の案内。取引は登録済みなので、番号を読めなくてもエラーにしない */
export const issuedNote = (entryId: number): Promise<string> => api.equipment(entryId).then(
  (list) => `。資産管理番号は ${numbersLabel(list.map((e) => e.assetNo))} です。テープに書いて貼ってください`,
  () => '。資産管理番号は「備品管理」で確かめてください',
)

export type EquipmentFilter = 'using' | 'unchecked' | 'disposed' | 'all'

/** 棚卸しは年に1回を想定し、その年にまだ確かめていない使用中の物を「未確認」とする */
export const isUnchecked = (e: Equipment, year: number) => !e.disposedOn && !(e.lastCheckedOn && Number(e.lastCheckedOn.slice(0, 4)) >= year)

// 全角・半角と、「-」のつもりで入る記号のちがいを気にせず探せるようにする（サーバーの AssetNumber.normalize と同じ）。
// 後読み (?<!) は古い iPhone で画面全体が動かなくなるので使わない
const searchable = (s: string) => s.normalize('NFKC').replace(/[\u2010-\u2015\u2212]/g, '-').replace(/[\u3040-\u30ff]+/g, (kana) => kana.replace(/^\u30fc/, '-')).toLowerCase()

export function filterEquipment(list: Equipment[], filter: EquipmentFilter, query: string, year: number): Equipment[] {
  const q = searchable(query).trim()
  return list.filter((e) => {
    if (filter === 'using' && e.disposedOn) return false
    if (filter === 'disposed' && !e.disposedOn) return false
    if (filter === 'unchecked' && !isUnchecked(e, year)) return false
    return !q || searchable([e.assetNo, e.name, e.location, e.memo].join(' ')).includes(q)
  })
}

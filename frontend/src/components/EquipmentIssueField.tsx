import { useEffect, useId, useState } from 'react'
import { api } from '../api'
import { MAX_QUANTITY, newIssue, type IssueDraft } from '../equipment'
import { Term } from './Term'

/** 「資産管理番号を付ける」のチェックボックス。入れると個数と番号の欄が出る。番号は何もしなければ自動で付く */
export default function EquipmentIssueField({ value, onChange, showNumber = true }: {
  value: IssueDraft | undefined
  onChange: (v: IssueDraft | undefined) => void
  /** 次に付く番号を出し、直せるようにする。まとめて登録する受信箱では順番で番号が変わるので出さない */
  showNumber?: boolean
}) {
  return (
    <div className="equipment-issue">
      <label className="inline">
        <input type="checkbox" checked={!!value} onChange={(e) => onChange(e.target.checked ? newIssue() : undefined)} />
        <span><Term name="資産管理番号" />を付ける</span>
      </label>
      {value && <IssueInputs value={value} onChange={onChange} showNumber={showNumber} />}
    </div>
  )
}

/** 個数と番号の欄 */
export function IssueInputs({ value, onChange, showNumber = true }: { value: IssueDraft; onChange: (v: IssueDraft) => void; showNumber?: boolean }) {
  const id = useId()
  const [next, setNext] = useState('')
  useEffect(() => {
    if (!showNumber) return
    let cancelled = false
    // 読めなくても、空のまま登録すればサーバーが番号を付ける
    api.nextAssetNo().then((r) => { if (!cancelled) setNext(r.assetNo) }, () => undefined)
    return () => { cancelled = true }
  }, [showNumber])
  const single = Number(value.quantity) === 1
  return (
    <>
      <div className="equipment-issue-fields">
        <label htmlFor={`${id}-q`}>
          個数
          <input id={`${id}-q`} type="number" inputMode="numeric" min={1} max={MAX_QUANTITY} value={value.quantity} onChange={(e) => onChange({ ...value, quantity: e.target.value })} />
        </label>
        {showNumber && single && (
          <label htmlFor={`${id}-n`}>
            番号（空欄なら自動）
            <input id={`${id}-n`} value={value.assetNo} placeholder={next || '自動'} maxLength={30} autoComplete="off" onChange={(e) => onChange({ ...value, assetNo: e.target.value })} />
          </label>
        )}
      </div>
      <p className="hint">
        {single ? '登録すると番号が決まります。' : '1つずつ別の番号が付きます。'}番号をテープに書いて、現物に貼ってください。
      </p>
    </>
  )
}

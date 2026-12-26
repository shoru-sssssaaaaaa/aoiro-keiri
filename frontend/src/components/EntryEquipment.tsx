import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, type Equipment, type JournalEntry } from '../api'
import { issueProblem, newIssue, numbersLabel, toIssue, type IssueDraft } from '../equipment'
import { IssueInputs } from './EquipmentIssueField'
import Icon from './Icon'
import { Term } from './Term'
import { useToast } from './Toast'

/** 仕訳の画面: その仕訳で買った備品と、あとから番号を付けるボタン */
export default function EntryEquipment({ entry, canIssue }: { entry: JournalEntry; canIssue: boolean }) {
  const toast = useToast()
  const [items, setItems] = useState<Equipment[]>()
  const [draft, setDraft] = useState<IssueDraft>()
  const [saving, setSaving] = useState(false)

  useEffect(() => {
    let cancelled = false
    api.equipment(entry.id).then((l) => { if (!cancelled) setItems(l) }, (err) => { if (!cancelled) toast('error', err.message) })
    return () => { cancelled = true }
  }, [entry.id, toast])

  if (!items || (items.length === 0 && !canIssue)) return null

  const issue = async () => {
    const problem = issueProblem(draft)
    const input = toIssue(draft)
    if (problem || !input) { toast('error', problem ?? ''); return }
    setSaving(true)
    try {
      const added = await api.issueEquipment(entry.id, input)
      setItems([...items, ...added])
      setDraft(undefined)
      toast('success', `資産管理番号 ${numbersLabel(added.map((e) => e.assetNo))} を付けました。テープに書いて貼ってください`)
    } catch (err) {
      toast('error', err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="card">
      <div className="card-head">
        <h2><Term name="資産管理番号" /></h2>
        {canIssue && !draft && <button type="button" className="secondary" onClick={() => setDraft(newIssue())}><Icon name="tag" size={18} />{items.length > 0 ? '番号を追加' : '番号を付ける'}</button>}
      </div>
      {items.length === 0 && !draft && <p className="hint" style={{ margin: 0 }}>パソコンや机など、番号のテープを貼って管理したい物を買ったときに付けます。</p>}
      {items.map((e) => (
        <div key={e.id} className="equipment-row">
          <span className="asset-no">{e.assetNo}</span>
          <div className="equipment-main"><div className="title">{e.name}</div></div>
          {e.disposedOn && <span className="badge">手放した物</span>}
          <Link to={`/equipment?q=${encodeURIComponent(e.assetNo)}`}>備品管理で見る</Link>
        </div>
      ))}
      {draft && (
        <div className="equipment-issue">
          <IssueInputs value={draft} onChange={setDraft} />
          <div className="row">
            <button type="button" disabled={saving} onClick={() => void issue()}>{saving ? '処理中…' : '番号を付ける'}</button>
            <button type="button" className="secondary" onClick={() => setDraft(undefined)}>やめる</button>
          </div>
        </div>
      )}
    </div>
  )
}

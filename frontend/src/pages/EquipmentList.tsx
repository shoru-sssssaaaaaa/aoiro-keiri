import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, today, yen, type Equipment } from '../api'
import AmountInput from '../components/AmountInput'
import EmptyState from '../components/EmptyState'
import Icon from '../components/Icon'
import { PageGuide, Term } from '../components/Term'
import { useToast } from '../components/Toast'
import { filterEquipment, isUnchecked, type EquipmentFilter } from '../equipment'

const date = (s: string) => s.replaceAll('-', '/')
const errorText = (err: unknown) => (err instanceof Error ? err.message : String(err))

/** 資産管理番号を付けた備品の一覧。番号のテープを見ながら棚卸しをする */
export default function EquipmentList() {
  const toast = useToast()
  const [params] = useSearchParams()
  const [items, setItems] = useState<Equipment[]>()
  const [query, setQuery] = useState(params.get('q') ?? '')
  // 番号を指定して開いたときは、手放した物でも見つかるようにする
  const [filter, setFilter] = useState<EquipmentFilter>(params.get('q') ? 'all' : 'using')
  const [editing, setEditing] = useState<Equipment | 'new'>()
  const [busy, setBusy] = useState<number>()
  const year = Number(today().slice(0, 4))

  const load = useCallback(() => { api.equipment().then(setItems, (err) => toast('error', errorText(err))) }, [toast])
  useEffect(load, [load])

  const check = async (e: Equipment, value: string | null, undo = false) => {
    setBusy(e.id)
    try {
      const saved = await api.checkEquipment(e.id, value)
      setItems((list) => list?.map((x) => (x.id === saved.id ? saved : x)))
      if (undo) toast('info', `${e.assetNo} の確認を取り消しました`)
      else toast('success', `${e.assetNo} ${e.name} を確認しました`, { label: '取り消す', run: () => void check(e, e.lastCheckedOn, true) })
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      setBusy(undefined)
    }
  }

  const all = items ?? []
  const shown = filterEquipment(all, filter, query, year)
  const count = (f: EquipmentFilter) => filterEquipment(all, f, '', year).length
  const FILTERS: [EquipmentFilter, string][] = [['using', '使用中'], ['unchecked', `${year}年の棚卸しがまだ`], ['disposed', '手放した物'], ['all', 'すべて']]

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>備品管理</h2>
          <p><Term name="資産管理番号" />を付けた物の一覧です。番号のテープと見くらべて<Term name="棚卸し" />ができます</p>
        </div>
        <button type="button" onClick={() => setEditing('new')}><Icon name="plus" size={18} />備品を追加</button>
      </div>

      <PageGuide id="equipment">
        <ol>
          <li><strong>買ったとき:</strong> <Link to="/new">取引登録</Link>や<Link to="/inbox">受信箱</Link>で「資産管理番号を付ける」にチェックを入れると、番号が自動で付きます。</li>
          <li><strong>テープを貼る:</strong> 番号をラベルライターなどでテープに書いて、現物に貼ります。</li>
          <li><strong>棚卸し:</strong> 年に1回、現物の番号を見ながら「確認した」を押します。もう無い物は「編集」で手放した日を入れます。</li>
        </ol>
        <p>前から持っている物は「備品を追加」で登録できます。ここの内容は帳簿や税金の計算には影響しません。10万円以上の物の減価償却は<Link to="/closing">決算</Link>で登録してください。</p>
      </PageGuide>

      <div className="card">
        <label>
          検索
          <input type="search" value={query} placeholder="番号・品名・置き場所・メモ" onChange={(e) => setQuery(e.target.value)} />
        </label>
        <div className="row" style={{ marginTop: '0.75rem' }}>
          {FILTERS.map(([key, label]) => (
            <button key={key} type="button" className={`chip ${filter === key ? 'active' : ''}`} aria-pressed={filter === key} onClick={() => setFilter(key)}>{label}{items && `（${count(key)}）`}</button>
          ))}
        </div>
      </div>

      {items && shown.length === 0 && (
        <div className="card">
          {all.length === 0 ? (
            <EmptyState icon="tag" title="まだ備品がありません">
              取引登録で「資産管理番号を付ける」にチェックを入れると、ここに並びます。
              <div className="row"><Link className="button" to="/new">取引を登録</Link></div>
            </EmptyState>
          ) : filter === 'unchecked' && !query ? (
            <EmptyState icon="check" title={`${year}年の棚卸しは終わりました`}>使用中の備品は、すべて確認済みです。</EmptyState>
          ) : (
            <EmptyState icon="search" title="条件に合う備品はありません">検索の言葉か、しぼりこみを変えてみてください。</EmptyState>
          )}
        </div>
      )}
      {shown.length > 0 && (
        <div className="card" style={{ padding: '0.25rem 1rem' }}>
          {shown.map((e) => (
            <div key={e.id} className="equipment-row">
              <span className="asset-no">{e.assetNo}</span>
              <div className="equipment-main">
                <div className="title">{e.name}</div>
                <div className="sub">
                  {e.acquiredOn && <span>購入 {date(e.acquiredOn)}</span>}
                  {e.cost != null && <span>{yen(e.cost)}</span>}
                  {e.location && <span>置き場所: {e.location}</span>}
                  {e.entryId != null && <Link to={`/journal/${e.entryId}`}>{e.entryDeleted ? '取引（削除済み）' : '取引を見る'}</Link>}
                </div>
                {e.memo && <div className="sub">{e.memo}</div>}
              </div>
              {e.disposedOn ? <span className="badge">{date(e.disposedOn)} に手放した</span>
                : isUnchecked(e, year) ? <button type="button" className="secondary small" disabled={busy === e.id} onClick={() => void check(e, today())}><Icon name="check" size={16} />確認した</button>
                  : <span className="badge good">{date(e.lastCheckedOn!)} 確認済み</span>}
              <button type="button" className="link" aria-label={`${e.assetNo} を編集`} onClick={() => setEditing(e)}>編集</button>
            </div>
          ))}
        </div>
      )}

      {editing && (
        <EquipmentDialog
          item={editing === 'new' ? undefined : editing}
          onClose={() => setEditing(undefined)}
          onDone={(message) => { setEditing(undefined); toast('success', message); load() }}
        />
      )}
    </section>
  )
}

function EquipmentDialog({ item, onClose, onDone }: { item?: Equipment; onClose: () => void; onDone: (message: string) => void }) {
  const [form, setForm] = useState({
    assetNo: item?.assetNo ?? '', name: item?.name ?? '', acquiredOn: item?.acquiredOn ?? '', cost: item?.cost != null ? String(item.cost) : '',
    location: item?.location ?? '', memo: item?.memo ?? '', disposedOn: item?.disposedOn ?? '',
  })
  const [next, setNext] = useState('')
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const set = (patch: Partial<typeof form>) => setForm((f) => ({ ...f, ...patch }))

  useEffect(() => { if (!item) api.nextAssetNo().then((r) => setNext(r.assetNo), () => undefined) }, [item])
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { 
      // 日本語の変換を取り消す Esc では閉じない
      if (e.key === 'Escape' && !e.isComposing && e.keyCode !== 229) onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const run = async (action: () => Promise<string>) => {
    setSaving(true)
    setError('')
    try {
      onDone(await action())
    } catch (err) {
      setError(errorText(err))
      setSaving(false)
    }
  }
  const submit = (e: FormEvent) => {
    e.preventDefault()
    const input = {
      assetNo: form.assetNo.trim() || null, name: form.name, acquiredOn: form.acquiredOn || null, cost: form.cost === '' ? null : Number(form.cost),
      location: form.location || null, memo: form.memo || null, disposedOn: form.disposedOn || null, version: item?.version,
    }
    void run(async () => {
      if (item) return `${(await api.updateEquipment(item.id, input)).assetNo} を保存しました`
      return `資産管理番号 ${(await api.createEquipment(input)).assetNo} で追加しました。テープに書いて貼ってください`
    })
  }
  const remove = () => {
    if (!item || !window.confirm(`${item.assetNo} ${item.name} を一覧から削除しますか？\nまちがえて付けた番号を消すためのものです。捨てた・売った物は、削除せずに「手放した日」を入れてください。\n取引は消えません。`)) return
    void run(async () => { await api.deleteEquipment(item.id); return `${item.assetNo} を削除しました。貼ったテープははがしてください` })
  }

  return (
    <div className="modal-backdrop" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="equipment-title">
        <div className="modal-head">
          <h3 id="equipment-title">{item ? '備品の編集' : '備品を追加'}</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>
        <form className="form-stack" onSubmit={submit}>
          <label>資産管理番号{!item && '（空欄なら自動）'}<input value={form.assetNo} placeholder={next} maxLength={30} required={!!item} autoComplete="off" onChange={(e) => set({ assetNo: e.target.value })} /></label>
          <label>品名<input value={form.name} placeholder="例: ノートパソコン" maxLength={200} required onChange={(e) => set({ name: e.target.value })} /></label>
          <div className="form-row">
            <label>買った日<input type="date" value={form.acquiredOn} onChange={(e) => set({ acquiredOn: e.target.value })} /></label>
            <label>1つの金額<AmountInput value={form.cost} placeholder="" onChange={(cost) => set({ cost })} /></label>
          </div>
          <label>置き場所・使う人<input value={form.location} placeholder="例: 事務所の棚" maxLength={200} onChange={(e) => set({ location: e.target.value })} /></label>
          <label>メモ<input value={form.memo} placeholder="例: 型番、保証期限" maxLength={500} onChange={(e) => set({ memo: e.target.value })} /></label>
          {item && <label>手放した日（捨てた・売ったとき）<input type="date" value={form.disposedOn} onChange={(e) => set({ disposedOn: e.target.value })} /></label>}
          {error && <div className="notice error" style={{ margin: 0 }}><Icon name="alert" size={18} />{error}</div>}
          <div className="row">
            <button type="submit" disabled={saving}>{saving ? '処理中…' : item ? '保存' : '追加'}</button>
            <button type="button" className="secondary" onClick={onClose}>やめる</button>
            {item && <button type="button" className="link" disabled={saving} onClick={remove}>削除</button>}
          </div>
        </form>
      </div>
    </div>
  )
}

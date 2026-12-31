import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { api, ApiError, yen, type Chore, type ChoreProposal } from '../api'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { useToast } from '../components/Toast'
import WeeklyTabs from '../components/WeeklyTabs'
import { useSession } from '../session'
import { chosenProposal } from '../weekly'

const POLL_MS = 2500
/** これより多くは案を出してもらえない（サーバー側の上限） */
const MAX_PROPOSALS = 9
const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : (err as Error).message)

/** 面倒を減らす。面倒だった作業を書くと AI が減らし方の案を出し、本人が1つ選ぶ */
export default function LessWork() {
  const toast = useToast()
  const [chores, setChores] = useState<Chore[]>()
  const [reward, setReward] = useState<number | null>()
  const [aiEnabled, setAiEnabled] = useState(true)
  const [body, setBody] = useState('')
  const [adding, setAdding] = useState(false)
  const [editing, setEditing] = useState<number>()
  const [error, setError] = useState('')

  useEffect(() => {
    Promise.all([
      api.chores().then(setChores),
      api.monthlyReward().then((r) => setReward(r.amount)),
      api.aiStatus().then((s) => setAiEnabled(s.enabled)),
    ]).catch((e) => setError(errorText(e)))
  }, [])

  const thinking = chores?.some((c) => c.thinking) ?? false
  useEffect(() => {
    if (!thinking) return
    const t = setInterval(() => void api.chores().then(setChores, () => undefined), POLL_MS)
    return () => clearInterval(t)
  }, [thinking])

  const replace = useCallback((c: Chore) => setChores((list) => list?.map((x) => (x.id === c.id ? c : x))), [])

  const add = async (e: FormEvent) => {
    e.preventDefault()
    setAdding(true)
    try {
      const created = await api.createChore(body)
      setChores((list) => [created, ...(list ?? [])])
      setBody('')
      if (aiEnabled) await act(() => api.proposeChore(created.id))
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      setAdding(false)
    }
  }

  /** できなかったときは、ほかの人が先に変えたのかもしれないので読み直す */
  const act = async (action: () => Promise<Chore>, message?: string) => {
    try {
      replace(await action())
      if (message) toast('success', message)
      return true
    } catch (err) {
      toast('error', errorText(err))
      await api.chores().then(setChores, () => undefined)
      return false
    }
  }

  const rewrite = async (id: number, text: string) => {
    if (!await act(() => api.rewriteChore(id, text))) return false
    if (aiEnabled) await act(() => api.proposeChore(id))
    return true
  }

  const remove = async (c: Chore) => {
    try {
      await api.deleteChore(c.id)
      setChores((list) => list?.filter((x) => x.id !== c.id))
    } catch (err) {
      toast('error', errorText(err))
    }
  }

  const open = (chores ?? []).filter((c) => !c.doneAt)
  const done = (chores ?? []).filter((c) => c.doneAt)

  return (
    <section className="weekly">
      <WeeklyTabs />
      <div className="page-head">
        <div>
          <h2>この作業、減らしたい</h2>
          <p>面倒だったことを書くだけ</p>
        </div>
      </div>

      {error && <div className="notice error" role="alert"><Icon name="alert" size={18} />{error}</div>}

      <form className="card form-stack" onSubmit={add}>
        <label><span>面倒だったこと</span>
          <textarea rows={3} value={body} maxLength={500} required placeholder="例: プリンターのインクを、毎月さがして注文するのが面倒" onChange={(e) => setBody(e.target.value)} />
        </label>
        <div className="row">
          <button type="submit" disabled={adding || !body.trim()}><Icon name="sparkle" size={18} />{aiEnabled ? '減らし方を考えてもらう' : '書いておく'}</button>
        </div>
        <p className="hint">{aiEnabled
          ? 'AIに送るのは、ここに書いた文と、前に出た案の名前だけです。人の名前や口座番号などは書かないでください。'
          : 'AIの設定がないので、案は出せません。書いたものは残ります。'}</p>
      </form>

      {reward != null && (
        <p className="weekly-reward"><Icon name="check" size={18} />早く終わっても、報酬は月{yen(reward)}のまま</p>
      )}

      {!chores && !error && <p className="hint">読み込み中…</p>}
      {open.map((c) => {
        const chosen = chosenProposal(c)
        return (
          <article key={c.id} className="card chore">
            {editing === c.id
              ? <Rewrite body={c.body} hasProposals={!!c.proposals} onCancel={() => setEditing(undefined)} onSave={async (text) => { if (await rewrite(c.id, text)) setEditing(undefined) }} />
              : <h3>{c.body}</h3>}
            {editing === c.id ? null : c.thinking ? (
              <p className="hint" role="status">AIが減らし方を考えています…（1分ほどかかることがあります。画面を閉じても続きます）</p>
            ) : chosen ? (
              <Chosen proposal={chosen} approved={c.approved}
                onDone={() => act(() => api.choreDone(c.id), 'ひとつ減りました。おつかれさまでした')}
                onBack={() => act(() => api.chooseProposal(c.id, null), '案の一覧に戻しました')} />
            ) : (
              <>
                {c.proposals?.map((p) => (
                  <div key={p.title} className="weekly-row">
                    <div className="weekly-main">
                      <div className="title">{p.title}</div>
                      <div className="sub">{p.benefit}</div>
                      {p.needsApproval && <ApprovalNote />}
                    </div>
                    <button type="button" className="small" onClick={() => void act(() => api.chooseProposal(c.id, p.title), `「${p.title}」にしました`)}>この方法にする</button>
                  </div>
                ))}
                {c.error && <div className="field-error" role="alert">{c.error}</div>}
                <div className="weekly-links">
                  {aiEnabled && (c.proposals?.length ?? 0) < MAX_PROPOSALS && <button type="button" className="link" onClick={() => void act(() => api.proposeChore(c.id))}>{c.proposals ? 'ほかの案を出してもらう' : '案を出してもらう'}</button>}
                  <button type="button" className="link" onClick={() => setEditing(c.id)}>書き直す</button>
                  <button type="button" className="link" onClick={() => { if (window.confirm('この作業を消しますか？')) void remove(c) }}>消す</button>
                </div>
              </>
            )}
          </article>
        )
      })}

      {done.length > 0 && (
        <details className="card more">
          <summary>減らせたこと {done.length}件</summary>
          {done.map((c) => (
            <div key={c.id} className="weekly-row">
              <div className="weekly-main">
                <div className="title">{c.proposals?.[c.chosen!]?.title}</div>
                <div className="sub">{c.body}</div>
                <div className="weekly-links">
                  <button type="button" className="link" onClick={() => void act(() => api.reopenChore(c.id), '切り替え中に戻しました')}>切り替え中に戻す</button>
                  <button type="button" className="link" onClick={() => { if (window.confirm('この記録を消しますか？')) void remove(c) }}>消す</button>
                </div>
              </div>
            </div>
          ))}
        </details>
      )}

      {reward !== undefined && <RewardSetting reward={reward} onSaved={setReward} />}
    </section>
  )
}

function Rewrite({ body, hasProposals, onSave, onCancel }: { body: string; hasProposals: boolean; onSave: (text: string) => Promise<void>; onCancel: () => void }) {
  const [text, setText] = useState(body)
  const [busy, setBusy] = useState(false)
  return (
    <form className="form-stack" onSubmit={(e) => { e.preventDefault(); setBusy(true); void onSave(text).finally(() => setBusy(false)) }}>
      <label><span>面倒だったこと</span><textarea rows={3} value={text} maxLength={500} required autoFocus onChange={(e) => setText(e.target.value)} /></label>
      {hasProposals && <p className="hint">保存すると、今の案は消えて、新しく考え直します。</p>}
      <div className="row">
        <button type="submit" disabled={busy || !text.trim()}>保存する</button>
        <button type="button" className="secondary" onClick={onCancel}>やめる</button>
      </div>
    </form>
  )
}

function ApprovalNote() {
  return <div className="weekly-note"><Icon name="alert" size={14} />頼んだ人のOKがいる方法です。選ぶと「今週の報告」で聞きます</div>
}

function Chosen({ proposal, approved, onDone, onBack }: { proposal: ChoreProposal; approved: boolean; onDone: () => Promise<unknown>; onBack: () => Promise<unknown> }) {
  const waiting = proposal.needsApproval && !approved
  return (
    <>
      <div className="chore-chosen">
        <div className="title"><Icon name="check" size={18} />{proposal.title}</div>
        <div className="sub">{proposal.benefit}</div>
      </div>
      {proposal.needsApproval && (waiting
        ? <div className="weekly-note"><Icon name="alert" size={14} />頼んだ人の返事を待っています。OKが出るまで、申し込みなどは待ってください</div>
        : <p className="chore-ok"><Icon name="check" size={16} />頼んだ人のOKが出ています</p>)}
      {proposal.steps.length > 0 && (
        <>
          <p className="chore-steps-title">最初に1回だけやること</p>
          <ol className="chore-steps">{proposal.steps.map((s) => <li key={s}>{s}</li>)}</ol>
        </>
      )}
      <div className="row">
        {!waiting && <button type="button" onClick={() => void onDone()}>切り替え終わった</button>}
        <button type="button" className="secondary" onClick={() => void onBack()}>ほかの案にする</button>
      </div>
    </>
  )
}

/** 毎月決まった報酬の額。会社管理者だけが入れられる */
function RewardSetting({ reward, onSaved }: { reward: number | null; onSaved: (amount: number | null) => void }) {
  const { company } = useSession()
  const toast = useToast()
  const [amount, setAmount] = useState(reward ? String(reward) : '')
  if (company?.role !== 'ADMIN') return null

  const save = async (e: FormEvent) => {
    e.preventDefault()
    try {
      const saved = await api.saveMonthlyReward(Number(amount) || null)
      onSaved(saved.amount)
      toast('success', saved.amount ? '報酬の額を保存しました' : '報酬の表示を消しました')
    } catch (err) {
      toast('error', errorText(err))
    }
  }
  return (
    <details className="card more">
      <summary>毎月の報酬の表示（会社管理者だけに見えます）</summary>
      <form className="form-stack" onSubmit={save}>
        <p className="hint">額を入れると、この画面に「早く終わっても、報酬は月○円のまま」と出ます。空にすると出ません。支払いや帳簿には影響しません。</p>
        <label><span>毎月の報酬</span><AmountInput value={amount} onChange={setAmount} /></label>
        <div><button type="submit" className="secondary">保存</button></div>
      </form>
    </details>
  )
}

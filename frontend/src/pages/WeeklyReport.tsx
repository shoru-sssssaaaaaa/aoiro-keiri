import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError, today, yen, type Chore, type Invoice, type WeeklyReport as Report } from '../api'
import Icon, { type IconName } from '../components/Icon'
import { useToast } from '../components/Toast'
import WeeklyTabs from '../components/WeeklyTabs'
import { useSession } from '../session'
import { choresToAnswer, chosenProposal, dueLabel, invoicesToAnswer, invoicesToSend, nextInvoiceDrafts } from '../weekly'

const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : (err as Error).message)
const date = (s: string) => s.replaceAll('-', '/')

/** 今週の報告。頼んだ人が見る画面。結果と、決めてほしいことだけを出す（作業にかかった時間は出さない） */
export default function WeeklyReport() {
  const toast = useToast()
  const { company } = useSession()
  const isAdmin = company?.role === 'ADMIN'
  const [data, setData] = useState<{ report: Report; invoices: Invoice[]; chores: Chore[] }>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  const load = useCallback(
    () => Promise.all([api.weeklyReport(), api.invoices(), api.chores()])
      .then(([report, invoices, chores]) => { setData({ report, invoices, chores }); setError('') }, (e) => setError(errorText(e))),
    [],
  )
  useEffect(() => {
    void load()
  }, [load])

  const act = async (action: () => Promise<unknown>, message: string, undo?: () => Promise<unknown>) => {
    setBusy(true)
    try {
      await action()
      toast('success', message, undo && { label: '取り消す', run: () => void undo().then(load, (e) => toast('error', errorText(e))) })
    } catch (err) {
      toast('error', errorText(err))
    } finally {
      await load()
      setBusy(false)
    }
  }

  const head = (
    <>
      <WeeklyTabs />
      <div className="page-head">
        <div>
          <h2>今週の報告</h2>
          <p>この7日間の結果です</p>
        </div>
      </div>
      {error && <div className="notice error" role="alert"><Icon name="alert" size={18} />{error}</div>}
    </>
  )
  if (!data) return <section className="weekly">{head}{!error && <p className="hint">読み込み中…</p>}</section>

  const { report, invoices, chores } = data
  const now = today()
  const drafts = nextInvoiceDrafts(invoices, now).length
  const toSend = invoicesToSend(invoices).length
  const left = [
    report.receiptsWaiting > 0 && `レシートの確認 ${report.receiptsWaiting}件`,
    drafts > 0 && `請求書の下書き ${drafts}件`,
    toSend > 0 && `請求書を送る ${toSend}件`,
  ].filter(Boolean)
  const invoiceQuestions = invoicesToAnswer(invoices)
  const choreQuestions = choresToAnswer(chores)
  const questions = invoiceQuestions.length + choreQuestions.length

  return (
    <section className="weekly">
      {head}
      <div className="card">
        <ResultRow icon="calc" title="経理" done={left.length === 0}
          detail={left.length > 0 ? `残り: ${left.join('、')}` : report.receiptsDone > 0 ? `レシート${report.receiptsDone}件を登録しました` : '残っているものはありません'} />
        <ResultRow icon="cart" title="備品の購入" done={report.toBuy.length === 0}
          detail={report.toBuy.length > 0 ? `これから買う物: ${report.toBuy.join('、')}` : report.bought.length > 0 ? `買った物: ${report.bought.join('、')}` : '買う物はありませんでした'} />
      </div>

      <div className="card">
        <div className="weekly-card-head">
          <span className="weekly-icon"><Icon name="help" /></span>
          <div>
            <h3>決めてほしいこと {questions}件</h3>
            <p className="hint">{questions === 0 ? '今はありません' : isAdmin ? '答えると、担当の人の画面に伝わります' : '会社管理者の返事を待っています'}</p>
          </div>
        </div>
        {invoiceQuestions.map((i) => (
          <Question key={i.id} title="請求書を送ってよいですか？" detail={<>{i.input.clientName} {i.input.clientHonorific}　<strong>{yen(i.totals.billed)}</strong></>}
            sub={[i.input.title, i.input.items.map((x) => x.name).join('、'), `発行日 ${date(i.input.issueDate)}`]}
            links={<>
              <Link to={`/invoices/${i.id}`}>内容を見る・直す</Link>
              {isAdmin && <button type="button" className="link" disabled={busy} onClick={() => void act(() => api.markInvoiceSent(i, true), '送ったことにしました', () => api.markInvoiceSent(i, false))}>もう送った</button>}
            </>}>
            {isAdmin
              ? <button type="button" className="small" disabled={busy} onClick={() => void act(() => api.approveInvoice(i, true), '「送ってOK」と伝えました', () => api.approveInvoice(i, false))}>送ってOK</button>
              : <span className="badge warn">回答待ち</span>}
          </Question>
        ))}
        {choreQuestions.map((c) => {
          const p = chosenProposal(c)!
          return (
            <Question key={c.id} title={`「${p.title}」を始めてよいですか？`} detail={p.benefit} sub={[`減らしたい作業: ${c.body}`]}
              list={p.steps}
              links={isAdmin && <button type="button" className="link" disabled={busy} onClick={() => void act(() => api.answerChore(c.id, p.title, false), '見送ると伝えました')}>今回は見送る</button>}>
              {isAdmin
                ? <button type="button" className="small" disabled={busy} onClick={() => void act(() => api.answerChore(c.id, p.title, true), '「始めてOK」と伝えました')}>始めてOK</button>
                : <span className="badge warn">回答待ち</span>}
            </Question>
          )
        })}
      </div>

      {report.deadlines.length > 0 && (
        <div className="card">
          <div className="weekly-card-head">
            <span className="weekly-icon"><Icon name="calendar" /></span>
            <div><h3>期限が近い用事</h3><p className="hint">終わったら「済ませた」を押すと、消えます</p></div>
          </div>
          {report.deadlines.map((e) => (
            <Question key={e.id} title={e.title} sub={[date(e.dueOn!), dueLabel(e.dueOn!, now), e.note]}
              links={e.url && <a href={e.url} target="_blank" rel="noopener noreferrer">ページを開く</a>}>
              <button type="button" className="secondary small" disabled={busy} onClick={() => void act(() => api.settleErrand(e.id), `「${e.title}」を済ませました`, () => api.unsettleErrand(e.id))}>済ませた</button>
            </Question>
          ))}
        </div>
      )}
    </section>
  )
}

function ResultRow({ icon, title, detail, done }: { icon: IconName; title: string; detail: string; done: boolean }) {
  return (
    <div className="weekly-row">
      <span className="weekly-icon"><Icon name={icon} /></span>
      <div className="weekly-main"><div className="title">{title}</div><div className="sub"><span>{detail}</span></div></div>
      {done ? <span className="badge good">完了</span> : <span className="badge">進行中</span>}
    </div>
  )
}

function Question({ title, detail, sub, list, links, children }: {
  title: string
  detail?: ReactNode
  sub: (string | null | undefined)[]
  list?: string[]
  links?: ReactNode
  children: ReactNode
}) {
  return (
    <div className="weekly-row">
      <div className="weekly-main">
        <div className="title">{title}</div>
        {detail && <div>{detail}</div>}
        <div className="sub">{sub.filter(Boolean).map((s) => <span key={s}>{s}</span>)}</div>
        {list && list.length > 0 && <ol className="chore-steps">{list.map((s) => <li key={s}>{s}</li>)}</ol>}
        <div className="weekly-links">{links}</div>
      </div>
      {children}
    </div>
  )
}

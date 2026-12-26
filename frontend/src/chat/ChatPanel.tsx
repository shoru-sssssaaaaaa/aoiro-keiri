import { useCallback, useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react'
import { openChat } from '../api'
import Icon from '../components/Icon'
import RichText from './RichText'
import { readEvents, toMessages, type Answer, type Turn } from './stream'
import './chat.css'

const EXAMPLES = ['レシートのない支払いは、どう登録する？', '自宅の家賃は経費にできる？', 'ふるさと納税はどこに入力する？']
const MAX_LENGTH = 2000
/** 日本語の変換中か。Safari は変換を決める Enter で isComposing が false になるので、keyCode も見る */
const converting = (e: KeyboardEvent) => e.nativeEvent.isComposing || e.nativeEvent.keyCode === 229
const THINKING = '考えています…'

/** 画面の右側に開く「AIに質問」。閉じても会話は残り、ログアウトか再読み込みで消える */
export default function ChatPanel({ open, screen, onClose }: { open: boolean; screen: string; onClose: () => void }) {
  const [turns, setTurns] = useState<Turn[]>([])
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const abort = useRef<AbortController | null>(null)
  const nextId = useRef(1)
  const input = useRef<HTMLTextAreaElement>(null)
  const log = useRef<HTMLDivElement>(null)
  /** いちばん下を見ているときだけ、答えの続きに合わせて送る（読み返しているときは動かさない） */
  const follow = useRef(true)

  useEffect(() => { if (open) input.current?.focus() }, [open])
  useEffect(() => () => abort.current?.abort(), [])
  useEffect(() => {
    if (follow.current && log.current) log.current.scrollTop = log.current.scrollHeight
  }, [turns, open])

  const ask = useCallback(async (question: string, previous: Turn[]) => {
    const id = nextId.current++
    const update = (change: (t: Turn) => Partial<Turn>) => setTurns((ts) => ts.map((t) => (t.id === id ? { ...t, ...change(t) } : t)))
    const controller = new AbortController()
    abort.current = controller
    follow.current = true
    setBusy(true)
    setTurns([...previous, { id, question, partial: '', status: THINKING }])
    try {
      let finished = false
      for await (const e of readEvents(await openChat(toMessages(previous, question), screen, controller.signal))) {
        if (e.type === 'status') update(() => ({ status: e.text }))
        else if (e.type === 'delta') update((t) => ({ partial: t.partial + e.text }))
        else if (e.type === 'clear') update(() => ({ partial: '' }))
        else if (e.type === 'error') throw new Error(e.message)
        else if (e.type === 'done') {
          finished = true
          update(() => ({ answer: { text: e.text, manual: e.manual, web: e.web } }))
        }
      }
      if (!finished) throw new Error('途中で接続が切れました。もう一度聞いてください')
    } catch (e) {
      update(() => ({
        error: controller.signal.aborted ? '途中で止めました'
          : e instanceof TypeError ? '接続できませんでした。インターネットにつながっているか確かめてください'
          : e instanceof Error ? e.message : String(e),
      }))
    } finally {
      if (abort.current === controller) {
        abort.current = null
        setBusy(false)
      }
    }
  }, [screen])

  const submit = (e?: FormEvent) => {
    e?.preventDefault()
    const question = text.trim()
    if (!question || busy) return
    setText('')
    ask(question, turns)
  }

  const onKeyDown = (e: KeyboardEvent) => {
    // 日本語の変換を決める Enter では送らない。スマホの Enter は改行にする
    if (e.key !== 'Enter' || e.shiftKey || converting(e) || window.matchMedia('(pointer: coarse)').matches) return
    e.preventDefault()
    submit()
  }

  return (
    <aside className="chat-panel no-print" hidden={!open} aria-label="AIに質問" onKeyDown={(e) => { if (e.key === 'Escape' && !converting(e)) onClose() }}>
      <div className="chat-head">
        <strong><Icon name="chat" size={18} />AIに質問</strong>
        {turns.length > 0 && (
          <button type="button" className="secondary small" onClick={() => { abort.current?.abort(); setTurns([]); input.current?.focus() }}>新しい会話</button>
        )}
        <button type="button" className="icon-button" aria-label="AIに質問を閉じる" onClick={onClose}><Icon name="close" /></button>
      </div>

      <div className="chat-log" ref={log} onScroll={(e) => {
        const el = e.currentTarget
        follow.current = el.scrollHeight - el.scrollTop - el.clientHeight < 40
      }}>
        {turns.length === 0 && (
          <div className="chat-intro">
            <p>アプリの使い方や、経理・確定申告のことを、ふだんの言葉で聞いてください。まず使い方マニュアルを調べ、載っていなければインターネットなどで調べて答えます。</p>
            {EXAMPLES.map((q) => <button key={q} type="button" className="secondary" onClick={() => ask(q, [])}>{q}</button>)}
          </div>
        )}
        {turns.map((t, i) => (
          <div key={t.id} className="chat-turn">
            <p className="chat-question">{t.question}</p>
            <div className="chat-answer">
              {(t.answer?.text ?? t.partial) && <RichText text={t.answer?.text ?? t.partial} />}
              {t.answer && <Sources answer={t.answer} />}
              {!t.answer && !t.error && <p className="chat-status" role="status">{t.status}</p>}
              {t.error && (
                <p className="chat-error" role="alert">
                  {t.error}
                  {i === turns.length - 1 && !busy && <button type="button" className="secondary small" onClick={() => ask(t.question, turns.slice(0, -1))}>もう一度聞く</button>}
                </p>
              )}
            </div>
          </div>
        ))}
      </div>

      <form className="chat-form" onSubmit={submit}>
        <textarea ref={input} rows={2} value={text} maxLength={MAX_LENGTH} placeholder="質問を入力" aria-label="質問" onChange={(e) => setText(e.target.value)} onKeyDown={onKeyDown} />
        {busy
          ? <button type="button" className="secondary" onClick={() => abort.current?.abort()}>止める</button>
          : <button type="submit" disabled={!text.trim()} aria-label="送る"><Icon name="send" /></button>}
        <p className="hint">質問と、開いている画面の名前だけをAIに送ります。帳簿の中身は送りません。答えはまちがうことがあります。</p>
      </form>
    </aside>
  )
}

/** 答えのもとにした情報 */
function Sources({ answer }: { answer: Answer }) {
  const { manual, web } = answer
  if (manual.length === 0 && web.length === 0) return <p className="chat-basis">この答えには、もとにした情報の表示がありません。大事なことは、マニュアルや公的なサイトで確かめてください</p>
  return (
    <div className="chat-sources">
      {manual.length > 0 && (
        <div>
          <strong><Icon name="book" size={15} />使い方マニュアル</strong>
          <ul>{manual.map((m) => <li key={m.id}><a href={`/manual#${encodeURIComponent(m.id)}`} target="_blank" rel="noopener">{m.title}</a>{m.chapter && <small>{m.chapter}</small>}</li>)}</ul>
        </div>
      )}
      {web.length > 0 && (
        <div>
          <strong><Icon name="external" size={15} />インターネット</strong>
          <ul>{web.map((w, i) => <li key={w.url}>※{i + 1} <a href={w.url} target="_blank" rel="noopener noreferrer">{w.title}</a><small>{hostOf(w.url)}</small></li>)}</ul>
        </div>
      )}
    </div>
  )
}

const hostOf = (url: string) => {
  try {
    return new URL(url).hostname
  } catch {
    return ''
  }
}

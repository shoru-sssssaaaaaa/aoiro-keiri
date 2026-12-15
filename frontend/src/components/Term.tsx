import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router-dom'
import { GLOSSARY } from '../help/glossary'

/** ツールチップの表示位置。画面の端ではみ出さないよう、開くときに計算する */
function usePopover() {
  const [open, setOpen] = useState(false)
  const [pos, setPos] = useState<{ left: number; top: number; above: boolean }>()
  const anchor = useRef<HTMLButtonElement>(null)
  const pop = useRef<HTMLDivElement>(null)
  // マウスを外したときに閉じる（タップで開いたときは閉じない）
  const pinned = useRef(false)

  useLayoutEffect(() => {
    if (!open || !anchor.current || !pop.current) return
    const a = anchor.current.getBoundingClientRect()
    const p = pop.current.getBoundingClientRect()
    const margin = 8
    const left = Math.min(Math.max(margin, a.left + a.width / 2 - p.width / 2), window.innerWidth - p.width - margin)
    const above = a.bottom + p.height + margin > window.innerHeight && a.top - p.height - margin > 0
    setPos({ left, top: above ? a.top - p.height - 6 : a.bottom + 6, above })
  }, [open])

  const close = useCallback(() => { setOpen(false); setPos(undefined); pinned.current = false }, [])

  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close()
    const onDown = (e: PointerEvent) => {
      if (!anchor.current?.contains(e.target as Node) && !pop.current?.contains(e.target as Node)) close()
    }
    window.addEventListener('keydown', onKey)
    window.addEventListener('pointerdown', onDown)
    window.addEventListener('scroll', close, true)
    window.addEventListener('resize', close)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('pointerdown', onDown)
      window.removeEventListener('scroll', close, true)
      window.removeEventListener('resize', close)
    }
  }, [open, close])

  const triggerProps = {
    ref: anchor,
    type: 'button' as const,
    'aria-expanded': open,
    onClick: (e: React.MouseEvent) => {
      e.preventDefault()
      e.stopPropagation()
      if (open && pinned.current) close()
      else { pinned.current = true; setOpen(true) }
    },
    onMouseEnter: () => setOpen(true),
    onMouseLeave: () => { if (!pinned.current) close() },
    onFocus: () => setOpen(true),
    onBlur: (e: React.FocusEvent) => { if (!pop.current?.contains(e.relatedTarget as Node)) close() },
  }
  const style = pos ? { left: pos.left, top: pos.top } : { left: 0, top: 0, visibility: 'hidden' as const }
  return { open, triggerProps, popRef: pop, style, above: pos?.above }
}

/**
 * 経理用語に説明を付ける。点線の下線と「?」が付き、マウスを乗せる・タップすると説明が出る。
 * name は help/glossary.ts の見出し語。children を渡すと表示する文字を変えられる。
 */
export function Term({ name, children }: { name: string; children?: ReactNode }) {
  const entry = GLOSSARY[name]
  const id = useId()
  const { open, triggerProps, popRef, style, above } = usePopover()
  if (!entry) return <>{children ?? name}</>
  return (
    <span className="term">
      <button {...triggerProps} className="term-trigger" aria-describedby={open ? id : undefined}>
        {children ?? name}<span className="term-mark" aria-hidden="true">?</span>
      </button>
      {open && (
        <div ref={popRef} id={id} role="tooltip" className={`term-pop${above ? ' above' : ''}`} style={style}>
          <strong>{name}<small>（{entry.reading}）</small></strong>
          <span>{entry.short}</span>
          <Link to={`/guide#${encodeURIComponent(name)}`}>用語集で見る</Link>
        </div>
      )}
    </span>
  )
}

/** 入力欄などの横に置く「?」ボタン。用語ではない操作の説明に使う */
export function Tip({ children, label = 'ヒント' }: { children: ReactNode; label?: string }) {
  const id = useId()
  const { open, triggerProps, popRef, style, above } = usePopover()
  return (
    <span className="term">
      <button {...triggerProps} className="tip-trigger" aria-label={label} aria-describedby={open ? id : undefined}>?</button>
      {open && (
        <div ref={popRef} id={id} role="tooltip" className={`term-pop${above ? ' above' : ''}`} style={style}>
          <span>{children}</span>
        </div>
      )}
    </span>
  )
}

/** 画面の上に出す「この画面でやること」。閉じると次からは小さく表示する */
export function PageGuide({ id, title = 'この画面でやること', children }: { id: string; title?: string; children: ReactNode }) {
  const key = `guide-closed:${id}`
  const [closed, setClosed] = useState(() => localStorage.getItem(key) === '1')
  const toggle = (next: boolean) => {
    setClosed(next)
    if (next) localStorage.setItem(key, '1')
    else localStorage.removeItem(key)
  }
  if (closed) {
    return <button type="button" className="guide-reopen" onClick={() => toggle(false)}>？ {title}</button>
  }
  return (
    <div className="page-guide">
      <div className="page-guide-head">
        <strong>{title}</strong>
        <button type="button" className="icon-button" onClick={() => toggle(true)} aria-label="説明を閉じる">閉じる</button>
      </div>
      <div className="page-guide-body">{children}</div>
    </div>
  )
}

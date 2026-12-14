import { useLayoutEffect, useRef, useState } from 'react'

/** 金額入力。入力中もカンマ区切りで表示し、全角数字も受け付ける */
export default function AmountInput({ value, onChange, large, id, placeholder = '0', autoFocus, allowNegative }: {
  value: string
  onChange: (digits: string) => void
  large?: boolean
  id?: string
  placeholder?: string
  autoFocus?: boolean
  /** 期首残高など、マイナスを入力できる欄 */
  allowNegative?: boolean
}) {
  const [focused, setFocused] = useState(false)
  const ref = useRef<HTMLInputElement>(null)
  // カンマを付け直してもカーソル位置を保つため、カーソルより前の数字の個数を覚えておく
  const caretDigits = useRef<number>(undefined)
  const negative = value.startsWith('-')
  const digits = negative ? value.slice(1) : value
  const display = digits === '' ? (negative ? '-' : '') : `${negative ? '-' : ''}${Number(digits).toLocaleString('ja-JP')}`

  useLayoutEffect(() => {
    const input = ref.current
    const want = caretDigits.current
    if (!input || want === undefined || document.activeElement !== input) return
    caretDigits.current = undefined
    let pos = 0
    let seen = 0
    while (pos < display.length && seen < want) {
      if (/[0-9-]/.test(display[pos])) seen++
      pos++
    }
    input.setSelectionRange(pos, pos)
  }, [display])

  const handle = (raw: string, caret: number | null) => {
    const text = raw.normalize('NFKC').replace(/[−－ー‐]/g, '-')
    const before = text.slice(0, caret ?? text.length)
    caretDigits.current = (before.match(allowNegative ? /[0-9-]/g : /[0-9]/g) ?? []).length
    const neg = allowNegative && text.trimStart().startsWith('-')
    if (neg) caretDigits.current = Math.max(1, caretDigits.current - (before.match(/-/g) ?? []).length + 1)
    const d = text.replace(/[^0-9]/g, '').replace(/^0+(?=\d)/, '').slice(0, 12)
    onChange(neg ? `-${d}` : d)
  }

  return (
    <div className={`amount-input ${large ? 'large' : ''} ${focused ? 'focused' : ''}`}>
      <span className="yen-mark">¥</span>
      <input
        ref={ref}
        id={id}
        inputMode={allowNegative ? 'text' : 'numeric'}
        autoComplete="off"
        autoFocus={autoFocus}
        placeholder={placeholder}
        value={display}
        onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)}
        onChange={(e) => handle(e.target.value, e.target.selectionStart)}
      />
    </div>
  )
}

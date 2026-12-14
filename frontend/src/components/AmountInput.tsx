import { useState } from 'react'

/** 金額入力。入力中もカンマ区切りで表示し、全角数字も受け付ける */
export default function AmountInput({ value, onChange, large, id, placeholder = '0', autoFocus }: {
  value: string
  onChange: (digits: string) => void
  large?: boolean
  id?: string
  placeholder?: string
  autoFocus?: boolean
}) {
  const [focused, setFocused] = useState(false)
  const display = value === '' ? '' : Number(value).toLocaleString('ja-JP')
  return (
    <div className={`amount-input ${large ? 'large' : ''} ${focused ? 'focused' : ''}`}>
      <span className="yen-mark">¥</span>
      <input
        id={id}
        inputMode="numeric"
        autoComplete="off"
        autoFocus={autoFocus}
        placeholder={placeholder}
        value={display}
        onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)}
        onChange={(e) => onChange(e.target.value.normalize('NFKC').replace(/[^0-9]/g, '').replace(/^0+(?=\d)/, '').slice(0, 12))}
      />
    </div>
  )
}

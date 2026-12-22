import { useState } from 'react'
import { yen } from '../api'
import { OTHER_KEY, percent, type Breakdown } from '../journalBreakdown'

const SIZE = 220
const C = SIZE / 2
const OUTER = 104
const INNER = 68

const point = (r: number, turn: number) => {
  const a = turn * 2 * Math.PI - Math.PI / 2
  return `${C + r * Math.cos(a)},${C + r * Math.sin(a)}`
}

/** 12時の位置から時計回りのドーナツの1切れ */
function arc(from: number, to: number) {
  // 1周ちょうどの円弧は描けないので、半分ずつに分ける
  if (to - from > 0.9999) return `${ring(OUTER, 1)}${ring(INNER, 0)}`
  const large = to - from > 0.5 ? 1 : 0
  return `M${point(OUTER, from)}A${OUTER},${OUTER} 0 ${large} 1 ${point(OUTER, to)}L${point(INNER, to)}A${INNER},${INNER} 0 ${large} 0 ${point(INNER, from)}Z`
}
const ring = (r: number, sweep: 0 | 1) => `M${C},${C - r}A${r},${r} 0 1 ${sweep} ${C},${C + r}A${r},${r} 0 1 ${sweep} ${C},${C - r}Z`

const color = (slot: number) => (slot === 0 ? 'var(--cat-other)' : `var(--cat-${slot})`)

interface Props {
  data: Breakdown
  /** 真ん中に出す合計の名前 */
  totalLabel: string
  selected?: string
  /** 科目を押したとき（下の一覧の絞り込み）。なければ見るだけ */
  onSelect?: (key: string) => void
}

/** 内訳の円グラフと、割合・金額の一覧。色だけに頼らず一覧でも読める */
export default function BreakdownChart({ data, totalLabel, selected, onSelect }: Props) {
  const [hover, setHover] = useState<string>()
  const [open, setOpen] = useState(false)
  const inOthers = data.others.some((o) => o.key === selected)
  const focus = hover ?? (inOthers ? OTHER_KEY : selected)
  const focused = data.slices.find((s) => s.key === focus)
  // 「その他」の中の科目を選んでいる間は開いたままにする
  const expanded = open || inOthers
  const press = (key: string) => (key === OTHER_KEY ? setOpen(!expanded) : onSelect?.(key))
  const whole = data.slices.reduce((s, x) => s + x.amount, 0)
  const starts = data.slices.map((_, i) => data.slices.slice(0, i).reduce((s, x) => s + x.ratio, 0))

  const row = (key: string, label: string, ratio: number, amount: number, slot: number, sub = false) => {
    const isOther = key === OTHER_KEY
    const inner = (
      <>
        <i style={{ background: color(slot) }} />
        <span className="name">{label}{isOther && <span className="toggle">{expanded ? '閉じる' : '開く'}</span>}</span>
        <span className="pct">{percent(ratio)}</span>
        <span className="amt">{yen(amount)}</span>
      </>
    )
    const className = `breakdown-row ${sub ? 'sub' : ''} ${key === selected ? 'active' : ''}`
    const events = { onMouseEnter: () => setHover(sub ? OTHER_KEY : key), onMouseLeave: () => setHover(undefined) }
    return (
      <li key={key}>
        {isOther || onSelect
          ? <button type="button" className={className} {...events} onClick={() => press(key)}
              {...(isOther ? { 'aria-expanded': expanded } : { 'aria-pressed': key === selected })}>{inner}</button>
          : <div className={className} {...events}>{inner}</div>}
      </li>
    )
  }

  return (
    <div className="breakdown">
      <div className="donut">
        <svg viewBox={`0 0 ${SIZE} ${SIZE}`} role="img" aria-label={`${totalLabel} ${yen(data.total)} の内訳の円グラフ。割合と金額は一覧にもあります`}>
          {data.slices.map((s, i) => (
            <path key={s.key} d={arc(starts[i], starts[i] + s.ratio)} fill={color(s.slot)} fillRule="evenodd"
              opacity={focus === undefined || focused === undefined || focus === s.key ? 1 : 0.35}
              style={{ cursor: onSelect || s.key === OTHER_KEY ? 'pointer' : undefined }}
              onMouseEnter={() => setHover(s.key)} onMouseLeave={() => setHover(undefined)} onClick={() => press(s.key)} />
          ))}
        </svg>
        <div className="donut-center">
          <span className="label">{focused ? focused.label : totalLabel}</span>
          <strong>{yen(focused ? focused.amount : data.total)}</strong>
          {focused && <span className="label">{percent(focused.ratio)}</span>}
        </div>
      </div>
      <ul className="breakdown-list">
        {data.slices.map((s) => row(s.key, s.label, s.ratio, s.amount, s.slot))}
        {expanded && data.others.map((o) => row(o.key, o.label, o.amount / whole, o.amount, 0, true))}
      </ul>
      {data.negatives.length > 0 && (
        <p className="hint breakdown-note">
          {data.negatives.map((n) => `${n.label} ${yen(n.amount)}`).join('、')} は、返金や家事按分などで差し引きマイナスのため円グラフには入っていません（合計には含みます）。
        </p>
      )}
    </div>
  )
}

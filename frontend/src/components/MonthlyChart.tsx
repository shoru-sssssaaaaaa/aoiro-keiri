import { useState } from 'react'
import { yen } from '../api'

export interface MonthlyPoint {
  month: number
  sales: number
  expenses: number
}

const W = 640
const H = 220
const PAD = { top: 12, right: 8, bottom: 26, left: 44 }

/** 目盛りを 1・2・5 系のきりの良い値にする */
function niceMax(v: number) {
  if (v <= 0) return 10000
  const exp = Math.pow(10, Math.floor(Math.log10(v)))
  const f = v / exp
  return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * exp
}

const shortYen = (v: number) => (v >= 10000 ? `${(v / 10000).toLocaleString('ja-JP')}万` : v.toLocaleString('ja-JP'))

/** 上端だけ角丸（4px）で、下端は基線にそろえた棒 */
function bar(x: number, y: number, w: number, h: number) {
  if (h <= 0) return ''
  const r = Math.min(4, w / 2, h)
  return `M${x},${y + h}V${y + r}Q${x},${y} ${x + r},${y}H${x + w - r}Q${x + w},${y} ${x + w},${y + r}V${y + h}Z`
}

/** 月別の売上と経費（2系列の棒グラフ）。ホバーで金額、表でも確認できる */
export default function MonthlyChart({ data }: { data: MonthlyPoint[] }) {
  const [hover, setHover] = useState<number>()
  const [asTable, setAsTable] = useState(false)
  const max = niceMax(Math.max(...data.map((d) => Math.max(d.sales, d.expenses))))
  const plotW = W - PAD.left - PAD.right
  const plotH = H - PAD.top - PAD.bottom
  const slot = plotW / 12
  const barW = Math.min(16, (slot - 10) / 2)
  const y = (v: number) => PAD.top + plotH - (v / max) * plotH
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((t) => t * max)
  const hovered = hover !== undefined ? data[hover] : undefined

  return (
    <div>
      <div className="row" style={{ justifyContent: 'space-between' }}>
        <div className="legend">
          <span><i style={{ background: 'var(--series-1)' }} />売上</span>
          <span><i style={{ background: 'var(--series-2)' }} />経費</span>
        </div>
        <button type="button" className="chip" onClick={() => setAsTable(!asTable)}>{asTable ? 'グラフで見る' : '表で見る'}</button>
      </div>
      {asTable ? (
        <div className="table-wrap">
          <table>
            <thead><tr><th>月</th><th className="num">売上</th><th className="num">経費</th><th className="num">差引</th></tr></thead>
            <tbody>
              {data.map((d) => (
                <tr key={d.month}><td>{d.month}月</td><td className="num">{yen(d.sales)}</td><td className="num">{yen(d.expenses)}</td><td className="num">{yen(d.sales - d.expenses)}</td></tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <div className="chart" onMouseLeave={() => setHover(undefined)}>
          <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label="月別の売上と経費のグラフ">
            {ticks.map((t) => (
              <g key={t}>
                <line className="gridline" x1={PAD.left} x2={W - PAD.right} y1={y(t)} y2={y(t)} />
                <text className="axis-label" x={PAD.left - 6} y={y(t) + 4} textAnchor="end">{shortYen(t)}</text>
              </g>
            ))}
            {data.map((d, i) => {
              const cx = PAD.left + slot * i + slot / 2
              return (
                <g key={d.month} opacity={hover === undefined || hover === i ? 1 : 0.45}>
                  <path d={bar(cx - barW - 1, y(d.sales), barW, y(0) - y(d.sales))} fill="var(--series-1)" />
                  <path d={bar(cx + 1, y(d.expenses), barW, y(0) - y(d.expenses))} fill="var(--series-2)" />
                  <text className="axis-label" x={cx} y={H - 8} textAnchor="middle">{d.month}月</text>
                  {/* ヒット領域は月の幅いっぱい */}
                  <rect x={cx - slot / 2} y={PAD.top} width={slot} height={plotH} fill="transparent"
                    onMouseEnter={() => setHover(i)} onClick={() => setHover(i)} />
                </g>
              )
            })}
          </svg>
          {hovered && hover !== undefined && (
            <div className="tooltip" style={{
              left: `${((PAD.left + slot * hover + slot / 2) / W) * 100}%`,
              top: `${(y(Math.max(hovered.sales, hovered.expenses)) / H) * 100}%`,
              transform: `translate(${hover < 2 ? '-15%' : hover > 9 ? '-85%' : '-50%'}, calc(-100% - 6px))`,
            }}>
              <strong>{hovered.month}月</strong>
              <div><span>売上</span><span>{yen(hovered.sales)}</span></div>
              <div><span>経費</span><span>{yen(hovered.expenses)}</span></div>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

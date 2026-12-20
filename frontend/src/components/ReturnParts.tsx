import type { ReactNode } from 'react'
import { Link } from 'react-router-dom'
import { yen, type ReturnCheck } from '../api'
import Icon from './Icon'

const CHECK_ICON: Record<ReturnCheck['level'], { icon: 'check' | 'alert' | 'help'; cls: string; label: string }> = {
  OK: { icon: 'check', cls: 'good', label: 'OK' },
  WARN: { icon: 'alert', cls: 'warn', label: '要確認' },
  ERROR: { icon: 'alert', cls: 'bad', label: '要対応' },
  INFO: { icon: 'help', cls: 'info', label: 'お知らせ' },
}

export function Checks({ checks }: { checks: ReturnCheck[] }) {
  const order: ReturnCheck['level'][] = ['ERROR', 'WARN', 'INFO', 'OK']
  const sorted = [...checks].sort((a, b) => order.indexOf(a.level) - order.indexOf(b.level))
  return (
    <div className="card">
      <h3>提出前チェック</h3>
      <ul className="check-list">
        {sorted.map((c) => {
          const m = CHECK_ICON[c.level]
          return (
            <li key={c.title} className={m.cls}>
              <Icon name={m.icon} size={18} />
              <div>
                <strong>{c.title}</strong>
                {c.detail && <div className="hint" style={{ margin: 0 }}>{c.detail}</div>}
              </div>
              {c.link && (c.link.startsWith('#')
                ? <a className="chip" href={c.link}>入力する</a>
                : <Link className="chip" to={c.link}>開く</Link>)}
            </li>
          )
        })}
      </ul>
    </div>
  )
}

export function Row({ no, label, value, total, children }: { no?: string; label: ReactNode; value: number; total?: boolean; children?: ReactNode }) {
  return (
    <tr className={total ? 'total' : undefined}>
      <td>{no && <span className="badge" style={{ marginLeft: 0, marginRight: '0.4rem' }}>{no}</span>}{label}{children}</td>
      <td className="num">{yen(value)}</td>
    </tr>
  )
}


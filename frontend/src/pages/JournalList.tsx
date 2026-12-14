import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, yen, type JournalEntry } from '../api'
import YearSelect from './YearSelect'

export default function JournalList() {
  const [year, setYear] = useState(() => new Date().getFullYear())
  const [entries, setEntries] = useState<JournalEntry[]>([])
  const [error, setError] = useState('')

  const load = useCallback(() => {
    api.journalEntries(year).then(setEntries).catch((e) => setError(e.message))
  }, [year])
  useEffect(load, [load])

  const remove = async (e: JournalEntry) => {
    if (!window.confirm(`${e.entryDate} の仕訳を削除しますか？（削除の履歴は残ります）`)) return
    try {
      await api.deleteEntry(e.id, e.version)
      load()
    } catch (err) {
      setError(String(err))
    }
  }

  return (
    <section>
      <div className="toolbar"><YearSelect year={year} onChange={setYear} /><span>{entries.length} 件</span><Link className="button" to="/journal/new">仕訳を入力</Link></div>
      {error && <p className="error">{error}</p>}
      <table>
        <thead>
          <tr><th>日付</th><th>借方</th><th>貸方</th><th className="num">金額</th><th>取引先・摘要</th><th>証憑</th><th></th></tr>
        </thead>
        <tbody>
          {entries.map((e) => {
            const debit = e.lines.filter((l) => l.side === 'D')
            const credit = e.lines.filter((l) => l.side === 'C')
            return (
              <tr key={e.id}>
                <td>{e.entryDate}</td>
                <td>{debit.map((l) => l.accountName).join('、')}</td>
                <td>{credit.map((l) => l.accountName).join('、')}</td>
                <td className="num">{yen(debit.reduce((s, l) => s + l.amount, 0))}</td>
                <td>{[e.partner, e.description].filter(Boolean).join(' / ')}</td>
                <td>{e.receiptIds.map((id) => <a key={id} href={api.receiptFileUrl(id)} target="_blank" rel="noreferrer">📎</a>)}</td>
                <td className="actions"><Link to={`/journal/${e.id}`}>{e.kind === 'NORMAL' ? '訂正' : '詳細'}</Link> <button className="link" onClick={() => remove(e)}>削除</button></td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </section>
  )
}

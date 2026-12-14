import { useEffect, useMemo, useState } from 'react'
import { api, ApiError, yen, type Account } from '../api'

const EXCLUDED = ['190', '290'] // 事業主貸・事業主借は期首に 0 へ戻る

/** 期首残高（1月1日）。元入金は資産 − 負債で自動計算 */
export default function OpeningBalances({ year, accounts, onSaved }: { year: number; accounts: Account[]; onSaved: () => void }) {
  const [values, setValues] = useState<Record<number, string>>({})
  const [message, setMessage] = useState('')
  const [saving, setSaving] = useState(false)

  const targets = useMemo(
    () => accounts.filter((a) => (a.category === 'ASSET' || a.category === 'LIABILITY') && !EXCLUDED.includes(a.code)),
    [accounts],
  )

  const fill = (list: { accountId: number; amount: number }[]) =>
    setValues(Object.fromEntries(list.map((b) => [b.accountId, String(b.amount)])))

  useEffect(() => {
    api.openingBalances(year).then(fill).catch((e) => setMessage(e.message))
  }, [year])

  const amountOf = (id: number) => Number(values[id] || 0)
  const capital = targets.reduce((s, a) => s + (a.category === 'ASSET' ? amountOf(a.id) : -amountOf(a.id)), 0)

  const carry = async () => {
    try {
      const list = await api.carryForward(year)
      fill(list)
      setMessage(list.length ? `${year - 1}年末の残高を読み込みました。確認して保存してください` : `${year - 1}年の残高がありません`)
    } catch (e) {
      setMessage(String(e))
    }
  }

  const save = async () => {
    const balances = targets.map((a) => ({ accountId: a.id, amount: amountOf(a.id) })).filter((b) => b.amount !== 0)
    if (balances.some((b) => !Number.isInteger(b.amount))) {
      setMessage('金額は円単位の整数で入力してください')
      return
    }
    setSaving(true)
    try {
      await api.saveOpening(year, balances)
      setMessage(`${year}年1月1日の期首残高を保存しました`)
      onSaved()
    } catch (e) {
      setMessage(e instanceof ApiError ? e.errors.join('\n') : String(e))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="card">
      <h2>期首残高（{year}年1月1日）</h2>
      <p className="hint">事業用の預金や未払金などの年始時点の残高です。元入金は自動で計算します。保存すると前の期首残高の仕訳は削除（履歴あり）して作り直します。</p>
      <table>
        <tbody>
          {targets.map((a) => (
            <tr key={a.id}>
              <td>{a.category === 'ASSET' ? '資産' : '負債'}</td>
              <td>{a.name}</td>
              <td className="num">
                <input className="amount" type="number" inputMode="numeric" value={values[a.id] ?? ''} placeholder="0"
                  onChange={(e) => setValues({ ...values, [a.id]: e.target.value })} />
              </td>
            </tr>
          ))}
          <tr className="total"><td>資本</td><td>元入金</td><td className="num">{yen(capital)}</td></tr>
        </tbody>
      </table>
      <div className="row">
        <button type="button" className="secondary" onClick={carry}>前年から繰り越す</button>
        <button type="button" onClick={save} disabled={saving}>{saving ? '保存中…' : '保存'}</button>
      </div>
      {message && <p className="info">{message}</p>}
    </div>
  )
}

import { useEffect, useState } from 'react'
import { api, yen, type ConsumptionTaxResult, type ProfitAndLoss, type TrialBalanceRow } from '../api'
import YearSelect from './YearSelect'

const CATEGORY_LABEL: Record<string, string> = {
  ASSET: '資産', LIABILITY: '負債', EQUITY: '資本', REVENUE: '収益', EXPENSE: '費用',
}

const defaultTaxMethod = (year: number) => (year >= 2027 ? 'SPECIAL_30' : 'SPECIAL_20')

export default function Reports() {
  const [year, setYear] = useState(() => new Date().getFullYear())
  const [pl, setPl] = useState<ProfitAndLoss>()
  const [tb, setTb] = useState<TrialBalanceRow[]>([])
  const [tax, setTax] = useState<ConsumptionTaxResult>()
  // 選んだ年に合う特例を初期値にする（令和8年分まで2割、令和9・10年分は3割）
  const [taxMethodChoice, setTaxMethodChoice] = useState<{ year: number; method: string }>()
  const taxMethod = taxMethodChoice?.year === year ? taxMethodChoice.method : defaultTaxMethod(year)
  const setTaxMethod = (method: string) => setTaxMethodChoice({ year, method })
  const [error, setError] = useState('')

  useEffect(() => {
    setError('')
    Promise.all([api.profitAndLoss(year), api.trialBalance(year)])
      .then(([p, t]) => { setPl(p); setTb(t) })
      .catch((e) => setError(e.message))
  }, [year])

  useEffect(() => {
    api.consumptionTax(year, taxMethod).then(setTax).catch((e) => setError(e.message))
  }, [year, taxMethod])

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>集計</h2>
          <p>損益・消費税・試算表を年ごとに確認できます</p>
        </div>
        <div style={{ minWidth: 220 }}><YearSelect year={year} onChange={setYear} /></div>
      </div>
      {error && <p className="error">{error}</p>}

      {pl && (
        <div className="card">
          <h2>損益計算書（青色申告決算書 1ページ目）</h2>
          <table>
            <tbody>
              {pl.revenue.filter((r) => r.balance !== 0).map((r) => <tr key={r.accountId}><td>{r.name}</td><td className="num">{yen(r.balance)}</td></tr>)}
              <tr className="total"><td>収入合計</td><td className="num">{yen(pl.totalRevenue)}</td></tr>
              {pl.expenses.filter((r) => r.balance !== 0).map((r) => <tr key={r.accountId}><td>{r.name}</td><td className="num">{yen(r.balance)}</td></tr>)}
              <tr className="total"><td>経費合計</td><td className="num">{yen(pl.totalExpenses)}</td></tr>
              <tr className="total"><td>青色申告特別控除前の所得金額</td><td className="num">{yen(pl.incomeBeforeBlueDeduction)}</td></tr>
            </tbody>
          </table>
        </div>
      )}

      {tax && (
        <div className="card">
          <h2>消費税（概算）</h2>
          <label className="inline">
            計算方法
            <select value={taxMethod} onChange={(e) => setTaxMethod(e.target.value)}>
              <option value="SPECIAL_20">2割特例（〜令和8年分）</option>
              <option value="SPECIAL_30">3割特例（令和9・10年分）</option>
            </select>
          </label>
          <table>
            <tbody>
              <tr><td>課税標準額（10%）</td><td className="num">{yen(tax.taxableBase10)}</td></tr>
              <tr><td>課税標準額（8%）</td><td className="num">{yen(tax.taxableBase8)}</td></tr>
              <tr><td>消費税額</td><td className="num">{yen(tax.nationalTaxOnSales)}</td></tr>
              <tr><td>控除対象仕入税額（特例）</td><td className="num">{yen(tax.deemedInputTax)}</td></tr>
              <tr><td>差引税額（国税）</td><td className="num">{yen(tax.nationalTaxPayable)}</td></tr>
              <tr><td>地方消費税</td><td className="num">{yen(tax.localTaxPayable)}</td></tr>
              <tr className="total"><td>納付税額</td><td className="num">{yen(tax.totalPayable)}</td></tr>
            </tbody>
          </table>
        </div>
      )}

      <div className="card">
        <h2>試算表</h2>
        <table>
          <thead><tr><th>区分</th><th>科目</th><th className="num">借方</th><th className="num">貸方</th><th className="num">残高</th></tr></thead>
          <tbody>
            {tb.filter((r) => r.debit || r.credit).map((r) => (
              <tr key={r.accountId}>
                <td>{CATEGORY_LABEL[r.category]}</td><td>{r.name}</td>
                <td className="num">{yen(r.debit)}</td><td className="num">{yen(r.credit)}</td><td className="num">{yen(r.balance)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

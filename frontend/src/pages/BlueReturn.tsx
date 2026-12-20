import { useEffect, useState } from 'react'
import { api, yen, type BlueReturnStatement } from '../api'
import YearSelect from './YearSelect'
import { Term } from '../components/Term'

const DEDUCTIONS = [
  { value: 650_000, label: '65万円（e-Tax 提出）' },
  { value: 750_000, label: '75万円（優良な電子帳簿＋e-Tax、令和9年分〜）' },
  { value: 550_000, label: '55万円（紙で提出）' },
  { value: 100_000, label: '10万円（簡易な帳簿）' },
]

/** 青色申告決算書（一般用）の4ページ分。ブラウザの印刷で PDF 保存できる */
export default function BlueReturn() {
  const [year, setYear] = useState(() => new Date().getFullYear() - (new Date().getMonth() < 6 ? 1 : 0))
  const [deduction, setDeduction] = useState(650_000)
  const [data, setData] = useState<BlueReturnStatement>()
  const [error, setError] = useState('')

  // 75万円控除は2027年分から、55万円（紙で提出）は2026年分まで
  const options = DEDUCTIONS.filter((d) => (d.value !== 750_000 || year >= 2027) && (d.value !== 550_000 || year <= 2026))
  const effectiveDeduction = options.some((d) => d.value === deduction) ? deduction : 650_000

  useEffect(() => {
    let cancelled = false
    api.blueReturn(year, effectiveDeduction)
      .then((d) => { if (!cancelled) { setData(d); setError('') } })
      .catch((e) => { if (!cancelled) { setData(undefined); setError(e.message) } })
    return () => { cancelled = true }
  }, [year, effectiveDeduction])

  const bs = data?.balanceSheet
  const balanced = bs && bs.totalAssetsClosing === bs.totalLiabilitiesAndCapitalClosing && bs.totalAssetsOpening === bs.totalLiabilitiesAndCapitalOpening

  return (
    <section className="statement">
      <div className="page-head no-print">
        <div>
          <h2>青色申告決算書</h2>
          <p>確定申告書等作成コーナーに転記する数字です。印刷して PDF 保存もできます</p>
        </div>
      </div>
      <div className="card toolbar no-print">
        <YearSelect year={year} onChange={setYear} />
        <label>
          <span><Term name="青色申告特別控除" /></span>
          <select value={effectiveDeduction} onChange={(e) => setDeduction(Number(e.target.value))}>
            {options.map((d) => <option key={d.value} value={d.value}>{d.label}</option>)}
          </select>
        </label>
        <span className="spacer" />
        <button onClick={() => window.print()}>印刷・PDF保存</button>
      </div>
      {error && <p className="error">{error}</p>}
      {data && (
        <>
          <h2 className="print-title">令和{data.year - 2018}年分 青色申告決算書（一般用）の転記用</h2>

          <div className="card page">
            <h3>1. <Term name="損益計算書" /></h3>
            <table>
              <tbody>
                <tr><td>① 売上（収入）金額（雑収入を含む）</td><td className="num">{yen(data.sales + data.miscIncome)}</td></tr>
                <tr><td>③ 仕入金額</td><td className="num">{yen(data.purchases)}</td></tr>
                <tr><td>⑦ 差引金額</td><td className="num">{yen(data.grossProfit)}</td></tr>
                {data.expenses.map((e) => <tr key={e.label}><td className="indent">{e.label}</td><td className="num">{yen(e.amount)}</td></tr>)}
                <tr className="total"><td>㉜ 経費計</td><td className="num">{yen(data.totalExpenses)}</td></tr>
                <tr className="total"><td>㊸ 青色申告特別控除前の所得金額</td><td className="num">{yen(data.incomeBeforeBlueDeduction)}</td></tr>
                <tr><td>㊹ 青色申告特別控除額</td><td className="num">{yen(data.blueDeduction)}</td></tr>
                <tr className="total"><td>㊺ 所得金額</td><td className="num">{yen(data.income)}</td></tr>
              </tbody>
            </table>
            {data.miscIncome > 0 && <p className="hint">うち雑収入 {yen(data.miscIncome)}</p>}
            <p className="hint">棚卸（期首・期末商品棚卸高）は 0 円として計算しています。</p>
          </div>

          <div className="card page">
            <h3>2. 月別売上（収入）金額及び仕入金額</h3>
            <table>
              <thead><tr><th>月</th><th className="num">売上（収入）金額</th><th className="num">仕入金額</th></tr></thead>
              <tbody>
                {data.monthly.map((m) => <tr key={m.month}><td>{m.month}月</td><td className="num">{yen(m.sales)}</td><td className="num">{yen(m.purchases)}</td></tr>)}
                <tr><td>雑収入</td><td className="num">{yen(data.miscIncome)}</td><td></td></tr>
                <tr className="total">
                  <td>計</td>
                  <td className="num">{yen(data.monthly.reduce((s, m) => s + m.sales, 0) + data.miscIncome)}</td>
                  <td className="num">{yen(data.monthly.reduce((s, m) => s + m.purchases, 0))}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div className="card page">
            <h3>3. <Term name="減価償却" />費の計算</h3>
            <table>
              <thead><tr><th>資産</th><th>取得年月</th><th className="num">取得価額</th><th>耐用年数</th><th className="num">本年分の償却費</th><th className="num">事業専用割合</th><th className="num">必要経費算入額</th><th className="num">未償却残高</th></tr></thead>
              <tbody>
                {data.depreciation.map(({ asset: a, result: r }) => (
                  <tr key={a.id}>
                    <td>{a.name}</td><td>{a.acquiredOn.slice(0, 7)}</td><td className="num">{yen(a.cost)}</td><td>{a.usefulLife}年</td>
                    <td className="num">{yen(r.depreciation)}</td><td className="num">{a.businessRatio}%</td><td className="num">{yen(r.deductible)}</td><td className="num">{yen(r.closingBookValue)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <h3><Term name="地代家賃" />の内訳</h3>
            <table>
              <thead><tr><th>支払先</th><th className="num">本年中の賃借料</th><th className="num">左のうち必要経費算入額</th></tr></thead>
              <tbody>
                {data.rent.map((r) => <tr key={r.partner}><td>{r.partner}</td><td className="num">{yen(r.total)}</td><td className="num">{yen(r.deductible)}</td></tr>)}
              </tbody>
            </table>
          </div>

          {bs && (
            <div className="card page">
              <h3>4. <Term name="貸借対照表" /></h3>
              {!balanced && <p className="error">貸借が一致していません。期首残高と仕訳を確認してください。</p>}
              <div className="bs">
                <table>
                  <thead><tr><th>資産の部</th><th className="num">1月1日（期首）</th><th className="num">12月31日（期末）</th></tr></thead>
                  <tbody>
                    {bs.assets.map((r) => <tr key={r.accountId}><td>{r.name}</td><td className="num">{yen(r.opening)}</td><td className="num">{yen(r.closing)}</td></tr>)}
                    <tr className="total"><td>合計</td><td className="num">{yen(bs.totalAssetsOpening)}</td><td className="num">{yen(bs.totalAssetsClosing)}</td></tr>
                  </tbody>
                </table>
                <table>
                  <thead><tr><th>負債・資本の部</th><th className="num">1月1日（期首）</th><th className="num">12月31日（期末）</th></tr></thead>
                  <tbody>
                    {bs.liabilities.map((r) => <tr key={r.accountId}><td>{r.name}</td><td className="num">{yen(r.opening)}</td><td className="num">{yen(r.closing)}</td></tr>)}
                    <tr><td>元入金</td><td className="num">{yen(bs.capitalOpening)}</td><td className="num">{yen(bs.capitalClosing)}</td></tr>
                    <tr><td>青色申告特別控除前の所得金額</td><td></td><td className="num">{yen(bs.incomeBeforeBlueDeduction)}</td></tr>
                    <tr className="total"><td>合計</td><td className="num">{yen(bs.totalLiabilitiesAndCapitalOpening)}</td><td className="num">{yen(bs.totalLiabilitiesAndCapitalClosing)}</td></tr>
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </>
      )}
    </section>
  )
}

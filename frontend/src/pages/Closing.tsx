import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type DepreciationRow, type FixedAsset, type HouseholdAdjustment } from '../api'
import YearSelect from './YearSelect'
import OpeningBalances from './OpeningBalances'

const METHOD_LABEL: Record<FixedAsset['method'], string> = {
  STRAIGHT_LINE: '定額法',
  LUMP_SUM_3Y: '一括償却（3年）',
  SMALL_AMOUNT: '少額特例（全額）',
}

/** 年末の決算作業: 家事按分と減価償却 */
export default function Closing() {
  const [params] = useSearchParams()
  const [year, setYear] = useState(() => Number(params.get('year')) || new Date().getFullYear())
  const [accounts, setAccounts] = useState<Account[]>([])
  const [household, setHousehold] = useState<HouseholdAdjustment[]>([])
  const [dep, setDep] = useState<DepreciationRow[]>([])
  const [message, setMessage] = useState('')
  const [creating, setCreating] = useState(false)
  const [creatingDep, setCreatingDep] = useState(false)

  const createDepreciation = async () => {
    setCreatingDep(true)
    try {
      await api.createDepreciation(year)
      setMessage(`${year}年12月31日付で減価償却費の仕訳を作成しました`)
      load()
    } catch (e) {
      fail(e)
    } finally {
      setCreatingDep(false)
    }
  }

  const load = useCallback(() => {
    Promise.all([api.accounts(), api.householdPreview(year), api.depreciation(year)])
      .then(([a, h, d]) => { setAccounts(a); setHousehold(h); setDep(d) })
      .catch((e) => setMessage(e.message))
  }, [year])
  useEffect(load, [load])

  const fail = (e: unknown) => setMessage(e instanceof ApiError ? e.errors.join('\n') : String(e))

  const saveRatio = async (a: Account, value: string) => {
    const ratio = value === '' ? null : Number(value)
    try {
      await api.setBusinessRatio(a.id, ratio)
      load()
    } catch (e) { fail(e) }
  }

  const createHousehold = async () => {
    setCreating(true)
    try {
      await api.createHousehold(year)
      setMessage(`${year}年12月31日付で家事按分の仕訳を作成しました`)
      load()
    } catch (e) {
      fail(e)
    } finally {
      setCreating(false)
    }
  }

  const [asset, setAsset] = useState({ name: '', accountId: 0, acquiredOn: today(), serviceStart: today(), cost: '', usefulLife: '4', method: 'STRAIGHT_LINE' as FixedAsset['method'], businessRatio: '100' })
  const assetAccounts = accounts.filter((a) => a.code === '110' || a.code === '111')

  const addAsset = async (e: FormEvent) => {
    e.preventDefault()
    try {
      await api.createFixedAsset({
        name: asset.name,
        accountId: asset.accountId || assetAccounts[0]?.id,
        acquiredOn: asset.acquiredOn,
        serviceStart: asset.serviceStart,
        cost: Number(asset.cost),
        usefulLife: Number(asset.usefulLife),
        method: asset.method,
        businessRatio: Number(asset.businessRatio),
        memo: null,
      })
      setAsset({ ...asset, name: '', cost: '' })
      load()
    } catch (err) { fail(err) }
  }

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>決算</h2>
          <p>年始の期首残高と、年末の家事按分・減価償却の仕訳を作ります</p>
        </div>
        <div style={{ minWidth: 220 }}><YearSelect year={year} onChange={setYear} /></div>
      </div>
      {message && <div className="notice info">{message}</div>}

      <OpeningBalances year={year} accounts={accounts} onSaved={load} />

      <div className="card">
        <h2>家事按分</h2>
        <p className="hint">事業で使う割合を科目ごとに設定すると、年末に私用分を事業主貸へ振り替える仕訳を作れます。</p>
        {(() => {
          // 自宅兼事務所でよく按分する科目を先に、ほかは折りたたむ
          const COMMON = ['516', '503', '505', '523', '504']
          const candidates = accounts.filter((a) => a.category === 'EXPENSE' && a.code !== '511')
          const row = (a: Account) => (
            <tr key={a.id}>
              <td>{a.name}{a.businessRatio !== null && a.businessRatio < 100 && <span className="badge accent">按分中</span>}</td>
              <td className="num">
                <input className="ratio" type="number" inputMode="numeric" min={0} max={100} defaultValue={a.businessRatio ?? ''} placeholder="100"
                  onBlur={(e) => e.target.value !== String(a.businessRatio ?? '') && saveRatio(a, e.target.value)} /> %
              </td>
            </tr>
          )
          const common = candidates.filter((a) => COMMON.includes(a.code) || (a.businessRatio !== null && a.businessRatio < 100))
          const others = candidates.filter((a) => !common.includes(a))
          return (
            <>
              <table>
                <thead><tr><th>科目</th><th className="num">事業で使う割合</th></tr></thead>
                <tbody>{common.map(row)}</tbody>
              </table>
              <details className="more" style={{ marginTop: '0.5rem' }}>
                <summary>ほかの科目（{others.length}）</summary>
                <table><tbody>{others.map(row)}</tbody></table>
              </details>
            </>
          )
        })()}
        {household.length > 0 && (
          <>
            <h3>{year}年の振替予定</h3>
            <table>
              <thead><tr><th>科目</th><th className="num">年間合計</th><th className="num">事業割合</th><th className="num">家事分</th></tr></thead>
              <tbody>
                {household.map((h) => (
                  <tr key={h.accountId}><td>{h.accountName}</td><td className="num">{yen(h.total)}</td><td className="num">{h.businessRatio}%</td><td className="num">{yen(h.privatePortion)}</td></tr>
                ))}
              </tbody>
            </table>
            <button onClick={createHousehold} disabled={creating}>{creating ? '作成中…' : '家事按分の仕訳を作成'}</button>
          </>
        )}
      </div>

      <div className="card">
        <h2>固定資産・減価償却（{year}年分）</h2>
        <table>
          <thead><tr><th>資産</th><th>方法</th><th className="num">取得価額</th><th className="num">本年償却費</th><th className="num">経費算入額</th><th className="num">期末残高</th></tr></thead>
          <tbody>
            {dep.map(({ asset: a, result: r }) => (
              <tr key={a.id}>
                <td>{a.name}</td><td>{METHOD_LABEL[a.method]}</td><td className="num">{yen(a.cost)}</td>
                <td className="num">{yen(r.depreciation)}</td><td className="num">{yen(r.deductible)}</td><td className="num">{yen(r.closingBookValue)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {dep.some((d) => d.result.depreciation > 0) && (
          <button onClick={createDepreciation} disabled={creatingDep}>{creatingDep ? '作成中…' : '減価償却費の仕訳を作成'}</button>
        )}
        <p className="hint">固定資産を買ったときは、取引登録ではなく仕訳で「工具器具備品 / 支払方法」と記帳してから、ここで資産を登録してください。</p>
        <form className="search" onSubmit={addAsset}>
          <label>資産名<input value={asset.name} onChange={(e) => setAsset({ ...asset, name: e.target.value })} required /></label>
          <label>科目
            <select value={asset.accountId || assetAccounts[0]?.id} onChange={(e) => setAsset({ ...asset, accountId: Number(e.target.value) })}>
              {assetAccounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
          <label>取得日<input type="date" value={asset.acquiredOn} onChange={(e) => setAsset({ ...asset, acquiredOn: e.target.value })} /></label>
          <label>使用開始日<input type="date" value={asset.serviceStart} onChange={(e) => setAsset({ ...asset, serviceStart: e.target.value })} /></label>
          <label>取得価額<input type="number" value={asset.cost} onChange={(e) => setAsset({ ...asset, cost: e.target.value })} required /></label>
          <label>耐用年数<input type="number" value={asset.usefulLife} onChange={(e) => setAsset({ ...asset, usefulLife: e.target.value })} /></label>
          <label>償却方法
            <select value={asset.method} onChange={(e) => setAsset({ ...asset, method: e.target.value as FixedAsset['method'] })}>
              {Object.entries(METHOD_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select>
          </label>
          <label>事業割合 %<input type="number" value={asset.businessRatio} onChange={(e) => setAsset({ ...asset, businessRatio: e.target.value })} /></label>
          <button type="submit">資産を登録</button>
        </form>
      </div>
    </section>
  )
}

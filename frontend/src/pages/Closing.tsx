import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type DepreciationRow, type FixedAsset, type HouseholdAdjustment } from '../api'
import YearSelect from './YearSelect'
import OpeningBalances from './OpeningBalances'
import { Term, Tip, PageGuide } from '../components/Term'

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
      <PageGuide id="closing">
        <ol>
          <li><strong>年の初め:</strong> <Term name="期首残高" />を入れます（2年目からは「前年から繰り越す」）。</li>
          <li><strong>年末:</strong> 自宅兼事務所なら<Link to={`/household?year=${year}`}>家事按分</Link>の仕訳を作ります。</li>
          <li><strong>年末:</strong> パソコンなど10万円以上の物を買っていたら、<Term name="固定資産" />として登録し、<Term name="減価償却" />の仕訳を作ります。</li>
        </ol>
      </PageGuide>
      {message && <div className="notice info">{message}</div>}

      <OpeningBalances year={year} accounts={accounts} onSaved={load} />

      <div className="card">
        <div className="card-head">
          <h2><Term name="家事按分" /></h2>
          <Link className="button secondary" to={`/household?year=${year}`}>家事按分の画面へ</Link>
        </div>
        {household.length === 0 ? (
          <p className="hint" style={{ margin: 0 }}>自宅兼事務所の家賃・管理費・電気代などがある人は、「家事按分」の画面で仕事で使う割合を設定してください。前年の決算書から読み込むこともできます。</p>
        ) : (
          <p className="hint" style={{ margin: 0 }}>
            ルール {household.length} 件 ・ {year}年の私用分 {yen(household.reduce((s, h) => s + h.privatePortion, 0))}
            （振替の仕訳は家事按分の画面で作成します）
          </p>
        )}
      </div>

      <div className="card">
        <h2><Term name="固定資産" />・<Term name="減価償却" />（{year}年分）</h2>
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
          <label><span><Term name="耐用年数" /></span><input type="number" value={asset.usefulLife} onChange={(e) => setAsset({ ...asset, usefulLife: e.target.value })} /></label>
          <label><span>償却方法<Tip label="償却方法について"><Term name="定額法" />: 毎年同じ額を経費に。<Term name="一括償却" />: 20万円未満を3年で。<Term name="少額特例" />: 40万円未満（2026年3月までに買った物は30万円未満）を、使い始めた年に全額経費に。青色申告の人だけ、年合計300万円まで。</Tip></span>
            <select value={asset.method} onChange={(e) => setAsset({ ...asset, method: e.target.value as FixedAsset['method'] })}>
              {Object.entries(METHOD_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select>
          </label>
          <label><span><Term name="事業割合" /> %</span><input type="number" value={asset.businessRatio} onChange={(e) => setAsset({ ...asset, businessRatio: e.target.value })} /></label>
          <button type="submit">資産を登録</button>
        </form>
      </div>
    </section>
  )
}

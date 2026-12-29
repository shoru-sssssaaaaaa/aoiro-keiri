import { useEffect, useState, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type TaxOutlookReport } from '../api'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { PageGuide, Term } from '../components/Term'
import { currentTaxYear } from '../deadlines'
import { blueDeductionOptions, changeText, EMPTY_FORM, hasScenario, LEVER_LABEL, signedText, toRequest, type OutlookForm } from '../taxOutlook'
import YearSelect from './YearSelect'

const errorText = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : e instanceof Error ? e.message : String(e))

/** 税金の見込みと節税シミュレーター: 今の帳簿での税額と、「もし〜したら」で変わる額。入力は保存しない */
export default function TaxOutlook() {
  const [params, setParams] = useSearchParams()
  const year = Number(params.get('year')) || currentTaxYear()
  return (
    <section>
      <div className="page-head">
        <div>
          <h2>税金の見込みと節税シミュレーター</h2>
          <p>今の帳簿だと1年分の税金がいくらになるか、何をするといくら変わるかを試せます</p>
        </div>
      </div>
      <div className="card toolbar"><YearSelect year={year} onChange={(y) => setParams({ year: String(y) }, { replace: true })} /></div>
      <Simulator key={year} year={year} onYear={(y) => setParams({ year: String(y) }, { replace: true })} />
    </section>
  )
}

function Simulator({ year, onYear }: { year: number; onYear: (y: number) => void }) {
  const [form, setForm] = useState<OutlookForm>(EMPTY_FORM)
  const [data, setData] = useState<TaxOutlookReport>()
  /** data がどの入力の答えか。入力と違うあいだは計算中 */
  const [answered, setAnswered] = useState<OutlookForm>()
  const [error, setError] = useState('')
  const set = <K extends keyof OutlookForm>(key: K, value: OutlookForm[K]) => setForm((f) => ({ ...f, [key]: value }))

  useEffect(() => {
    let cancelled = false
    // 入力の途中で何度も計算しないよう、少し待ってから送る（最初は待たない）
    const timer = setTimeout(() => {
      api.taxOutlook(year, toRequest(form))
        .then((d) => { if (!cancelled) { setData(d); setAnswered(form); setError('') } })
        .catch((e) => { if (!cancelled) setError(errorText(e)) })
    }, form === EMPTY_FORM ? 0 : 300)
    return () => { cancelled = true; clearTimeout(timer) }
  }, [year, form])

  if (!data) return error ? <div className="notice error"><Icon name="alert" size={18} />{error}</div> : <p className="hint">計算しています…</p>

  const thisYear = Number(today().slice(0, 4))
  const { base, simulated } = data
  const salaried = base.incomeTax.salaryRevenue > 0
  const changed = answered !== undefined && hasScenario(answered)
  const busy = answered !== form && !error
  const prepaid = base.incomeTax.withholdingTax + base.incomeTax.prepaidTax
  const donationLeft = Math.max(0, base.residentTax.hometownLimit - data.hometownDonated)
  // 2,000円とほぼ同じなら細かい端数は出さない
  const burden = Math.round(data.hometownBurden / 1000) * 1000
  const burdenText = burden <= 2000 ? '自己負担がほぼ2,000円で済む額' : `ここまでの自己負担は約 ${yen(burden)}`
  const taxChange = simulated.total - base.total

  return (
    <>
      {data.inputsMissing && (
        <div className="notice warn"><Icon name="alert" size={18} /><span>給与・家族・保険料がまだ入っていないので、事業の分だけで計算しています。<Link to={`/tax-return?year=${year}`}>確定申告</Link>の画面で入れると、合わせた税額になります。</span></div>
      )}
      {data.provisionalFrom !== null && (
        <div className="notice info"><Icon name="help" size={18} /><span>{year}年分の給与・家族・保険料がまだないので、{data.provisionalFrom}年分の入力を仮に使っています（寄附は除く）。変わったところがあれば、<Link to={`/tax-return?year=${year}`}>確定申告</Link>の画面で{year}年分を入れてください。</span></div>
      )}
      {year < thisYear && (
        <div className="notice info"><Icon name="calendar" size={18} /><span>{year}年はもう終わっているので、これから払う経費や寄附は{year}年分には入りません。これからの節税は <button type="button" className="link" onClick={() => onYear(thisYear)}>{thisYear}年分</button> で試してください。</span></div>
      )}
      {data.uncountedRelatives.length > 0 && (
        <div className="notice warn"><Icon name="alert" size={18} /><span>「{data.uncountedRelatives.join('」「')}」は特定親族特別控除を受けられるかもしれませんが、計算に入っていません。実際の税金はもっと少なくなることがあります。</span></div>
      )}

      <div className="kpis" id="outlook-kpis">
        <div className="kpi"><div className="kpi-label">{year}年分の税金の合計</div><div className="kpi-value">{yen(base.total)}</div><div className="kpi-sub">{salaried ? '給与の分も含む' : '今の帳簿での見込み'}</div></div>
        {data.taxFromBusiness !== null && (
          <div className="kpi"><div className="kpi-label">うち、事業をしたことで増えた分</div><div className="kpi-value">{yen(data.taxFromBusiness)}</div><div className="kpi-sub">{data.taxFromBusiness < 0 ? '赤字を給与から引けるので減っています' : '給与だけのときとの差'}</div></div>
        )}
        {prepaid > 0 && (
          <div className="kpi"><div className="kpi-label">天引き・前払いした所得税</div><div className="kpi-value">{yen(prepaid)}</div><div className="kpi-sub">確定申告で精算します</div></div>
        )}
        <div className="kpi"><div className="kpi-label"><Term name="ふるさと納税" />の上限の目安</div><div className="kpi-value">{yen(base.residentTax.hometownLimit)}</div><div className="kpi-sub">{data.hometownDonated > 0 ? `寄附ずみ ${yen(data.hometownDonated)}・残り ${yen(donationLeft)}` : burdenText}</div></div>
      </div>

      <div className="card" id="simulator">
        <div className="card-head">
          <h2>もし、こうしたら？</h2>
          <button type="button" className="secondary small" onClick={() => setForm({ ...form, sales: '', expenses: '', donations: '', mutualAid: '', blueDeductionMaximum: '' })} disabled={!hasScenario(form)}>条件を消す</button>
        </div>
        <p className="hint">今の帳簿に足す金額を入れてください。試すだけなので、帳簿や申告の内容は変わりません。</p>
        <div className="form-grid">
          <Lever label="経費をあと" value={form.expenses} onChange={(v) => set('expenses', v)} hint="12月31日までに買って使い始めたもの。10万円以上の物は、何年かに分けて経費になることがあります" />
          <Lever label={<><Term name="ふるさと納税" />をあと</>} value={form.donations} onChange={(v) => set('donations', v)} hint={`12月31日までに払ったもの。上限の目安まで、あと ${yen(donationLeft)}`} />
          <Lever label={salaried ? <><Term name="iDeCo" />の掛金をあと</> : <><Term name="iDeCo" />・<Term name="小規模企業共済" />の掛金をあと</>} value={form.mutualAid} onChange={(v) => set('mutualAid', v)} hint={salaried ? '年内に引き落とされたもの。会社に雇われている人は、小規模企業共済には入れません' : '年内に払ったもの。小規模企業共済は年84万円まで'} />
          <Lever label="売上があと" value={form.sales} onChange={(v) => set('sales', v)} hint="税込の金額。消費税も増えます" />
          <label>
            <span><Term name="青色申告特別控除" /></span>
            <select value={form.blueDeductionMaximum} onChange={(e) => set('blueDeductionMaximum', e.target.value)}>
              <option value="">今のまま</option>
              {blueDeductionOptions(year, data.blueDeductionMaximum).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select>
          </label>
        </div>

        {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
        <div className={`outlook-answer${busy ? ' busy' : ''}`} aria-live="polite">
          {!changed ? <p className="hint">金額を入れると、ここに結果が出ます。</p> : (
            <>
              <div className="outlook-result">
                <div>税金は<strong className={taxChange <= 0 ? 'ok' : 'error'}>{changeText(taxChange)}</strong></div>
                <div>手元のお金は<strong>{changeText(data.cashChange)}</strong></div>
              </div>
              <div className="table-wrap">
                <table className="outlook-table">
                  <thead><tr><th>1つだけ変えたとき</th><th className="num">税金</th><th className="num">手元のお金</th></tr></thead>
                  <tbody>
                    {data.effects.map((e) => (
                      <tr key={e.kind}>
                        <td>{LEVER_LABEL[e.kind]}<small>{yen(e.amount)}</small></td>
                        <td className="num">{signedText(e.taxChange)}</td>
                        <td className="num">{signedText(e.cashChange)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              {data.effects.some((e) => e.kind === 'EXPENSES' && e.cashChange < 0) && <p className="hint">減る税金より、使うお金のほうが多くなります。税金を減らすためだけの買い物は、手元のお金が減ります。</p>}
              {data.effects.some((e) => e.kind === 'DONATIONS') && (
                data.hometownDonated + Number(answered?.donations ?? 0) > simulated.residentTax.hometownLimit
                  ? <p className="hint error">この条件でのふるさと納税の上限の目安（{yen(simulated.residentTax.hometownLimit)}）を超えています。超えた分は、ほとんど自分の負担になります。</p>
                  : <p className="hint">{burden > 2000 && '所得税と住民税で税率の段が違うため、自己負担は2,000円より多くなります。'}ふるさと納税は税金の前払いに近く、得になるのは返礼品の分です。</p>
              )}
              {data.effects.some((e) => e.kind === 'MUTUAL_AID') && <p className="hint">掛金は自分の積み立てです。手元からは減りますが、あとで受け取れます（受け取るときに税金がかかることがあります）。</p>}
            </>
          )}
        </div>
      </div>

      <div className="card" id="outlook-table">
        <h3>税金ごとの見込み</h3>
        <div className="table-wrap">
          <table className="outlook-table">
            <thead><tr><th>税金</th><th className="num">今の見込み</th>{changed && <th className="num">もしもの場合</th>}</tr></thead>
            <tbody>
              <TaxRow label="所得税（復興特別所得税を含む）" now={base.incomeTax.totalIncomeTax} then={changed ? simulated.incomeTax.totalIncomeTax : undefined} when={`払う時期: ${year + 1}年3月15日ごろまで`} />
              <TaxRow label={<Term name="住民税" />} now={base.residentTax.total} then={changed ? simulated.residentTax.total : undefined} when={`払う時期: ${year + 1}年6月から${salaried ? '（給与の分は天引き）' : ''}`} />
              <TaxRow label={<Term name="個人事業税" />} now={base.businessTax} then={changed ? simulated.businessTax : undefined} when={`払う時期: ${year + 1}年8月と11月`} />
              {base.consumptionTax !== null && <TaxRow label={year >= 2027 ? '消費税（3割特例）' : <>消費税（<Term name="2割特例" />）</>} now={base.consumptionTax} then={changed ? simulated.consumptionTax ?? 0 : undefined} when={`払う時期: ${year + 1}年3月31日ごろまで`} />}
              <TaxRow total label="合計" now={base.total} then={changed ? simulated.total : undefined} />
              {prepaid > 0 && <TaxRow label="　所得税のうち、天引き・前払いずみ" now={prepaid} then={changed ? prepaid : undefined} />}
              <DueRow now={base.incomeTax} then={changed ? simulated.incomeTax : undefined} />
            </tbody>
          </table>
        </div>
        {(base.businessTax > 0 || simulated.businessTax > 0 || !form.includeBusinessTax) && (
          <label className="inline" style={{ marginTop: '0.75rem' }}>
            <input type="checkbox" checked={!form.includeBusinessTax} onChange={(e) => set('includeBusinessTax', !e.target.checked)} />
            <span>個人事業税がかからない業種なので、計算に入れない</span>
          </label>
        )}
        {base.consumptionTax === null && <p className="hint">消費税は、2割特例・3割特例のときだけ計算します。今の設定では合計に入っていません。</p>}
      </div>

      <div className="card" id="outlook-basis">
        <h3>計算のもとにした数字</h3>
        <table className="outlook-table">
          <tbody>
            <tr><td>売上（税込）</td><td className="num">{yen(base.sales)}</td></tr>
            <tr><td>経費</td><td className="num">{yen(base.expenses)}</td></tr>
            {data.pendingDepreciation > 0 && <tr className="muted"><td className="indent">まだ仕訳にしていない減価償却（経費に足した額）</td><td className="num">+{yen(data.pendingDepreciation)}</td></tr>}
            {data.pendingHousehold > 0 && <tr className="muted"><td className="indent">まだ仕訳にしていない家事按分（経費から引いた額）</td><td className="num">−{yen(data.pendingHousehold)}</td></tr>}
            <tr><td>事業のもうけ（青色申告特別控除の前）</td><td className="num">{yen(base.incomeBeforeBlueDeduction)}</td></tr>
            <tr><td><Term name="青色申告特別控除" /></td><td className="num">{yen(base.incomeTax.blueDeduction)}</td></tr>
            {salaried && <tr><td>給与の所得（給与 {yen(base.incomeTax.salaryRevenue)} から給与所得控除などを引いた額）</td><td className="num">{yen(base.incomeTax.salaryIncome)}</td></tr>}
            <tr><td>所得税の<Term name="所得控除" />の合計</td><td className="num">{yen(base.incomeTax.totalDeductions)}</td></tr>
          </tbody>
        </table>
        {year >= thisYear && (
          <>
            <h4 style={{ marginTop: '1.25rem' }}>年末までに、まだ増える分</h4>
            <p className="hint">これから登録する売上と経費のおおよその額を入れると、1年分の見込みになります。</p>
            <div className="form-grid">
              <Lever label="売上（税込）" value={form.expectedSales} onChange={(v) => set('expectedSales', v)} />
              <Lever label="経費" value={form.expectedExpenses} onChange={(v) => set('expectedExpenses', v)} />
            </div>
            {data.forecast && data.forecast.sales + data.forecast.expenses > 0 && (
              <button type="button" className="secondary small" style={{ marginTop: '0.75rem' }} onClick={() => setForm({ ...form, expectedSales: String(data.forecast!.sales), expectedExpenses: String(data.forecast!.expenses) })}>
                先月までの平均から入れる（売上 {yen(data.forecast.sales)}・経費 {yen(data.forecast.expenses)}）
              </button>
            )}
          </>
        )}
      </div>

      <PageGuide id="tax-outlook" title="この見込みに入っていないもの">
        <ul>
          <li>住民税は全国の標準の税率で計算しています。市区町村によって少し違い、端数の処理で数百円ずれることがあります。</li>
          <li>国民健康保険料は所得によって変わりますが、市区町村ごとに計算が違うので入れていません。</li>
          <li>医療費控除、住宅ローン控除、株や不動産などほかの所得は入っていません。</li>
          <li>個人事業税は税率5%で計算しています。業種によって、かからないことや税率が違うことがあります。</li>
        </ul>
        <p className="hint">申告する金額は、<Link to={`/tax-return?year=${year}`}>確定申告</Link>の画面で確かめてください。</p>
      </PageGuide>
    </>
  )
}

function Lever({ label, value, onChange, hint }: { label: ReactNode; value: string; onChange: (v: string) => void; hint?: string }) {
  return (
    <div>
      <div className="field-label"><span>{label}</span></div>
      <AmountInput value={value} onChange={onChange} />
      {hint && <p className="hint" style={{ marginBottom: 0 }}>{hint}</p>}
    </div>
  )
}

function TaxRow({ label, now, then, when, total }: { label: ReactNode; now: number; then?: number; when?: string; total?: boolean }) {
  return (
    <tr className={total ? 'total' : undefined}>
      <td>{label}{when && <small>{when}</small>}</td>
      <td className="num">{yen(now)}</td>
      {then !== undefined && <td className="num">{yen(then)}</td>}
    </tr>
  )
}

/** 確定申告で払う・戻る所得税 */
function DueRow({ now, then }: { now: TaxOutlookReport['base']['incomeTax']; then?: TaxOutlookReport['base']['incomeTax'] }) {
  const text = (r: typeof now) => (r.refund > 0 ? `${yen(r.refund)} 戻る` : `${yen(r.taxDue)} 払う`)
  return (
    <tr>
      <td>{'　'}確定申告で精算する所得税</td>
      <td className="num">{text(now)}</td>
      {then && <td className="num">{text(then)}</td>}
    </tr>
  )
}

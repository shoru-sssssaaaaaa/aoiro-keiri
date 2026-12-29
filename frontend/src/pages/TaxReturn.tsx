import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import {
  api, ApiError, yen,
  type DonationItem, type IncomeTaxInputs, type IncomeTaxReturn, type PremiumItem, type TaxFiler,
} from '../api'
import YearSelect from './YearSelect'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { Term, PageGuide } from '../components/Term'
import { useToast } from '../components/Toast'
import { TAX_OFFICES } from '../taxOffices'
import { saveBlob } from '../download'
import ConsumptionTaxPanel from './ConsumptionTaxPanel'
import { Checks, Row } from '../components/ReturnParts'
import { CertificatesSection, FamilyNumbers, FamilySection, PayerLocations, SalarySection } from './TaxReturnSections'

/** e-Tax 用ファイルを書き出せる年分（国税庁のスキーマの版に合わせる） */
const XTX_YEARS = [2026]
const ETAX_WEB = 'https://www.e-tax.nta.go.jp/'

const errorText = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : e instanceof Error ? e.message : String(e))
const num = (s: string) => (s === '' ? 0 : Number(s))
const str = (n: number) => (n ? String(n) : '')

/** 確定申告（所得税）: 申告者の情報と控除を入れると、申告書の数字と e-Tax 用ファイルができる */
export default function TaxReturn() {
  const toast = useToast()
  const [params] = useSearchParams()
  const [year, setYear] = useState(() => Number(params.get('year')) || new Date().getFullYear() - (new Date().getMonth() < 6 ? 1 : 0))
  const [tab, setTab] = useState<'income' | 'consumption'>('income')
  const [data, setData] = useState<IncomeTaxReturn>()
  const [error, setError] = useState('')

  const load = useCallback(() => {
    return api.incomeTaxReturn(year)
      .then((d) => { setData(d); setError('') })
      .catch((e) => { setData(undefined); setError(errorText(e)) })
  }, [year])

  useEffect(() => {
    let cancelled = false
    api.incomeTaxReturn(year)
      .then((d) => { if (!cancelled) { setData(d); setError('') } })
      .catch((e) => { if (!cancelled) { setData(undefined); setError(errorText(e)) } })
    return () => { cancelled = true }
  }, [year])

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>確定申告</h2>
          <p>帳簿の数字から所得税と消費税の申告書を作り、e-Tax でそのまま出せるファイルにします</p>
        </div>
      </div>
      <div className="card toolbar">
        <YearSelect year={year} onChange={setYear} />
        <div className="segmented" style={{ minWidth: 240 }}>
          <button type="button" className={tab === 'income' ? 'active' : ''} onClick={() => setTab('income')}>所得税</button>
          <button type="button" className={tab === 'consumption' ? 'active' : ''} onClick={() => setTab('consumption')}>消費税</button>
        </div>
      </div>

      {tab === 'income' && <PageGuide id="tax-return" title="e-Tax で出すまでの流れ">
        <ol className="steps">
          <li><strong>1年分の記帳と決算を済ませる</strong><span><Link to="/closing">決算</Link>で減価償却と家事按分の仕訳を作り、<Link to="/statement">決算書</Link>を確かめます。</span></li>
          <li><strong>このページで申告者の情報・家族・控除を入れる</strong><span>会社からの給与（<Term name="副業モード" />）、扶養している家族、国民年金やふるさと納税などを入れると税額を計算します。</span></li>
          <li><strong>提出前チェックを確かめて、e-Tax 用ファイルを書き出す</strong><span>マイナンバーは保存しません。書き出すときにだけ入力します。</span></li>
          <li><strong>e-Taxソフト(WEB版) で読み込んで送信</strong><span>マイナンバーカードとスマホでログインし、「作成済みデータの利用」からファイルを読み込んで署名・送信します。</span></li>
        </ol>
        <p className="hint">年金・株式・不動産などほかの所得がある方、医療費控除・住宅ローン控除を受ける方は、このページの数字を確定申告書等作成コーナーに入力して申告してください。</p>
      </PageGuide>}

      {tab === 'consumption' && <ConsumptionTaxPanel key={year} year={year} />}
      {tab === 'income' && error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
      {tab === 'income' && data && data.year === year && (
        <>
          <Checks checks={data.checks} />
          <ResultCard data={data} />
          <FilerForm initial={data.filer} onSaved={() => { toast('success', '申告者の情報を保存しました'); void load() }} />
          <InputsForm key={data.year} year={data.year} initial={data.inputs} withholding={data.withholding} certificates={data.certificates} onCertificatesChanged={() => void load()} onSaved={() => { toast('success', '保存して計算し直しました'); void load() }} />
          {/* 家族が変わったら入力中のマイナンバーを捨てる（並び順で人を対応させているため） */}
          <ExportCard key={JSON.stringify([data.year, data.inputs.spouse, data.inputs.dependents])} data={data} />
        </>
      )}
    </section>
  )
}

/** 申告書の数字。番号は令和8年分の第一表の欄番号（作成コーナーで入力するときの目印） */
function ResultCard({ data }: { data: IncomeTaxReturn }) {
  const r = data.result
  return (
    <div className="card">
      <h3>計算結果（<Term name="確定申告書" /> 第一表）</h3>
      <div className="kpis">
        {r.refund > 0 ? (
          <div className="kpi"><div className="kpi-label">戻ってくる税金（<Term name="還付" />）</div><div className="kpi-value">{yen(r.refund)}</div></div>
        ) : (
          <div className="kpi"><div className="kpi-label">納める税金（3月15日まで）</div><div className="kpi-value">{yen(r.taxDue)}</div></div>
        )}
        <div className="kpi"><div className="kpi-label">所得金額</div><div className="kpi-value">{yen(r.totalIncome)}</div></div>
        <div className="kpi"><div className="kpi-label">課税される所得金額</div><div className="kpi-value">{yen(r.taxableIncome)}</div></div>
      </div>
      <table>
        <tbody>
          <Row no="ア" label="収入金額等 事業（営業等）" value={r.businessRevenue} />
          {r.salaryRevenue > 0 && <Row no="カ" label="収入金額等 給与" value={r.salaryRevenue} />}
          <Row no="①" label="所得金額等 事業（営業等）" value={r.businessIncome}>
            <span className="hint" style={{ margin: '0 0 0 0.4rem' }}>（<Term name="青色申告特別控除" /> {yen(r.blueDeduction)} を引いた後）</span>
          </Row>
          {r.salaryRevenue > 0 && (
            <Row no="⑥" label="所得金額等 給与" value={r.salaryIncome}>
              <span className="hint" style={{ margin: '0 0 0 0.4rem' }}>
                （給与所得控除 {yen(r.salaryDeduction)}{r.incomeAdjustmentDeduction > 0 && `・所得金額調整控除 ${yen(r.incomeAdjustmentDeduction)}`} を引いた後）
              </span>
            </Row>
          )}
          <Row no="⑫" label="所得金額 合計" value={r.totalIncome} total />
          {r.socialInsuranceDeduction > 0 && <Row no="⑬" label="社会保険料控除" value={r.socialInsuranceDeduction} />}
          {r.smallBusinessMutualAidDeduction > 0 && <Row no="⑭" label="小規模企業共済等掛金控除" value={r.smallBusinessMutualAidDeduction} />}
          {r.lifeInsuranceDeduction > 0 && <Row no="⑮" label="生命保険料控除" value={r.lifeInsuranceDeduction} />}
          {r.earthquakeInsuranceDeduction > 0 && <Row no="⑯" label="地震保険料控除" value={r.earthquakeInsuranceDeduction} />}
          {r.disabilityDeduction > 0 && <Row no="⑲⑳" label="障害者控除" value={r.disabilityDeduction} />}
          {r.spouseDeduction > 0 && <Row no="㉑㉒" label={r.spouseSpecial ? '配偶者特別控除' : '配偶者控除'} value={r.spouseDeduction} />}
          {r.dependentDeduction > 0 && <Row no="㉓" label={<Term name="扶養控除" />} value={r.dependentDeduction} />}
          <Row no="㉕" label={<Term name="基礎控除" />} value={r.basicDeduction} />
          <Row no="㉖" label="⑬から㉕までの計" value={r.subtotalDeductions} />
          {r.donationDeduction > 0 && <Row no="㉙" label="寄附金控除" value={r.donationDeduction} />}
          <Row no="㉚" label={<><Term name="所得控除" />の合計</>} value={r.totalDeductions} total />
          <Row no="㉛" label="課税される所得金額（千円未満切捨て）" value={r.taxableIncome} total />
          <Row no="㉜" label="上の㉛に対する税額" value={r.incomeTax} />
          <Row no="㊺" label="復興特別所得税額（2.1%）" value={r.reconstructionTax} />
          <Row no="㊻" label="所得税及び復興特別所得税の額" value={r.totalIncomeTax} />
          {r.withholdingTax > 0 && <Row no="㊾" label={<><Term name="源泉徴収" />税額</>} value={r.withholdingTax} />}
          <Row no="㊿" label="申告納税額" value={r.declaredTax} total />
          {r.prepaidTax > 0 && <Row no="51" label="予定納税額" value={r.prepaidTax} />}
          {r.refund > 0 ? <Row no="53" label="還付される税金" value={r.refund} total /> : <Row no="52" label="納める税金" value={r.taxDue} total />}
        </tbody>
      </table>
      <p className="hint">番号は令和8年分の申告書（第一表）の欄の番号です。青色申告特別控除額は「その他」の59欄に入ります。住民税・事業税はこの申告をもとに市区町村・都道府県が計算します。</p>

      <h3>第二表 所得の内訳（源泉徴収税額）</h3>
      {data.withholding.length === 0 && data.inputs.salaries.length === 0 ? (
        <p className="hint">源泉徴収された売上はありません。報酬から所得税を差し引かれて入金されたときは、<Link to="/new">取引登録</Link>の売上で「源泉徴収されて入金された」にチェックを入れてください。</p>
      ) : (
        <table>
          <thead><tr><th>種類</th><th>支払者</th><th className="num">収入金額</th><th className="num">源泉徴収税額</th></tr></thead>
          <tbody>
            {data.inputs.salaries.map((s, i) => <tr key={`s${i}`}><td>給与</td><td>{s.payer}</td><td className="num">{yen(s.revenue)}</td><td className="num">{yen(s.withheld)}</td></tr>)}
            {data.withholding.map((w) => <tr key={w.payer}><td>事業</td><td>{w.payer}</td><td className="num">{yen(w.revenue)}</td><td className="num">{yen(w.withheld)}</td></tr>)}
            <tr className="total"><td>合計</td><td></td><td></td><td className="num">{yen(r.withholdingTax)}</td></tr>
          </tbody>
        </table>
      )}
    </div>
  )
}

const BANK_KINDS = [[1, '銀行'], [2, '金庫'], [3, '組合'], [4, '農協'], [5, '漁協']] as const
const BRANCH_KINDS = [[2, '支店'], [1, '本店'], [3, '本所'], [4, '支所'], [5, '出張所']] as const
const ACCOUNT_TYPES = [[1, '普通'], [2, '当座'], [3, '納税準備'], [6, '貯蓄']] as const

function FilerForm({ initial, onSaved }: { initial: TaxFiler; onSaved: () => void }) {
  const [f, setF] = useState<TaxFiler>(initial)
  const [yucho, setYucho] = useState(initial.refundAccount.yuchoSymbol !== '')
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const set = <K extends keyof TaxFiler>(k: K, v: TaxFiler[K]) => setF((x) => ({ ...x, [k]: v }))
  const setAcc = (patch: Partial<TaxFiler['refundAccount']>) => setF((x) => ({ ...x, refundAccount: { ...x.refundAccount, ...patch } }))
  const office = TAX_OFFICES.find(([code]) => code === f.taxOfficeCode)?.[1] ?? ''
  const [officeText, setOfficeText] = useState(office)

  const save = async () => {
    setSaving(true)
    setError('')
    try {
      const acc = f.refundAccount
      const refundAccount = yucho
        ? { ...acc, bankName: '', branchName: '', accountNumber: '' }
        : { ...acc, yuchoSymbol: '', yuchoNumber: '' }
      const saved = await api.saveTaxFiler({ ...f, refundAccount })
      setF(saved)
      onSaved()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="card" id="filer">
      <h3>申告者の情報</h3>
      <p className="hint">申告書と決算書の頭に入ります。マイナンバーはここには保存しません（書き出すときにだけ入力します）。</p>
      <div className="form-grid">
        <label><span>氏名</span><input value={f.name} onChange={(e) => set('name', e.target.value)} placeholder="青色 太郎" /></label>
        <label><span>フリガナ（全角カタカナ）</span><input value={f.nameKana} onChange={(e) => set('nameKana', e.target.value)} placeholder="アオイロ タロウ" /></label>
        <label><span>生年月日</span><input type="date" value={f.birthDate ?? ''} onChange={(e) => set('birthDate', e.target.value || null)} /></label>
        <label><span>電話番号</span><input value={f.phone} onChange={(e) => set('phone', e.target.value)} placeholder="090-1234-5678" inputMode="tel" /></label>
        <label><span>郵便番号</span><input value={f.zipCode} onChange={(e) => set('zipCode', e.target.value)} placeholder="1500002" inputMode="numeric" /></label>
        <label className="wide"><span>住所（納税地）</span><input value={f.address} onChange={(e) => set('address', e.target.value)} placeholder="東京都渋谷区渋谷1-1-1" /></label>
        <label className="wide"><span>翌年1月1日の住所（同じなら空欄）</span><input value={f.jan1Address} onChange={(e) => set('jan1Address', e.target.value)} /></label>
        <label className="wide"><span>事業所の所在地（自宅と同じなら空欄）</span><input value={f.businessAddress} onChange={(e) => set('businessAddress', e.target.value)} /></label>
        <label><span>職業・業種</span><input value={f.occupation} maxLength={20} onChange={(e) => set('occupation', e.target.value)} placeholder="ソフトウェア開発" /></label>
        <label><span>屋号（あれば）</span><input value={f.tradeName} maxLength={30} onChange={(e) => set('tradeName', e.target.value)} /></label>
        <label>
          <span>提出先の税務署</span>
          <input
            list="tax-offices"
            value={officeText}
            placeholder="例: 渋谷"
            onChange={(e) => {
              const text = e.target.value.replace(/税務署$/, '')
              setOfficeText(e.target.value)
              const hit = TAX_OFFICES.find(([, name]) => name === text)
              setF((x) => ({ ...x, taxOfficeCode: hit?.[0] ?? '', taxOfficeName: hit?.[1] ?? '' }))
            }}
          />
          <datalist id="tax-offices">{TAX_OFFICES.map(([code, name]) => <option key={code} value={name} />)}</datalist>
          {officeText && !f.taxOfficeCode && <span className="field-error">一覧から選んでください（住所地を管轄する税務署）</span>}
        </label>
        <label>
          <span><Term name="利用者識別番号" />（16桁）</span>
          <input value={f.etaxUserId} onChange={(e) => set('etaxUserId', e.target.value)} placeholder="1234-5678-9012-3456" inputMode="numeric" />
        </label>
      </div>

      <h4>還付金の振込先</h4>
      <p className="hint">税金が戻ってくるときの口座です。本人名義の口座を指定してください。</p>
      <div className="segmented" style={{ maxWidth: 320, marginBottom: '0.75rem' }}>
        <button type="button" className={!yucho ? 'active' : ''} onClick={() => setYucho(false)}>銀行など</button>
        <button type="button" className={yucho ? 'active' : ''} onClick={() => setYucho(true)}>ゆうちょ銀行</button>
      </div>
      {yucho ? (
        <div className="form-grid">
          <label><span>記号（5桁）</span><input value={f.refundAccount.yuchoSymbol} onChange={(e) => setAcc({ yuchoSymbol: e.target.value })} inputMode="numeric" /></label>
          <label><span>番号（8桁まで）</span><input value={f.refundAccount.yuchoNumber} onChange={(e) => setAcc({ yuchoNumber: e.target.value })} inputMode="numeric" /></label>
        </div>
      ) : (
        <div className="form-grid">
          <label>
            <span>金融機関名</span>
            <div className="row">
              <input value={f.refundAccount.bankName} onChange={(e) => setAcc({ bankName: e.target.value })} placeholder="みずほ" style={{ flex: 1 }} />
              <select value={f.refundAccount.bankKind} onChange={(e) => setAcc({ bankKind: Number(e.target.value) })} aria-label="金融機関の種類" style={{ width: 'auto' }}>
                {BANK_KINDS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
          </label>
          <label>
            <span>支店名</span>
            <div className="row">
              <input value={f.refundAccount.branchName} onChange={(e) => setAcc({ branchName: e.target.value })} placeholder="渋谷" style={{ flex: 1 }} />
              <select value={f.refundAccount.branchKind} onChange={(e) => setAcc({ branchKind: Number(e.target.value) })} aria-label="本店・支店" style={{ width: 'auto' }}>
                {BRANCH_KINDS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
          </label>
          <label>
            <span>預金の種類</span>
            <select value={f.refundAccount.accountType} onChange={(e) => setAcc({ accountType: Number(e.target.value) })}>
              {ACCOUNT_TYPES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
            </select>
          </label>
          <label><span>口座番号</span><input value={f.refundAccount.accountNumber} onChange={(e) => setAcc({ accountNumber: e.target.value })} inputMode="numeric" /></label>
        </div>
      )}
      {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
      <button type="button" onClick={save} disabled={saving}>{saving ? '保存中…' : '申告者の情報を保存'}</button>
    </div>
  )
}

function PremiumRows({ label, items, onChange, placeholder }: { label: ReactNode; items: PremiumItem[]; onChange: (items: PremiumItem[]) => void; placeholder: string }) {
  const rows = items.length ? items : [{ kind: '', amount: 0 }]
  const update = (i: number, patch: Partial<PremiumItem>) => onChange(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)))
  return (
    <div>
      <div className="field-label"><span>{label}</span></div>
      {rows.map((r, i) => (
        <div className="row" key={i} style={{ marginBottom: '0.4rem' }}>
          <input value={r.kind} maxLength={10} placeholder={placeholder} onChange={(e) => update(i, { kind: e.target.value })} style={{ flex: 1, minWidth: 140 }} aria-label="種類" />
          <div style={{ flex: 1, minWidth: 140 }}><AmountInput value={str(r.amount)} onChange={(v) => update(i, { amount: num(v) })} /></div>
          {rows.length > 1 && <button type="button" className="icon-button" aria-label="この行を消す" onClick={() => onChange(rows.filter((_, j) => j !== i))}><Icon name="close" size={16} /></button>}
        </div>
      ))}
      <button type="button" className="chip" onClick={() => onChange([...rows, { kind: '', amount: 0 }])}><Icon name="plus" size={14} />行を追加</button>
    </div>
  )
}

function Amount({ label, value, onChange }: { label: ReactNode; value: number; onChange: (n: number) => void }) {
  return (
    <div>
      <div className="field-label"><span>{label}</span></div>
      <AmountInput value={str(value)} onChange={(v) => onChange(num(v))} />
    </div>
  )
}

function InputsForm({ year, initial, withholding, certificates, onCertificatesChanged, onSaved }: {
  year: number
  initial: IncomeTaxInputs
  withholding: IncomeTaxReturn['withholding']
  certificates: IncomeTaxReturn['certificates']
  onCertificatesChanged: () => void
  onSaved: () => void
}) {
  const [x, setX] = useState<IncomeTaxInputs>(initial)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const set = <K extends keyof IncomeTaxInputs>(k: K, v: IncomeTaxInputs[K]) => setX((p) => ({ ...p, [k]: v }))
  const donations = x.donations.length ? x.donations : [{ name: '', address: '', amount: 0, hometown: true }]
  const updateDonation = (i: number, patch: Partial<DonationItem>) => set('donations', donations.map((d, j) => (j === i ? { ...d, ...patch } : d)))
  const deductionOptions = [
    { value: 650_000, label: '65万円（e-Tax で提出）', show: true },
    { value: 750_000, label: '75万円（優良な電子帳簿＋e-Tax）', show: year >= 2027 },
    { value: 550_000, label: '55万円（紙で提出）', show: year <= 2026 },
    { value: 100_000, label: '10万円', show: true },
  ].filter((o) => o.show)

  const save = async () => {
    setSaving(true)
    setError('')
    try {
      const saved = await api.saveIncomeTaxInputs(year, x)
      setX(saved)
      onSaved()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="card">
      <h3>給与・家族</h3>
      <div className="form-stack">
        <SalarySection salaries={x.salaries} onChange={(v) => set('salaries', v)} />
        <FamilySection year={year} spouse={x.spouse} dependents={x.dependents} onSpouse={(v) => set('spouse', v)} onDependents={(v) => set('dependents', v)} />
        <PayerLocations payers={withholding.filter((w) => w.payer !== '（取引先未入力）')} value={x.payerLocations} onChange={(v) => set('payerLocations', v)} />
      </div>

      <h3 style={{ marginTop: '1.5rem' }}><Term name="所得控除" />など（{year}年中に払った額）</h3>
      <p className="hint">控除証明書や領収書の金額を入れます。e-Tax なら証明書の提出は不要ですが、5年間保管してください。</p>
      <div className="form-stack">
        <PremiumRows label={x.salaries.length > 0 ? '社会保険料（給与から引かれた分のほかに、自分で払ったもの）' : '社会保険料（国民年金・国民健康保険など）'} placeholder="国民年金" items={x.socialInsurance} onChange={(v) => set('socialInsurance', v)} />
        <PremiumRows label="小規模企業共済・iDeCo" placeholder="小規模企業共済" items={x.smallBusinessMutualAid} onChange={(v) => set('smallBusinessMutualAid', v)} />

        <details className="more">
          <summary>生命保険料・地震保険料</summary>
          <div className="form-grid">
            <Amount label="一般の生命保険料（新制度）" value={x.lifeInsurance.newGeneral} onChange={(n) => set('lifeInsurance', { ...x.lifeInsurance, newGeneral: n })} />
            <Amount label="一般の生命保険料（旧制度）" value={x.lifeInsurance.oldGeneral} onChange={(n) => set('lifeInsurance', { ...x.lifeInsurance, oldGeneral: n })} />
            <Amount label="個人年金保険料（新制度）" value={x.lifeInsurance.newPension} onChange={(n) => set('lifeInsurance', { ...x.lifeInsurance, newPension: n })} />
            <Amount label="個人年金保険料（旧制度）" value={x.lifeInsurance.oldPension} onChange={(n) => set('lifeInsurance', { ...x.lifeInsurance, oldPension: n })} />
            <Amount label="介護医療保険料" value={x.lifeInsurance.careMedical} onChange={(n) => set('lifeInsurance', { ...x.lifeInsurance, careMedical: n })} />
            <Amount label="地震保険料" value={x.earthquakeInsurance.earthquake} onChange={(n) => set('earthquakeInsurance', { ...x.earthquakeInsurance, earthquake: n })} />
            <Amount label="旧長期損害保険料" value={x.earthquakeInsurance.oldLongTerm} onChange={(n) => set('earthquakeInsurance', { ...x.earthquakeInsurance, oldLongTerm: n })} />
          </div>
          <p className="hint">新制度・旧制度は控除証明書に書いてあります（平成24年以降の契約は新制度）。</p>
        </details>

        <CertificatesSection year={year} certificates={certificates} onChanged={onCertificatesChanged} />
        <div>
          <div className="field-label"><span>{certificates.length > 0 ? '寄附金（証明書の XML がないもの）' : '寄附金（ふるさと納税など）'}</span></div>
          {donations.map((d, i) => (
            <div className="row" key={i} style={{ marginBottom: '0.4rem' }}>
              <input value={d.name} placeholder="寄附先（例: 北海道○○町）" onChange={(e) => updateDonation(i, { name: e.target.value })} style={{ flex: 2, minWidth: 160 }} aria-label="寄附先" />
              <div style={{ flex: 1, minWidth: 140 }}><AmountInput value={str(d.amount)} onChange={(v) => updateDonation(i, { amount: num(v) })} /></div>
              <label className="inline"><input type="checkbox" checked={d.hometown} onChange={(e) => updateDonation(i, { hometown: e.target.checked })} />ふるさと納税</label>
              {donations.length > 1 && <button type="button" className="icon-button" aria-label="この行を消す" onClick={() => set('donations', donations.filter((_, j) => j !== i))}><Icon name="close" size={16} /></button>}
            </div>
          ))}
          <button type="button" className="chip" onClick={() => set('donations', [...donations, { name: '', address: '', amount: 0, hometown: true }])}><Icon name="plus" size={14} />行を追加</button>
          <p className="hint">ワンストップ特例を申請していても、確定申告をすると特例は無効になるので、すべての寄附をここに入れてください。</p>
        </div>

        <div className="form-grid">
          <Amount label="予定納税額（7月・11月に納めた分）" value={x.prepaidTax} onChange={(n) => set('prepaidTax', n)} />
          <label>
            <span><Term name="青色申告特別控除" /></span>
            <select value={x.blueDeductionMaximum} onChange={(e) => set('blueDeductionMaximum', Number(e.target.value))}>
              {deductionOptions.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select>
          </label>
          <label>
            <span>住民税の納め方（事業の所得の分）</span>
            <select value={x.residentTaxCollection} onChange={(e) => set('residentTaxCollection', Number(e.target.value))}>
              <option value={2}>自分で納付（普通徴収）</option>
              <option value={1}>給与から天引き（特別徴収）</option>
            </select>
          </label>
        </div>
      </div>
      {error && <div className="notice error" style={{ marginTop: '1rem' }}><Icon name="alert" size={18} />{error}</div>}
      <button type="button" onClick={save} disabled={saving} style={{ marginTop: '1rem' }}>{saving ? '保存中…' : '保存して計算し直す'}</button>
    </div>
  )
}

function ExportCard({ data }: { data: IncomeTaxReturn }) {
  const toast = useToast()
  const [myNumber, setMyNumber] = useState('')
  const [familyNumbers, setFamilyNumbers] = useState<Record<string, string>>({})
  const familyDigits: Record<string, string> = Object.fromEntries(Object.entries(familyNumbers).map(([k, v]) => [k, v.replace(/\D/g, '')]).filter(([, v]) => v !== ''))
  const familyInvalid = Object.values(familyDigits).some((v) => v.length !== 12)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const supported = XTX_YEARS.includes(data.year)
  const blocked = data.checks.some((c) => c.level === 'ERROR')
  const digits = myNumber.replace(/\D/g, '')
  const myNumberInvalid = digits !== '' && digits.length !== 12

  const exportFile = async () => {
    setBusy(true)
    setError('')
    try {
      const { blob, filename } = await api.incomeTaxXtx(data.year, digits, familyDigits)
      saveBlob(blob, filename)
      setMyNumber('')
      setFamilyNumbers({})
      toast('success', `${filename} を書き出しました`)
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="card">
      <h3>e-Tax 用ファイル（<Term name="xtx" />）を書き出す</h3>
      {!supported ? (
        <p className="hint">e-Tax 用ファイルは令和8年分（2026年分）から対応しています。この年分は上の数字を確定申告書等作成コーナーに入力して申告してください。</p>
      ) : (
        <>
          <p>申告書 第一表・第二表と青色申告決算書をまとめた1つのファイルです。{data.certificates.length > 0 && `読み込んだ寄附金控除の証明書 ${data.certificates.length}件も、署名ごと添付します。`}</p>
          <div className="form-grid">
            <label>
              <span>マイナンバー（12桁・保存しません）</span>
              <input value={myNumber} onChange={(e) => setMyNumber(e.target.value)} inputMode="numeric" autoComplete="off" placeholder="空欄なら e-Tax で入力" />
              {myNumberInvalid && <span className="field-error">12桁の数字で入力してください</span>}
            </label>
            <FamilyNumbers spouse={data.inputs.spouse} dependents={data.inputs.dependents} value={familyNumbers} onChange={setFamilyNumbers} />
          </div>
          {blocked && <div className="notice warn"><Icon name="alert" size={18} />提出前チェックの「要対応」を直すと書き出せます</div>}
          {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
          <button type="button" className="big" onClick={exportFile} disabled={busy || blocked || myNumberInvalid || familyInvalid}>
            <Icon name="upload" size={18} />{busy ? '書き出し中…' : 'e-Tax 用ファイルを書き出す'}
          </button>

          <h4 style={{ marginTop: '1.5rem' }}>e-Taxソフト(WEB版) で送信する</h4>
          <ol className="steps">
            <li><strong>e-Taxソフト(WEB版) にログイン</strong><span><a href={ETAX_WEB} target="_blank" rel="noreferrer">e-Tax のサイト</a>から e-Taxソフト(WEB版) を開き、マイナンバーカード（スマホで読み取り）でログインします。</span></li>
            <li><strong>「作成済みデータの利用」→ 書き出したファイルを選ぶ</strong><span>メニューの「申告・申請・納税」から「作成済みデータの利用」を選び、shotoku_{data.year}.xtx を読み込みます。</span></li>
            <li><strong>内容を確かめて署名・送信</strong><span>表示された申告書と決算書の数字がこのページと同じか確かめ、マイナンバーカードで電子署名して送信します。</span></li>
            <li><strong>受信通知を保存</strong><span>メッセージボックスに届く受信通知（受付番号）を保存しておきます。{data.result.taxDue > 0 ? '納付は3月15日まで（振替納税なら4月下旬の引き落とし）。' : ''}</span></li>
          </ol>
          <p className="hint">はじめて使うときは、提出前にファイルが読み込めるかだけ一度試してください（送信しなければ提出にはなりません）。読み込めないときは、このページの数字を確定申告書等作成コーナーに入力すれば同じ申告ができます。</p>
        </>
      )}
    </div>
  )
}

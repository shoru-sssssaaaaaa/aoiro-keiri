import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError, yen, type ConsumptionTaxInputs, type ConsumptionTaxReturn } from '../api'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { Term } from '../components/Term'
import { useToast } from '../components/Toast'
import { Checks, Row } from '../components/ReturnParts'
import { saveBlob } from '../download'

const errorText = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : e instanceof Error ? e.message : String(e))
const METHOD_LABEL: Record<ConsumptionTaxReturn['method'], string> = {
  SPECIAL_20: '2割特例', SPECIAL_30: '3割特例', SIMPLIFIED: '簡易課税', GENERAL: '本則課税',
}

/** 消費税及び地方消費税の申告書（2割特例）。数字の確認と e-Tax 用ファイルの書き出し */
export default function ConsumptionTaxPanel({ year }: { year: number }) {
  const toast = useToast()
  const [data, setData] = useState<ConsumptionTaxReturn>()
  const [error, setError] = useState('')

  const load = useCallback(() => api.consumptionTaxReturn(year)
    .then((d) => { setData(d); setError('') })
    .catch((e) => { setData(undefined); setError(errorText(e)) }), [year])

  useEffect(() => {
    let cancelled = false
    api.consumptionTaxReturn(year)
      .then((d) => { if (!cancelled) { setData(d); setError('') } })
      .catch((e) => { if (!cancelled) { setData(undefined); setError(errorText(e)) } })
    return () => { cancelled = true }
  }, [year])

  if (error) return <div className="notice error"><Icon name="alert" size={18} />{error}</div>
  if (!data) return null
  const f = data.figures
  return (
    <>
      <Checks checks={data.checks} />
      {f && (
        <div className="card">
          <h3>計算結果（{METHOD_LABEL[data.method]}）</h3>
          <div className="kpis">
            <div className="kpi"><div className="kpi-label">{f.total >= 0 ? '納める消費税（3月31日まで）' : '戻ってくる消費税'}</div><div className="kpi-value">{yen(Math.abs(f.total))}</div></div>
            <div className="kpi"><div className="kpi-label">うち国税</div><div className="kpi-value">{yen(f.nationalPayable)}</div></div>
            <div className="kpi"><div className="kpi-label">うち地方消費税</div><div className="kpi-value">{yen(f.localPayable)}</div></div>
          </div>
          <table>
            <tbody>
              <Row no="①" label="課税標準額（千円未満切捨て）" value={f.base} />
              <Row no="②" label="消費税額" value={f.tax} />
              <Row no="④" label={data.method === 'SPECIAL_20' ? '控除対象仕入税額（②の8割＝特別控除税額）' : '控除対象仕入税額（②の7割）'} value={f.deduction} />
              <Row no="⑨" label="差引税額（百円未満切捨て）" value={f.netTax} total />
              {f.interimNational > 0 && <Row no="⑩" label="中間納付税額" value={f.interimNational} />}
              <Row no="⑪" label="納付税額" value={f.nationalPayable} total />
              {f.nationalInterimRefund > 0 && <Row no="⑫" label="中間納付還付税額" value={f.nationalInterimRefund} />}
              <Row no="⑮" label="課税資産の譲渡等の対価の額（税抜の課税売上高）" value={f.taxableSalesForRatio} />
              <Row no="⑯" label="資産の譲渡等の対価の額（非課税売上を含む）" value={f.allSalesForRatio} />
              <Row no="⑱" label="地方消費税の課税標準となる消費税額" value={f.localBase} />
              <Row no="⑳" label="譲渡割額（地方消費税）" value={f.localTax} />
              {f.interimLocal > 0 && <Row no="㉑" label="中間納付譲渡割額" value={f.interimLocal} />}
              <Row no="㉒" label="納付譲渡割額" value={f.localPayable} total />
              {f.localInterimRefund > 0 && <Row no="㉓" label="中間納付還付譲渡割額" value={f.localInterimRefund} />}
              <Row no="㉖" label="消費税及び地方消費税の合計（納付又は還付）税額" value={f.total} total />
            </tbody>
          </table>
          <h4>税率ごとの内訳（付表6）</h4>
          <table>
            <thead><tr><th></th><th className="num">6.24%（軽減）</th><th className="num">7.8%（標準）</th><th className="num">合計</th></tr></thead>
            <tbody>
              <tr><td>課税資産の譲渡等の対価の額（税抜）</td><td className="num">{yen(f.sales8)}</td><td className="num">{yen(f.sales10)}</td><td className="num">{yen(f.salesTotal)}</td></tr>
              <tr><td>課税標準額</td><td className="num">{yen(f.base8)}</td><td className="num">{yen(f.base10)}</td><td className="num">{yen(f.base)}</td></tr>
              <tr><td>消費税額</td><td className="num">{yen(f.tax8)}</td><td className="num">{yen(f.tax10)}</td><td className="num">{yen(f.tax)}</td></tr>
              <tr><td>特別控除税額</td><td className="num">{yen(f.deduction8)}</td><td className="num">{yen(f.deduction10)}</td><td className="num">{yen(f.deduction)}</td></tr>
            </tbody>
          </table>
          <p className="hint">売上の税区分（課税売上 10%・8%）から計算しています。番号は申告書（一般用）第一表の欄の番号です。</p>
        </div>
      )}
      <InputsCard key={year} year={year} initial={data.inputs} onSaved={() => { toast('success', '保存しました'); void load() }} />
      <ExportCard data={data} />
    </>
  )
}

function InputsCard({ year, initial, onSaved }: { year: number; initial: ConsumptionTaxInputs; onSaved: () => void }) {
  const [x, setX] = useState(initial)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const field = (label: string, key: keyof ConsumptionTaxInputs) => (
    <div>
      <div className="field-label"><span>{label}</span></div>
      <AmountInput value={x[key] ? String(x[key]) : ''} onChange={(v) => setX((p) => ({ ...p, [key]: v === '' ? 0 : Number(v) }))} />
    </div>
  )
  const save = async () => {
    setSaving(true)
    setError('')
    try {
      setX(await api.saveConsumptionTaxInputs(year, x))
      onSaved()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setSaving(false)
    }
  }
  return (
    <div className="card">
      <h3>帳簿の外から入れる数字</h3>
      <div className="form-grid">
        {field(`基準期間（${year - 2}年）の課税売上高`, 'basePeriodSales')}
        {field('中間納付税額（国税）', 'interimNational')}
        {field('中間納付譲渡割額（地方消費税）', 'interimLocal')}
      </div>
      <p className="hint">基準期間の課税売上高は、2年前に免税事業者だったときは税込の売上高、課税事業者だったときは税抜の課税売上高です。中間納付は、前年の消費税が48万円を超えた方だけです。</p>
      {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
      <button type="button" onClick={save} disabled={saving}>{saving ? '保存中…' : '保存して計算し直す'}</button>
    </div>
  )
}

function ExportCard({ data }: { data: ConsumptionTaxReturn }) {
  const toast = useToast()
  const [myNumber, setMyNumber] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const blocked = data.checks.some((c) => c.level === 'ERROR')
  const digits = myNumber.replace(/\D/g, '')
  const myNumberInvalid = digits !== '' && digits.length !== 12

  const exportFile = async () => {
    setBusy(true)
    setError('')
    try {
      const { blob, filename } = await api.consumptionTaxXtx(data.year, digits)
      saveBlob(blob, filename)
      setMyNumber('')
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
      {!data.xtxSupported ? (
        <p className="hint">e-Tax 用ファイルは令和8年分の2割特例に対応しています。それ以外は上の数字を<a href="https://www.keisan.nta.go.jp/" target="_blank" rel="noreferrer">確定申告書等作成コーナー</a>に入力して申告してください。</p>
      ) : (
        <>
          <p>消費税の申告書（一般用）第一表・第二表と付表6をまとめた1つのファイルです。所得税とは別のファイルなので、e-Taxソフト(WEB版) で1つずつ読み込んで送信します。</p>
          <div className="form-grid">
            <label>
              <span>マイナンバー（12桁・保存しません）</span>
              <input value={myNumber} onChange={(e) => setMyNumber(e.target.value)} inputMode="numeric" autoComplete="off" placeholder="空欄なら e-Tax で入力" />
              {myNumberInvalid && <span className="field-error">12桁の数字で入力してください</span>}
            </label>
          </div>
          {blocked && <div className="notice warn"><Icon name="alert" size={18} />提出前チェックの「要対応」を直すと書き出せます</div>}
          {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}
          <button type="button" className="big" onClick={exportFile} disabled={busy || blocked || myNumberInvalid}>
            <Icon name="upload" size={18} />{busy ? '書き出し中…' : '消費税の e-Tax 用ファイルを書き出す'}
          </button>
          <p className="hint">送信のしかたは所得税と同じです（WEB版の「作成済みデータの利用」で shohi_{data.year}.xtx を読み込み、マイナンバーカードで署名して送信）。納付の期限は3月31日です。売上の税区分を確かめたいときは<Link to="/reports">集計</Link>を開いてください。</p>
        </>
      )}
    </div>
  )
}

import { useRef, useState, type ReactNode } from 'react'
import { api, ApiError, yen, type DonationCertificate, type Dependent, type DisabilityKind, type SalarySlip, type SpouseInfo } from '../api'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import { Term } from '../components/Term'

const num = (s: string) => (s === '' ? 0 : Number(s))
const str = (n: number) => (n ? String(n) : '')

const EMPTY_SLIP: SalarySlip = { payer: '', payerLocation: '', revenue: 0, withheld: 0, socialInsurance: 0, yearEndAdjusted: true }
const EMPTY_SPOUSE: SpouseInfo = { name: '', birthDate: '', income: 0, disability: 0, livingTogether: true, address: '' }
const EMPTY_DEPENDENT: Dependent = { ...EMPTY_SPOUSE, relation: '子' }

/** 年の12月31日時点の年齢（1月1日生まれは1つ上） */
function ageAtYearEnd(year: number, birthDate: string): number | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(birthDate)
  if (!m) return null
  return year - Number(m[1]) + (m[2] === '01' && m[3] === '01' ? 1 : 0)
}

function Money({ label, value, onChange, hint }: { label: ReactNode; value: number; onChange: (n: number) => void; hint?: ReactNode }) {
  return (
    <div>
      <div className="field-label"><span>{label}</span></div>
      <AmountInput value={str(value)} onChange={(v) => onChange(num(v))} />
      {hint && <p className="hint" style={{ margin: '0.25rem 0 0' }}>{hint}</p>}
    </div>
  )
}

/** 副業モード: 本業の源泉徴収票を入れると、給与と事業の所得を合算して申告書を作る */
export function SalarySection({ salaries, onChange }: { salaries: SalarySlip[]; onChange: (v: SalarySlip[]) => void }) {
  const on = salaries.length > 0
  const update = (i: number, patch: Partial<SalarySlip>) => onChange(salaries.map((s, j) => (j === i ? { ...s, ...patch } : s)))
  return (
    <div id="salary">
      <label className="inline">
        <input type="checkbox" checked={on} onChange={(e) => onChange(e.target.checked ? [{ ...EMPTY_SLIP }] : [])} />
        <strong>副業モード: 会社からの給与もある</strong>
      </label>
      <p className="hint" style={{ marginTop: '0.25rem' }}>
        本業の給与と事業の所得は、まとめて1つの確定申告で出します。会社からもらう<Term name="源泉徴収" />票の数字を入れてください。
      </p>
      {on && salaries.map((s, i) => (
        <div key={i} className="subcard">
          <div className="form-grid">
            <label>
              <span>支払者（会社名）</span>
              <input value={s.payer} onChange={(e) => update(i, { payer: e.target.value })} placeholder="株式会社○○" />
            </label>
            <label>
              <span>会社の法人番号（13桁）または所在地</span>
              <input value={s.payerLocation} maxLength={100} onChange={(e) => update(i, { payerLocation: e.target.value })} placeholder="源泉徴収票の下の欄に書いてあります" />
            </label>
            <Money label="支払金額" value={s.revenue} onChange={(n) => update(i, { revenue: n })} />
            <Money label="源泉徴収税額" value={s.withheld} onChange={(n) => update(i, { withheld: n })}
              hint={s.yearEndAdjusted ? undefined : '年末調整がないときは、給与明細で毎月引かれた所得税の1年分の合計です'} />
            <Money label="社会保険料（給与から引かれた分）" value={s.socialInsurance} onChange={(n) => update(i, { socialInsurance: n })}
              hint={s.yearEndAdjusted ? '源泉徴収票の「社会保険料等の金額」' : '健康保険・厚生年金・雇用保険などの1年分の合計（給与明細から）'} />
          </div>
          <div className="row" style={{ marginTop: '0.5rem' }}>
            <label className="inline">
              <input type="checkbox" checked={!s.yearEndAdjusted} onChange={(e) => update(i, { yearEndAdjusted: !e.target.checked })} />
              年末調整を受けていない（給与が2,000万円を超える方など）
            </label>
            {salaries.length > 1 && (
              <button type="button" className="icon-button" aria-label="この源泉徴収票を消す" onClick={() => onChange(salaries.filter((_, j) => j !== i))}><Icon name="close" size={16} /></button>
            )}
          </div>
        </div>
      ))}
      {on && salaries.length < 3 && (
        <button type="button" className="chip" onClick={() => onChange([...salaries, { ...EMPTY_SLIP }])}><Icon name="plus" size={14} />源泉徴収票を追加</button>
      )}
      {on && salaries.some((s) => s.yearEndAdjusted) && (
        <p className="hint">年末調整で受けた生命保険料・地震保険料なども、源泉徴収票を見て下の控除の欄に入れてください。申告書でまとめて計算し直します。</p>
      )}
    </div>
  )
}

function PersonFields({ year, person, onChange, children }: {
  year: number
  person: SpouseInfo
  onChange: (patch: Partial<Dependent>) => void
  children?: ReactNode
}) {
  const age = ageAtYearEnd(year, person.birthDate)
  return (
    <>
      <div className="form-grid">
        <label>
          <span>氏名</span>
          <input value={person.name} onChange={(e) => onChange({ name: e.target.value })} />
        </label>
        {children}
        <label>
          <span>生年月日{age !== null && `（${year}年末で${age}歳）`}</span>
          <input type="date" value={person.birthDate} onChange={(e) => onChange({ birthDate: e.target.value })} />
        </label>
        <Money label={<>{year}年の<Term name="合計所得金額" />（見込み）</>} value={person.income} onChange={(n) => onChange({ income: n })}
          hint="収入がなければ0円。パート収入だけなら、収入から給与所得控除を引いた額" />
        <label>
          <span>障害者</span>
          <select value={person.disability} onChange={(e) => onChange({ disability: Number(e.target.value) as DisabilityKind })}>
            <option value={0}>該当しない</option>
            <option value={1}>障害者</option>
            <option value={2}>特別障害者</option>
          </select>
        </label>
        <label className="inline" style={{ alignSelf: 'end' }}>
          <input type="checkbox" checked={!person.livingTogether} onChange={(e) => onChange({ livingTogether: !e.target.checked })} />
          別居している（仕送りなど）
        </label>
        {!person.livingTogether && (
          <label>
            <span>別居先の住所</span>
            <input value={person.address} onChange={(e) => onChange({ address: e.target.value })} />
          </label>
        )}
      </div>
    </>
  )
}

/** 配偶者・扶養親族。配偶者控除・扶養控除・障害者控除と、住民税のための第二表の欄に使う */
export function FamilySection({ year, spouse, dependents, onSpouse, onDependents }: {
  year: number
  spouse: SpouseInfo | null
  dependents: Dependent[]
  onSpouse: (v: SpouseInfo | null) => void
  onDependents: (v: Dependent[]) => void
}) {
  const update = (i: number, patch: Partial<Dependent>) => onDependents(dependents.map((d, j) => (j === i ? { ...d, ...patch } : d)))
  return (
    <div id="family">
      <div className="field-label"><span>家族（配偶者・<Term name="扶養控除">扶養</Term>している親族）</span></div>
      <p className="hint" style={{ marginTop: 0 }}>
        生計を一にしている家族を入れると、配偶者控除・扶養控除・障害者控除を計算します。16歳未満の子どもも、住民税のために入れてください。
        所得が{year >= 2026 ? '62' : '58'}万円以下（給与だけなら年収{year >= 2026 ? '136' : '123'}万円以下）の家族が対象です。
      </p>
      <label className="inline">
        <input type="checkbox" checked={spouse !== null} onChange={(e) => onSpouse(e.target.checked ? { ...EMPTY_SPOUSE } : null)} />
        配偶者がいる
      </label>
      {spouse && (
        <div className="subcard">
          <h4>配偶者</h4>
          <PersonFields year={year} person={spouse} onChange={(p) => onSpouse({ ...spouse, ...p })} />
        </div>
      )}
      {dependents.map((d, i) => (
        <div key={i} className="subcard">
          <div className="row" style={{ justifyContent: 'space-between' }}>
            <h4>扶養親族 {i + 1}</h4>
            <button type="button" className="icon-button" aria-label="この人を消す" onClick={() => onDependents(dependents.filter((_, j) => j !== i))}><Icon name="close" size={16} /></button>
          </div>
          <PersonFields year={year} person={d} onChange={(p) => update(i, p)}>
            <label>
              <span>続柄</span>
              <input value={d.relation} maxLength={5} list="relations" onChange={(e) => update(i, { relation: e.target.value })} />
            </label>
          </PersonFields>
        </div>
      ))}
      <datalist id="relations">
        {['子', '長男', '長女', '次男', '次女', '父', '母', '義父', '義母', '祖父', '祖母', '孫', '兄', '姉', '弟', '妹'].map((r) => <option key={r} value={r} />)}
      </datalist>
      {dependents.length < 4 && (
        <button type="button" className="chip" onClick={() => onDependents([...dependents, { ...EMPTY_DEPENDENT }])}><Icon name="plus" size={14} />扶養親族を追加</button>
      )}
    </div>
  )
}

/** 源泉徴収された報酬の支払者の法人番号・所在地（申告書第二表に必要） */
export function PayerLocations({ payers, value, onChange }: {
  payers: { payer: string; withheld: number }[]
  value: Record<string, string>
  onChange: (v: Record<string, string>) => void
}) {
  if (payers.length === 0) return null
  return (
    <div id="withholding">
      <div className="field-label"><span>報酬から<Term name="源泉徴収" />した取引先の法人番号（13桁）または所在地</span></div>
      <p className="hint" style={{ marginTop: 0 }}>申告書第二表「所得の内訳」に必要です。法人番号は国税庁の法人番号公表サイトで調べられます。</p>
      <div className="form-grid">
        {payers.map((p) => (
          <label key={p.payer}>
            <span>{p.payer}（源泉 {yen(p.withheld)}）</span>
            <input value={value[p.payer] ?? ''} maxLength={100} onChange={(e) => onChange({ ...value, [p.payer]: e.target.value })} />
          </label>
        ))}
      </div>
    </div>
  )
}

/** 書き出しのときだけ入れる家族のマイナンバー（キーは spouse / dependent-0 など） */
export function FamilyNumbers({ spouse, dependents, value, onChange }: {
  spouse: SpouseInfo | null
  dependents: Dependent[]
  value: Record<string, string>
  onChange: (v: Record<string, string>) => void
}) {
  const people = [
    ...(spouse ? [{ key: 'spouse', label: `配偶者 ${spouse.name}` }] : []),
    ...dependents.map((d, i) => ({ key: `dependent-${i}`, label: `${d.relation} ${d.name}` })),
  ]
  if (people.length === 0) return null
  return (
    <>
      {people.map((p) => {
        const digits = (value[p.key] ?? '').replace(/\D/g, '')
        return (
          <label key={p.key}>
            <span>{p.label} のマイナンバー（任意・保存しません）</span>
            <input value={value[p.key] ?? ''} onChange={(e) => onChange({ ...value, [p.key]: e.target.value })} inputMode="numeric" autoComplete="off" placeholder="空欄なら e-Tax で入力" />
            {digits !== '' && digits.length !== 12 && <span className="field-error">12桁の数字で入力してください</span>}
          </label>
        )
      })}
    </>
  )
}

const errorText = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : e instanceof Error ? e.message : String(e))

/**
 * ふるさと納税サイト・自治体の電子的控除証明書（XML）。読み込むと寄附金控除に入り、
 * e-Tax 用ファイルに署名ごと添付される（紙の受領証明書がいらなくなる）
 */
export function CertificatesSection({ year, certificates, onChanged }: {
  year: number
  certificates: DonationCertificate[]
  onChanged: () => void
}) {
  const input = useRef<HTMLInputElement>(null)
  const [busy, setBusy] = useState(false)
  const [messages, setMessages] = useState<{ ok: boolean; text: string }[]>([])

  const upload = async (files: FileList | null) => {
    if (!files || files.length === 0) return
    setBusy(true)
    const out: { ok: boolean; text: string }[] = []
    for (const f of Array.from(files)) {
      try {
        const c = await api.addDonationCertificate(year, f.name, await f.text())
        out.push({ ok: true, text: `${f.name}: ${c.donations.length}件 ${yen(c.total)} を読み込みました` })
      } catch (e) {
        out.push({ ok: false, text: `${f.name}: ${errorText(e)}` })
      }
    }
    setMessages(out)
    setBusy(false)
    if (input.current) input.current.value = ''
    onChanged()
  }

  const remove = async (c: DonationCertificate) => {
    try {
      await api.deleteDonationCertificate(year, c.id)
      setMessages([{ ok: true, text: `${c.fileName} を削除しました` }])
      onChanged()
    } catch (e) {
      setMessages([{ ok: false, text: errorText(e) }])
    }
  }

  return (
    <div id="donations">
      <div className="field-label"><span>ふるさと納税の証明書（XML）</span></div>
      <p className="hint" style={{ marginTop: 0 }}>
        ふるさとチョイス・さとふる・楽天などのサイトでダウンロードできる「寄附金控除に関する証明書」（XML ファイル）を読み込むと、
        寄附金控除に自動で入り、e-Tax 用ファイルに証明書が添付されます。自治体の「寄附金受領証明書」の XML も読み込めます。
      </p>
      {certificates.map((c) => (
        <CertificateCard key={c.id} year={year} certificate={c} onRemove={() => remove(c)} />
      ))}
      <label className="button secondary" style={{ display: 'inline-flex', gap: '0.4rem', cursor: busy ? 'wait' : 'pointer' }}>
        <Icon name="upload" size={16} />{busy ? '読み込み中…' : '証明書の XML を読み込む'}
        <input ref={input} type="file" accept=".xml,application/xml,text/xml" multiple hidden disabled={busy} onChange={(e) => void upload(e.target.files)} />
      </label>
      {messages.map((m, i) => (
        <div key={i} className={`notice ${m.ok ? 'info' : 'error'}`} style={{ marginTop: '0.5rem', marginBottom: 0 }}>
          <Icon name={m.ok ? 'check' : 'alert'} size={16} />{m.text}
        </div>
      ))}
      <p className="hint">証明書で読み込んだ寄附は、下の「寄附金」の欄には入れないでください（二重になります）。</p>
    </div>
  )
}

const dateText = (d: string | null) => (d ? d.replaceAll('-', '/') : '—')

/** 証明書1件: XML から読み取った寄附を1件ずつ表示する（XML が元なので編集はできず、ファイルごと削除する） */
function CertificateCard({ year, certificate: c, onRemove }: { year: number; certificate: DonationCertificate; onRemove: () => Promise<void> }) {
  const [confirming, setConfirming] = useState(false)
  const [deleting, setDeleting] = useState(false)
  const confirmRemove = async () => {
    setDeleting(true)
    try { await onRemove() } finally { setDeleting(false) }
  }
  const rows = [...c.donations].sort((a, b) => (a.date ?? '').localeCompare(b.date ?? ''))
  return (
    <div className="subcard" style={{ marginBottom: '0.75rem' }}>
      <div className="row" style={{ justifyContent: 'space-between', marginBottom: '0.5rem' }}>
        <div>
          <strong>{c.issuer || c.formId}</strong>
          <div className="hint" style={{ margin: 0 }}>
            <a href={api.donationCertificateUrl(year, c.id)}>{c.fileName}</a>
            {' ・ '}寄附者 {c.donorName}{' ・ '}署名 {c.signatureValid ? '改ざんなし' : '確認できません'}
          </div>
        </div>
        {confirming ? (
          <div className="row">
            <span className="hint" style={{ margin: 0 }}>{rows.length}件の寄附も控除から外れます</span>
            <button type="button" className="small" disabled={deleting} onClick={() => void confirmRemove()}>{deleting ? '削除中…' : '削除する'}</button>
            <button type="button" className="small secondary" disabled={deleting} onClick={() => setConfirming(false)}>やめる</button>
          </div>
        ) : (
          <button type="button" className="small secondary" onClick={() => setConfirming(true)}>
            <Icon name="close" size={14} />このファイルを削除
          </button>
        )}
      </div>
      <table>
        <thead><tr><th>寄附日</th><th>寄附先</th><th className="num">金額</th></tr></thead>
        <tbody>
          {rows.map((d, i) => (
            <tr key={i}>
              <td>{dateText(d.date)}</td>
              <td>{d.name}{!d.hometown && <span className="hint" style={{ margin: '0 0 0 0.4rem' }}>（ふるさと納税以外）</span>}</td>
              <td className="num">{yen(d.amount)}</td>
            </tr>
          ))}
        </tbody>
        <tfoot><tr><th colSpan={2}>合計 {rows.length}件</th><th className="num">{yen(c.total)}</th></tr></tfoot>
      </table>
      <p className="hint" style={{ marginBottom: 0 }}>
        証明書の XML から読み取った内容なので、ここでは書き換えられません。間違いがあるときは、発行元のサイトでダウンロードし直したファイルを読み込み、古いファイルを削除してください。
      </p>
    </div>
  )
}

import { useCallback, useEffect, useMemo, useState } from 'react'
import { api, ApiError, yen, type Account, type ImportRule, type TaxCategory } from '../api'
import { decodeCsvFile, importKeys, normalizeDate, parseAmount, parseCsv } from '../csv'
import { Term, PageGuide } from '../components/Term'

type AmountMode = 'split' | 'signedMinusOut' | 'signedPlusOut'

interface Mapping {
  hasHeader: boolean
  date: number
  description: number
  amountMode: AmountMode
  outCol: number
  inCol: number
  amountCol: number
}

interface Row {
  include: boolean
  date: string
  description: string
  amount: number
  direction: 'OUT' | 'IN'
  counterAccountId: number | ''
  taxCode: string
  partner: string
  remember: boolean
  key: string
  imported: boolean
  deleted: boolean
}

const SOURCE_CODES = ['102', '202', '101', '290'] // 普通預金・未払金（カード）・現金・事業主借
const defaultMapping: Mapping = { hasHeader: true, date: 0, description: 1, amountMode: 'split', outCol: 2, inCol: 3, amountCol: 2 }
const mappingKey = (sourceId: number) => `import-mapping-${sourceId}`

const errorText = (e: unknown) => (e instanceof ApiError ? e.errors.join('\n') : String(e))

/** 銀行・カードの明細 CSV を取り込んで仕訳にする */
export default function Import() {
  const [accounts, setAccounts] = useState<Account[]>([])
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [rules, setRules] = useState<ImportRule[]>([])
  const [sourceId, setSourceId] = useState<number>()
  const [table, setTable] = useState<string[][]>([])
  const [mapping, setMapping] = useState<Mapping>(defaultMapping)
  const [rows, setRows] = useState<Row[]>([])
  // プレビューを作ったときの取込元（取込キーと仕訳の取込元を必ず一致させる）
  const [previewSourceId, setPreviewSourceId] = useState<number>()
  const [message, setMessage] = useState<{ ok: boolean; text: string }>()
  const [busy, setBusy] = useState(false)

  const loadRules = useCallback(() => api.importRules().then(setRules).catch((e) => setMessage({ ok: false, text: errorText(e) })), [])

  useEffect(() => {
    Promise.all([api.accounts(), api.taxCategories()])
      .then(([a, t]) => {
        setAccounts(a)
        setTaxes(t)
        setSourceId(a.find((x) => x.code === '102')?.id)
      })
      .catch((e) => setMessage({ ok: false, text: errorText(e) }))
    loadRules()
  }, [loadRules])

  // 取込元ごとに前回の列の対応を覚えておく
  useEffect(() => {
    if (!sourceId) return
    let saved: Partial<Mapping> = {}
    try {
      saved = JSON.parse(localStorage.getItem(mappingKey(sourceId)) ?? '{}')
    } catch {
      localStorage.removeItem(mappingKey(sourceId))
    }
    setMapping({ ...defaultMapping, ...saved })
  }, [sourceId])

  const changeSource = (id: number) => {
    setSourceId(id)
    setRows([])
    setPreviewSourceId(undefined)
    setMessage(undefined)
  }

  const sources = useMemo(
    () => SOURCE_CODES.map((c) => accounts.find((a) => a.code === c)).filter((a): a is Account => !!a),
    [accounts],
  )
  const columns = useMemo(() => {
    const width = Math.max(0, ...table.slice(0, 20).map((r) => r.length))
    const header = mapping.hasHeader ? table[0] ?? [] : []
    return Array.from({ length: width }, (_, i) => `${i + 1}列目${header[i] ? `（${header[i]}）` : ''}`)
  }, [table, mapping.hasHeader])

  const onFile = async (file: File | undefined) => {
    setRows([])
    setMessage(undefined)
    if (!file) return
    try {
      setTable(parseCsv(await decodeCsvFile(file)))
    } catch (e) {
      setMessage({ ok: false, text: `CSV を読めませんでした: ${errorText(e)}` })
    }
  }

  const matchRule = (description: string) => rules.find((r) => description.includes(r.keyword.normalize('NFKC')))

  const buildPreview = async () => {
    if (!sourceId) return
    const used = mapping.amountMode === 'split'
      ? [mapping.date, mapping.description, mapping.outCol, mapping.inCol]
      : [mapping.date, mapping.description, mapping.amountCol]
    if (used.some((c) => c >= columns.length)) {
      setMessage({ ok: false, text: 'このファイルにない列が選ばれています。列の対応を選び直してください' })
      return
    }
    localStorage.setItem(mappingKey(sourceId), JSON.stringify(mapping))
    const body = mapping.hasHeader ? table.slice(1) : table
    const parsed: Omit<Row, 'key' | 'imported' | 'deleted'>[] = []
    const problems: string[] = []
    body.forEach((cells, i) => {
      const line = i + (mapping.hasHeader ? 2 : 1)
      const date = normalizeDate(cells[mapping.date] ?? '')
      if (!date) {
        problems.push(`${line}行目: 日付を読めません（${cells[mapping.date] ?? ''}）`)
        return
      }
      let signed: number | null
      if (mapping.amountMode === 'split') {
        const outCell = (cells[mapping.outCol] ?? '').trim()
        const inCell = (cells[mapping.inCol] ?? '').trim()
        const out = parseAmount(outCell)
        const inn = parseAmount(inCell)
        // 空欄と「-」だけのセルは 0。それ以外で読めない金額は黙って 0 にせず問題として出す
        const blank = (s: string) => s === '' || /^[-－−]$/.test(s)
        if ((out === null && !blank(outCell)) || (inn === null && !blank(inCell))) {
          problems.push(`${line}行目: 金額を読めません（${outCell || inCell}）`)
          return
        }
        signed = (inn ?? 0) - (out ?? 0)
      } else {
        const v = parseAmount(cells[mapping.amountCol] ?? '')
        signed = v === null ? null : mapping.amountMode === 'signedMinusOut' ? v : -v
      }
      if (!signed) {
        problems.push(`${line}行目: 金額がありません`)
        return
      }
      // 銀行明細の半角カナなどを全角にそろえる（ルールの照合も同じ形で行う）
      const description = (cells[mapping.description] ?? '').normalize('NFKC').trim()
      const rule = matchRule(description)
      parsed.push({
        include: true,
        date,
        description,
        amount: Math.abs(signed),
        direction: signed < 0 ? 'OUT' : 'IN',
        counterAccountId: rule?.accountId ?? '',
        taxCode: rule?.taxCode ?? 'OUT',
        partner: rule?.partner ?? '',
        remember: false,
      })
    })
    const keys = importKeys(sourceId, parsed.map((r) => ({ date: r.date, amount: r.direction === 'OUT' ? -r.amount : r.amount, description: r.description })))
    try {
      const existing = new Map((await api.existingImportKeys(keys)).map((k) => [k.key, k.deleted]))
      setRows(parsed.map((r, i) => ({
        ...r,
        key: keys[i],
        imported: existing.has(keys[i]),
        deleted: existing.get(keys[i]) === true,
        include: !existing.has(keys[i]),
      })))
      setPreviewSourceId(sourceId)
      setMessage(problems.length ? { ok: false, text: `読み飛ばした行があります:\n${problems.slice(0, 10).join('\n')}` } : undefined)
    } catch (e) {
      setMessage({ ok: false, text: errorText(e) })
    }
  }

  const setRow = (i: number, patch: Partial<Row>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)))

  const onCounter = (i: number, value: string) => {
    if (value === '') return setRow(i, { counterAccountId: '' })
    const a = accounts.find((x) => x.id === Number(value))
    setRow(i, { counterAccountId: Number(value), taxCode: a?.defaultTaxCode ?? 'OUT' })
  }

  const selected = rows.filter((r) => r.include && !r.imported)

  const runImport = async () => {
    if (!previewSourceId || previewSourceId !== sourceId) {
      setMessage({ ok: false, text: '取込元が変わりました。もう一度「明細を確認」を押してください' })
      return
    }
    if (selected.some((r) => !r.counterAccountId)) {
      setMessage({ ok: false, text: '取り込む行すべてに相手科目を選んでください' })
      return
    }
    setBusy(true)
    try {
      const result = await api.importEntries(
        selected.map((r) => ({
          entryDate: r.date,
          description: r.description,
          partner: r.partner || undefined,
          amount: r.amount,
          direction: r.direction,
          sourceAccountId: previewSourceId,
          counterAccountId: Number(r.counterAccountId),
          taxCode: r.taxCode,
          importKey: r.key,
        })),
      )
      for (const r of selected.filter((x) => x.remember && x.description)) {
        await api.saveImportRule({ keyword: r.description, accountId: Number(r.counterAccountId), taxCode: r.taxCode, partner: r.partner || undefined })
      }
      await loadRules()
      setRows(rows.map((r) => (r.include ? { ...r, imported: true, include: false } : r)))
      setMessage({ ok: true, text: `${result.created} 件を仕訳にしました${result.skipped ? `（取込済み ${result.skipped} 件は飛ばしました）` : ''}` })
    } catch (e) {
      setMessage({ ok: false, text: errorText(e) })
    } finally {
      setBusy(false)
    }
  }

  const removeRule = async (id: number) => {
    try {
      await api.deleteImportRule(id)
      loadRules()
    } catch (e) {
      setMessage({ ok: false, text: errorText(e) })
    }
  }

  const accountName = (id: number) => accounts.find((a) => a.id === id)?.name ?? ''
  const colSelect = (value: number, onChange: (v: number) => void) => (
    <select value={value} onChange={(e) => onChange(Number(e.target.value))}>
      {columns.map((c, i) => <option key={i} value={i}>{c}</option>)}
    </select>
  )

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>明細取込</h2>
          <p>銀行・カードの CSV（Shift_JIS も可）をまとめて仕訳にします。同じ明細を二度取り込んでも重複しません</p>
        </div>
      </div>
      <PageGuide id="import">
        <ol>
          <li>銀行やカード会社のサイトで、利用明細を CSV ファイルでダウンロードします。</li>
          <li>ここでファイルを選び、どの列が日付・金額かを合わせます（よく使う形は自動で合います）。</li>
          <li>明細ごとに<Term name="勘定科目">科目</Term>と<Term name="税区分" />を選んで取り込みます。「覚える」に印を付けると、次から同じお店は自動で科目が入ります。</li>
        </ol>
      </PageGuide>
      <div className="card">
        <h2>1. ファイルを選ぶ</h2>
        <div className="search">
          <label>
            取込元
            <select value={sourceId ?? ''} onChange={(e) => changeSource(Number(e.target.value))}>
              {sources.map((a) => <option key={a.id} value={a.id}>{a.code === '202' ? '未払金（クレジットカード）' : a.name}</option>)}
            </select>
          </label>
          <label>CSV ファイル<input type="file" accept=".csv,text/csv" onChange={(e) => onFile(e.target.files?.[0])} /></label>
        </div>
      </div>

      {table.length > 0 && (
        <div className="card">
          <h2>2. 列の対応</h2>
          <div className="search">
            <label className="inline"><input type="checkbox" checked={mapping.hasHeader} onChange={(e) => setMapping({ ...mapping, hasHeader: e.target.checked })} />1行目は見出し</label>
            <label>日付{colSelect(mapping.date, (v) => setMapping({ ...mapping, date: v }))}</label>
            <label>摘要・利用店名{colSelect(mapping.description, (v) => setMapping({ ...mapping, description: v }))}</label>
            <label>
              金額の形式
              <select value={mapping.amountMode} onChange={(e) => setMapping({ ...mapping, amountMode: e.target.value as AmountMode })}>
                <option value="split">出金と入金が別の列（銀行）</option>
                <option value="signedPlusOut">1列・プラスが支払い（カード）</option>
                <option value="signedMinusOut">1列・マイナスが出金</option>
              </select>
            </label>
            {mapping.amountMode === 'split' ? (
              <>
                <label>出金{colSelect(mapping.outCol, (v) => setMapping({ ...mapping, outCol: v }))}</label>
                <label>入金{colSelect(mapping.inCol, (v) => setMapping({ ...mapping, inCol: v }))}</label>
              </>
            ) : (
              <label>金額{colSelect(mapping.amountCol, (v) => setMapping({ ...mapping, amountCol: v }))}</label>
            )}
            <button type="button" onClick={buildPreview}>明細を確認</button>
          </div>
          <table className="raw">
            <tbody>
              {table.slice(0, 4).map((r, i) => <tr key={i}>{r.map((c, j) => <td key={j}>{c}</td>)}</tr>)}
            </tbody>
          </table>
        </div>
      )}

      {message && <div className={`notice ${message.ok ? 'info' : 'error'}`}>{message.text}</div>}

      {rows.length > 0 && (
        <div className="card">
          <h2>3. 取り込む明細（{selected.length} / {rows.length} 件）</h2>
          <table>
            <thead><tr><th></th><th>日付</th><th>摘要</th><th className="num">金額</th><th>相手科目</th><th><Term name="税区分" /></th><th><Term name="取引先" /></th><th>覚える</th></tr></thead>
            <tbody>
              {rows.map((r, i) => (
                <tr key={r.key} className={r.imported ? 'muted' : ''}>
                  <td><input type="checkbox" checked={r.include} disabled={r.imported} onChange={(e) => setRow(i, { include: e.target.checked })} /></td>
                  <td>{r.date}</td>
                  <td>{r.description}{r.imported && <span className="badge">{r.deleted ? '取込後に削除済み' : '取込済み'}</span>}</td>
                  <td className={`num ${r.direction === 'IN' ? 'ok' : ''}`}>{r.direction === 'IN' ? '+' : '−'}{yen(r.amount)}</td>
                  <td>
                    <select value={r.counterAccountId} disabled={r.imported} onChange={(e) => onCounter(i, e.target.value)}>
                      <option value="">選択</option>
                      {accounts.filter((a) => a.active && a.id !== sourceId).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
                    </select>
                  </td>
                  <td>
                    <select value={r.taxCode} disabled={r.imported} onChange={(e) => setRow(i, { taxCode: e.target.value })}>
                      {taxes.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
                    </select>
                  </td>
                  <td><input value={r.partner} disabled={r.imported} onChange={(e) => setRow(i, { partner: e.target.value })} /></td>
                  <td><input type="checkbox" checked={r.remember} disabled={r.imported} onChange={(e) => setRow(i, { remember: e.target.checked })} /></td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="hint">「覚える」を付けると、次回から同じ摘要を含む明細に同じ科目・税区分を自動で入れます。</p>
          <button onClick={runImport} disabled={busy || selected.length === 0}>{busy ? '取込中…' : `${selected.length} 件を仕訳にする`}</button>
        </div>
      )}

      {rules.length > 0 && (
        <div className="card">
          <h2>自動仕訳ルール</h2>
          <table>
            <thead><tr><th>摘要に含む文字</th><th>相手科目</th><th>税区分</th><th>取引先</th><th></th></tr></thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.id}>
                  <td>{r.keyword}</td><td>{accountName(r.accountId)}</td><td>{taxes.find((t) => t.code === r.taxCode)?.name}</td><td>{r.partner}</td>
                  <td><button className="link" onClick={() => removeRule(r.id)}>削除</button></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

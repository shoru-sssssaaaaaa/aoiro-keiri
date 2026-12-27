import { useEffect, useMemo, useState, type FormEvent, useRef } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, ApiError, today, yen, type Account, type JournalEntry, type ReceiptSuggestion, type TaxCategory } from '../api'
import { prepareForAi } from '../receiptImage'
import { checkReceiptFile, RECEIPT_ACCEPT } from '../receiptUpload'
import AmountInput from '../components/AmountInput'
import Icon from '../components/Icon'
import CameraCapture from '../components/CameraCapture'
import ReceiptPicker from '../components/ReceiptPicker'
import { loadUnlinked, type PickedReceipt } from '../receiptPick'
import { cameraSupported } from '../camera'
import { INCOME_PAYMENTS, LAST_INCOME_PAYMENT_KEY, lastIncomePayment, lastPayment, LAST_PAYMENT_KEY, PAYMENTS } from '../payments'
import { draftFor, monthLabel } from '../monthlyPayments'
import { withholdingTaxOn } from '../withholding'
import { useToast } from '../components/Toast'
import { Term, Tip, PageGuide } from '../components/Term'
import EquipmentIssueField from '../components/EquipmentIssueField'
import { issuedNote, issueProblem, toIssue, type IssueDraft } from '../equipment'

type Kind = 'expense' | 'income'

const INVOICE_NO = /^T\d{13}$/

const yesterday = () => {
  const d = new Date()
  d.setDate(d.getDate() - 1)
  return d.toLocaleDateString('sv-SE')
}

type AiState =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'done'; filled: string[]; notes: string[] }
  | { status: 'error'; message: string }

interface PartnerHint {
  accountId: number
  taxCode: string
  invoiceNo: string
  kind: Kind
}

/** 経費・売上をかんたん入力して、そのままレシートを添付する画面 */
export default function TransactionForm() {
  const toast = useToast()
  const [accounts, setAccounts] = useState<Account[]>([])
  const [taxes, setTaxes] = useState<TaxCategory[]>([])
  const [history, setHistory] = useState<JournalEntry[]>([])
  const [kind, setKind] = useState<Kind>('expense')
  const [date, setDate] = useState(today())
  const [amount, setAmount] = useState('')
  const [accountId, setAccountId] = useState<number>()
  const [paymentCode, setPaymentCode] = useState(lastPayment)
  const [taxCode, setTaxCode] = useState('')
  const [partner, setPartner] = useState('')
  const [invoiceNo, setInvoiceNo] = useState('')
  const hintedInvoice = useRef('')
  // 利用者が自分で選んだ欄（AIの提案で上書きしない）
  const touched = useRef({ date: false, account: false, tax: false })
  const [description, setDescription] = useState('')
  // 売上から源泉徴収された（入金は差し引かれた額）
  const [withheld, setWithheld] = useState(false)
  const [withholding, setWithholding] = useState('')
  const [withholdingEdited, setWithholdingEdited] = useState(false)
  const [issue, setIssue] = useState<IssueDraft>()
  const [file, setFile] = useState<File | null>(null)
  const [previewUrl, setPreviewUrl] = useState<string>()
  const [cameraOpen, setCameraOpen] = useState(false)
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  // 仕訳は登録済みでレシートだけ失敗したとき、その仕訳に再送信する
  // 読み込むまでは undefined（?receipt= で開いたとき、AI の有無が分かってから写真を選ぶ）
  const [aiEnabled, setAiEnabled] = useState<boolean>()
  const [ai, setAi] = useState<AiState>({ status: 'idle' })
  const aiRequest = useRef(0)
  const [detailsOpen, setDetailsOpen] = useState(false)
  const [pendingReceipt, setPendingReceipt] = useState<{ entryId: number; date: string; amount: number; partner: string }>()
  // スマホなどから先に送っておいた写真（ひも付け待ちの証憑）を選んだとき
  const [picked, setPicked] = useState<PickedReceipt>()
  const [pickerOpen, setPickerOpen] = useState(false)
  const [unlinkedCount, setUnlinkedCount] = useState(0)
  const [params, setParams] = useSearchParams()
  // 「毎月の支払い」の抜けから開いたとき（?monthly=ID&month=yyyy-MM）
  const [monthlyFor, setMonthlyFor] = useState<{ name: string; month: string }>()
  const [unlinkedVersion, setUnlinkedVersion] = useState(0)

  useEffect(() => {
    const y = new Date().getFullYear()
    Promise.all([api.accounts(), api.taxCategories()])
      .then(([a, t]) => {
        setAccounts(a)
        setTaxes(t)
      })
      .catch((e) => setError(e.message))
    api.aiStatus().then((s) => setAiEnabled(s.enabled)).catch(() => setAiEnabled(false))
    // 履歴は候補表示のためだけなので、読めなくても登録はできるようにする
    Promise.all([api.journalEntries(y).catch(() => []), api.journalEntries(y - 1).catch(() => [])])
      .then(([cur, prev]) => setHistory([...prev, ...cur].filter((e) => e.kind === 'NORMAL')))
  }, [])

  useEffect(() => {
    if (!file || !file.type.startsWith('image/')) {
      setPreviewUrl(undefined)
      return
    }
    const url = URL.createObjectURL(file)
    setPreviewUrl(url)
    return () => URL.revokeObjectURL(url)
  }, [file])

  const byCode = (code: string) => accounts.find((a) => a.code === code)
  const category = kind === 'expense' ? 'EXPENSE' : 'REVENUE'
  const targetAccounts = useMemo(() => accounts.filter((a) => a.active && a.category === category && a.code !== '511'), [accounts, category])

  // よく使う科目（直近2年の利用回数順）
  const frequent = useMemo(() => {
    const counts = new Map<number, number>()
    for (const e of history) for (const l of e.lines) counts.set(l.accountId, (counts.get(l.accountId) ?? 0) + 1)
    const sorted = [...targetAccounts].sort((a, b) => (counts.get(b.id) ?? 0) - (counts.get(a.id) ?? 0))
    const used = sorted.filter((a) => counts.has(a.id))
    return (used.length >= 3 ? used : sorted).slice(0, kind === 'expense' ? 6 : 2)
  }, [history, targetAccounts, kind])

  // 取引先ごとの前回の内容（科目・税区分・登録番号）
  const partnerHints = useMemo(() => {
    const map = new Map<string, PartnerHint>()
    const sorted = [...history].sort((a, b) => a.entryDate.localeCompare(b.entryDate))
    for (const e of sorted) {
      if (!e.partner) continue
      const revenue = e.lines.find((l) => l.side === 'C' && accounts.find((a) => a.id === l.accountId)?.category === 'REVENUE')
      const expense = e.lines.find((l) => l.side === 'D' && accounts.find((a) => a.id === l.accountId)?.category === 'EXPENSE')
      const line = revenue ?? expense
      if (!line) continue
      map.set(e.partner, { accountId: line.accountId, taxCode: line.taxCode, invoiceNo: e.partnerInvoiceNo ?? '', kind: revenue ? 'income' : 'expense' })
    }
    return map
  }, [history, accounts])

  const partnersForKind = [...partnerHints.entries()].filter(([, h]) => h.kind === kind).map(([p]) => p)

  // 区分を切り替えたら科目・税区分の初期値を入れ直す
  useEffect(() => {
    const first = frequent[0] ?? targetAccounts[0]
    setAccountId(first?.id)
    setTaxCode(first?.defaultTaxCode ?? 'OUT')
    touched.current = { ...touched.current, account: false, tax: false }
    // 読み取り中に区分を変えたら、その結果は使わない
    aiRequest.current++
    setAi({ status: 'idle' })
    setWithheld(false)
    setWithholding('')
    setWithholdingEdited(false)
    setIssue(undefined)
    setMonthlyFor(undefined)
    setPaymentCode(kind === 'income' ? lastIncomePayment() : lastPayment())
    // frequent は履歴の読み込みで変わるが、そのたびに選択を上書きしない
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [kind, targetAccounts])

  const chooseAccount = (id: number) => {
    touched.current.account = true
    touched.current.tax = false
    setAccountId(id)
    setTaxCode(accounts.find((a) => a.id === id)?.defaultTaxCode ?? 'OUT')
  }

  const onPartner = (value: string) => {
    setPartner(value)
    const hint = partnerHints.get(value)
    const matched = hint && hint.kind === kind ? hint : undefined
    // 前の取引先の候補で入った登録番号は、取引先が変わったら入れ替える（手入力したものは残す）
    if (invoiceNo === hintedInvoice.current || matched?.invoiceNo) {
      setInvoiceNo(matched?.invoiceNo ?? '')
      hintedInvoice.current = matched?.invoiceNo ?? ''
    }
    if (matched) {
      touched.current.account = true
      setAccountId(matched.accountId)
      setTaxCode(matched.taxCode)
    }
  }

  // 読み取り結果を空欄と、自分で選んでいない日付・科目・税区分に入れる。入力済みの値は上書きしない
  const applySuggestion = (sg: ReceiptSuggestion) => {
    if (kind !== 'expense') return
    const filled: string[] = []
    if (sg.totalAmount && !amount) { setAmount(String(sg.totalAmount)); filled.push('金額') }
    if (sg.transactionDate && !touched.current.date) { setDate(sg.transactionDate); filled.push('日付') }
    if (sg.partner && !partner) { setPartner(sg.partner); filled.push('取引先') }
    const account = sg.accountCode ? targetAccounts.find((a) => a.code === sg.accountCode) : undefined
    if (account && !touched.current.account) {
      setAccountId(account.id)
      if (!touched.current.tax) setTaxCode(account.defaultTaxCode ?? 'OUT')
      filled.push('科目')
    }
    // 8%だけのレシート（食料品など）は軽減税率の税区分にする
    if (sg.amount8 && !sg.amount10 && !touched.current.tax && taxes.some((t) => t.code === 'PURCH8')) { setTaxCode('PURCH8'); filled.push('税区分') }
    if (sg.invoiceNo && !invoiceNo) {
      setInvoiceNo(sg.invoiceNo)
      hintedInvoice.current = sg.invoiceNo
      filled.push('登録番号')
    }
    if (sg.description && !description) { setDescription(sg.description); filled.push('品名') }
    if (filled.some((f) => f === '登録番号' || f === '税区分')) setDetailsOpen(true)
    setAi({ status: 'done', filled, notes: sg.notes })
  }
  // 読み取りは数秒かかるので、結果は届いた時点の入力内容に対して当てはめる
  const applyLatest = useRef(applySuggestion)
  useEffect(() => { applyLatest.current = applySuggestion })

  const analyze = async (target: File) => {
    const id = ++aiRequest.current
    setAi({ status: 'loading' })
    try {
      const { blob, name } = await prepareForAi(target)
      const sg = await api.receiptSuggestion(blob, name)
      if (id !== aiRequest.current) return
      applyLatest.current(sg)
    } catch (err) {
      if (id !== aiRequest.current) return
      setAi({ status: 'error', message: err instanceof ApiError ? errorText(err) : err instanceof Error ? err.message : String(err) })
    }
  }

  const chooseFile = (chosen: File | null) => {
    let f = chosen
    try {
      if (f) f = checkReceiptFile(f)
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
      return
    }
    // 送信に失敗して選び直しているときは、その案内を残す
    if (f && !pendingReceipt) setError('')
    setFile(f)
    if (f) setPicked(undefined)
    aiRequest.current++
    setAi({ status: 'idle' })
    // 証憑だけ再送信する場面では仕訳は登録済みなので読み取らない
    if (f && aiEnabled && kind === 'expense' && !pendingReceipt) void analyze(f)
  }

  // 先に送っておいた写真を選ぶ。受信箱で AI が読み取った結果があれば入れ、なければここで読み取る
  const pickReceipt = (p: PickedReceipt) => {
    setPickerOpen(false)
    setFile(null)
    setPicked(p)
    aiRequest.current++
    setAi({ status: 'idle' })
    if (kind !== 'expense') return
    const sg = p.inbox?.suggestion
    if (sg) {
      applyLatest.current(sg)
    } else if (aiEnabled && !/hei[cf]$/.test(p.receipt.contentType)) {
      // 読み込み中に別の写真を選んだ・外したら、この結果は使わない
      const id = aiRequest.current
      setAi({ status: 'loading' })
      void fetch(api.receiptFileUrl(p.receipt.id), { credentials: 'same-origin' })
        .then((r) => (r.ok ? r.blob() : Promise.reject(new Error('写真を読み込めませんでした'))))
        .then((b) => { if (id === aiRequest.current) return analyze(new File([b], p.receipt.originalFilename, { type: p.receipt.contentType })) })
        .catch((err) => { if (id === aiRequest.current) setAi({ status: 'error', message: err instanceof Error ? err.message : String(err) }) })
    }
  }

  // ひも付け待ちの写真の枚数。?receipt=ID で開いたら、その写真を選んだ状態にする（証憑一覧の「取引を作る」から）
  const receiptParam = Number(params.get('receipt')) || undefined
  const accountsReady = targetAccounts.length > 0 && aiEnabled !== undefined
  useEffect(() => {
    let cancelled = false
    loadUnlinked().then((list) => {
      if (cancelled) return
      setUnlinkedCount(list.length)
      if (receiptParam && accountsReady) {
        const p = list.find((x) => x.receipt.id === receiptParam)
        if (p) pickReceipt(p)
        setParams({}, { replace: true })
      }
    }, () => undefined)
    return () => { cancelled = true }
    // pickReceipt は描画ごとに変わるが、読み込み直すのは枚数が変わりうるときだけ
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [unlinkedVersion, receiptParam, accountsReady])

  // 毎月の支払いの抜けた月: 前回の内容を入れておく
  const monthlyParam = Number(params.get('monthly')) || undefined
  const monthParam = params.get('month') ?? ''
  useEffect(() => {
    if (!monthlyParam || !/^\d{4}-\d{2}$/.test(monthParam) || !accountsReady) return
    let cancelled = false
    api.monthlyPayments(Number(monthParam.slice(0, 4))).then(({ payments: list }) => {
      if (cancelled) return
      setParams({}, { replace: true })
      const p = list.find((x) => x.id === monthlyParam)
      if (!p) return
      const d = draftFor(p, list, monthParam, today())
      setMonthlyFor({ name: p.name, month: monthParam })
      // 長い一覧の下のほうから開いても、何を登録するかの案内が見えるようにする
      window.scrollTo(0, 0)
      setDescription(d.description)
      setDate(d.date)
      setPartner(d.partner)
      setInvoiceNo(d.invoiceNo)
      hintedInvoice.current = d.invoiceNo
      setAccountId(p.accountId)
      setTaxCode(d.taxCode ?? accounts.find((a) => a.id === p.accountId)?.defaultTaxCode ?? 'OUT')
      if (d.amount) setAmount(String(d.amount))
      if (d.paymentCode && PAYMENTS.some((x) => x.code === d.paymentCode)) setPaymentCode(d.paymentCode)
      // レシートの読み取りで、月や科目が変わらないようにする
      touched.current = { date: true, account: true, tax: true }
    }, (err) => { if (!cancelled) setError(errorText(err)) })
    return () => { cancelled = true }
    // 開いたときに1回だけ入れる。accounts は accountsReady のときにそろっている
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [monthlyParam, monthParam, accountsReady])

  const resetForm = () => {
    setMonthlyFor(undefined)
    setAmount('')
    setDate(today())
    touched.current = { date: false, account: false, tax: false }
    setPartner('')
    setInvoiceNo('')
    hintedInvoice.current = ''
    setDescription('')
    setWithheld(false)
    setWithholding('')
    setWithholdingEdited(false)
    setIssue(undefined)
    setFile(null)
    setPicked(undefined)
    setUnlinkedVersion((v) => v + 1)
    aiRequest.current++
    setAi({ status: 'idle' })
    setDetailsOpen(false)
    setPendingReceipt(undefined)
    setError('')
  }

  // スマホは撮影ボタンからそのままカメラが開くので、画面内のカメラは PC だけで使う
  const pcCamera = cameraSupported() && !window.matchMedia('(pointer: coarse)').matches
  const errorText = (err: unknown) => (err instanceof ApiError ? err.errors.join('\n') : String(err))
  const amountValue = Number(amount)
  const invoiceInvalid = invoiceNo.trim() !== '' && !INVOICE_NO.test(invoiceNo.trim())
  const taxRate = taxes.find((t) => t.code === taxCode)?.rate ?? 0
  const includedTax = taxRate > 0 && amountValue > 0 ? Math.floor((amountValue * taxRate) / (100 + taxRate)) : 0
  const payments = kind === 'expense' ? PAYMENTS : INCOME_PAYMENTS
  // 源泉徴収は、請求書で消費税が分けて書かれていれば税抜の金額にかかる
  const withholdingBase = amountValue > 0 ? amountValue - includedTax : 0
  const suggestedWithholding = withholdingBase > 0 ? withholdingTaxOn(withholdingBase) : 0
  const withholdingValue = kind === 'income' && withheld ? (withholdingEdited ? Number(withholding) : suggestedWithholding) : 0

  const retryReceipt = async () => {
    if (!pendingReceipt || !file) return
    setSaving(true)
    try {
      await api.uploadReceipt(file, { ...pendingReceipt })
      toast('success', `レシートを添付しました（${yen(pendingReceipt.amount)}）`)
      resetForm()
    } catch (err) {
      setError(`レシートの送信に失敗しました。別のファイルを選んで再送信できます。\n${errorText(err)}`)
    } finally {
      setSaving(false)
    }
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (pendingReceipt) return retryReceipt()
    const payment = byCode(paymentCode)
    if (!accountId || !payment || !Number.isInteger(amountValue) || amountValue <= 0) {
      setError('金額と科目を入力してください')
      return
    }
    if (invoiceInvalid) {
      setError('登録番号は T と13桁の数字です')
      return
    }
    if (withholdingValue !== 0 && (!Number.isInteger(withholdingValue) || withholdingValue < 0 || withholdingValue >= amountValue)) {
      setError('源泉徴収税額は売上の金額より少ない額を入れてください')
      return
    }
    if (withholdingValue > 0 && !partner.trim()) {
      setError('源泉徴収されたときは取引先（支払った会社）を入れてください。確定申告書に支払者ごとに書きます')
      return
    }
    const problem = issueProblem(issue)
    if (problem) {
      setError(problem)
      return
    }
    const withholdingAccount = byCode('192')
    if (withholdingValue > 0 && !withholdingAccount) {
      setError('源泉所得税の科目が見つかりません')
      return
    }
    setSaving(true)
    setError('')
    try {
      const lines =
        kind === 'expense'
          ? [
              { side: 'D' as const, accountId, amount: amountValue, taxCode },
              { side: 'C' as const, accountId: payment.id, amount: amountValue },
            ]
          : [
              { side: 'D' as const, accountId: payment.id, amount: amountValue - withholdingValue },
              ...(withholdingValue > 0 && withholdingAccount ? [{ side: 'D' as const, accountId: withholdingAccount.id, amount: withholdingValue }] : []),
              { side: 'C' as const, accountId, amount: amountValue, taxCode },
            ]
      const input = { entryDate: date, description, partner, partnerInvoiceNo: invoiceNo.trim() || undefined, equipment: toIssue(issue), lines }
      let entry: JournalEntry
      let undo: () => Promise<unknown>
      const inboxItem = picked?.inbox
      let linked = !!picked
      if (inboxItem) {
        // 受信箱の写真は、仕訳の作成とひも付けを一度に行う（取り消すと受信箱に戻る）
        const res = await api.inboxPost(inboxItem.id, input)
        entry = res.entry
        undo = () => api.inboxUndo(inboxItem.id, res.entry.version)
      } else {
        const created = await api.createEntry(input)
        entry = created
        undo = () => api.undoEntry(created.id, created.version)
        if (picked) {
          try {
            await api.attachReceipt(picked.receipt.id, created.id)
          } catch (err) {
            linked = false
            toast('error', `取引は登録しましたが、写真のひも付けに失敗しました。仕訳の画面から添付してください。${errorText(err)}`)
          }
        }
      }
      if (kind === 'expense') localStorage.setItem(LAST_PAYMENT_KEY, paymentCode)
      // 「後日入金」は売上ごとに違うので覚えない
      else if (paymentCode !== '103') localStorage.setItem(LAST_INCOME_PAYMENT_KEY, paymentCode)
      setHistory((h) => [...h, entry])
      const issued = issue ? await issuedNote(entry.id) : ''
      if (file) {
        try {
          await api.uploadReceipt(file, { entryId: entry.id, transactionDate: date, amount: amountValue, partner })
        } catch (err) {
          setPendingReceipt({ entryId: entry.id, date, amount: amountValue, partner })
          setError(`取引は登録しましたが、レシートの送信に失敗しました。ファイルを選び直して「レシートだけ再送信」を押してください${issued}。\n${errorText(err)}`)
          return
        }
      }
      const name = description.trim() || accounts.find((a) => a.id === accountId)?.name || ''
      const withPicked = linked
      toast('success', `${name} ${yen(amountValue)} を登録しました${file || withPicked ? '（証憑あり）' : ''}${issued}`, {
        label: '取り消す',
        run: () => undo()
          .then(() => {
            setHistory((h) => h.filter((x) => x.id !== entry.id))
            setUnlinkedVersion((v) => v + 1)
            toast('info', withPicked ? '登録を取り消しました（写真はひも付け待ちに戻りました）'
              : file ? '登録を取り消しました（レシートは電子帳簿保存のため証憑一覧に残ります）' : '登録を取り消しました（削除の履歴は残ります）')
          })
          .catch((err) => toast('error', errorText(err))),
      })
      resetForm()
    } catch (err) {
      setError(errorText(err))
    } finally {
      setSaving(false)
    }
  }

  return (
    <form onSubmit={submit}>
      <div className="page-head">
        <div>
          <h2>取引を登録</h2>
          <p>レシートを撮って、金額と科目を選ぶだけで仕訳になります</p>
        </div>
        <div className="segmented" style={{ minWidth: 220 }}>
          <button type="button" className={kind === 'expense' ? 'active' : ''} onClick={() => setKind('expense')}>経費</button>
          <button type="button" className={kind === 'income' ? 'active' : ''} onClick={() => setKind('income')}>売上・収入</button>
        </div>
      </div>

      {monthlyFor && (
        <div className="notice info">
          <Icon name="calendar" size={18} />
          <span>「{monthlyFor.name}」の{monthLabel(monthlyFor.month)}分を登録します。金額と日付を確かめてください。 <Link to={`/monthly?year=${monthlyFor.month.slice(0, 4)}`}>毎月の支払いに戻る</Link></span>
        </div>
      )}

      <PageGuide id="entry" title="はじめての方へ">
        <p>レシートを撮る → 品名と金額を入れる → <Term name="勘定科目">科目</Term>と支払方法を選ぶ、で登録できます。品名は仕訳帳の見出しになるので「何を買ったか」が後からすぐ分かります。<Term name="仕訳" />はアプリが自動で作ります。</p>
        <p>家賃や電気代など私用と共用の支払いも、まずは全額で登録してください。仕事の割合は<Link to="/household">家事按分</Link>で年末にまとめて調整します。</p>
      </PageGuide>

      <div className="entry-layout">
        <div className="card">
          {picked && !file ? (
            <div className="capture-preview">
              {picked.receipt.contentType.startsWith('image/') && !/hei[cf]$/.test(picked.receipt.contentType)
                ? <img src={api.receiptFileUrl(picked.receipt.id)} alt="選んだレシート" />
                : <div className="pdf"><Icon name="doc" size={32} /><div>{picked.receipt.originalFilename}</div></div>}
              <span className="picked-badge"><Icon name="clip" size={14} />アップロード済みの証憑</span>
              <button type="button" className="remove" aria-label="写真を外す" onClick={() => { setPicked(undefined); aiRequest.current++; setAi({ status: 'idle' }) }}><Icon name="close" size={18} /></button>
            </div>
          ) : file ? (
            <div className="capture-preview">
              {previewUrl ? <img src={previewUrl} alt="レシートのプレビュー" /> : <div className="pdf"><Icon name="doc" size={32} /><div>{file.name}</div></div>}
              <button type="button" className="remove" aria-label="ファイルを外す" onClick={() => chooseFile(null)}><Icon name="close" size={18} /></button>
            </div>
          ) : (
            <div className="capture-choices">
              {pcCamera ? (
                <button type="button" className="capture" onClick={() => setCameraOpen(true)}>
                  <Icon name="camera" size={34} />
                  <strong>{kind === 'expense' ? 'レシートを撮影' : '請求書を撮影'}</strong>
                  <span className="hint">パソコンのカメラで撮影</span>
                </button>
              ) : (
                <label className="capture">
                  <Icon name="camera" size={34} />
                  <strong>{kind === 'expense' ? 'レシートを撮影' : '請求書を撮影'}</strong>
                  <span className="hint">カメラを開きます</span>
                  <input type="file" accept="image/*" capture="environment" onChange={(e) => { chooseFile(e.target.files?.[0] ?? null); e.target.value = '' }} />
                </label>
              )}
              <label className="capture upload">
                <Icon name="upload" size={34} />
                <strong>ファイルを<wbr />アップロード</strong>
                <span className="hint">PDF・画像（20MBまで）</span>
                <input type="file" accept={RECEIPT_ACCEPT} onChange={(e) => { chooseFile(e.target.files?.[0] ?? null); e.target.value = '' }} />
              </label>
            </div>
          )}
          {!file && !picked && unlinkedCount > 0 && !pendingReceipt && (
            <button type="button" className="secondary block picker-open" onClick={() => setPickerOpen(true)}>
              <Icon name="images" size={18} />アップロード済みの証憑から選ぶ（{unlinkedCount}件）
            </button>
          )}
          {pickerOpen && <ReceiptPicker onPick={pickReceipt} onClose={() => setPickerOpen(false)} />}
          {cameraOpen && <CameraCapture onCapture={chooseFile} onClose={() => setCameraOpen(false)} />}
          {ai.status === 'loading' && (
            <div className="ai-banner loading" role="status"><span className="spinner" aria-hidden="true" />AIがレシートを読み取っています…</div>
          )}
          {ai.status === 'done' && (
            <div className="ai-banner" role="status">
              <Icon name="sparkle" size={18} />
              <div>
                {ai.filled.length > 0
                  ? <><strong>AIが{ai.filled.join('・')}を入力しました。</strong>内容を確かめてから登録してください。</>
                  : <strong>読み取れた項目はすでに入力済みでした。</strong>}
                {ai.notes.map((n) => <div key={n} className="hint" style={{ margin: '0.25rem 0 0' }}>{n}</div>)}
              </div>
            </div>
          )}
          {ai.status === 'error' && file && kind === 'expense' && !pendingReceipt && (
            <div className="ai-banner error" role="status">
              <Icon name="alert" size={18} />
              <div>{ai.message}</div>
              <button type="button" className="chip" onClick={() => void analyze(file)}>もう一度読み取る</button>
            </div>
          )}
          <p className="hint" style={{ marginBottom: 0 }}>証憑は電子帳簿保存法に沿って、取引日・金額・取引先で検索できる形で保存されます。</p>
        </div>

        <div className="card form-stack">
          <label>
            <span><Term name="品名">{kind === 'expense' ? '品名（何を買った？）' : '内容（何の売上？）'}</Term></span>
            <input
              value={description}
              placeholder={kind === 'expense' ? '例: コピー用紙 A4 500枚' : '例: 12月分 Webサイト制作'}
              maxLength={200}
              enterKeyHint="next"
              onChange={(e) => setDescription(e.target.value)}
              onKeyDown={(e) => {
                // Enter（スマホの「次へ」）で登録せず、金額の欄へ進む
                if (e.key !== 'Enter' || e.nativeEvent.isComposing) return
                e.preventDefault()
                e.currentTarget.form?.querySelector<HTMLInputElement>('.amount-input input')?.focus()
              }}
            />
          </label>

          <div>
            <div className="field-label"><span>金額（税込）</span></div>
            <AmountInput large value={amount} onChange={setAmount} />
            {includedTax > 0 && <div className="tax-hint">うち消費税 {yen(includedTax)}（{taxRate}%）</div>}
          </div>

          <div>
            <div className="field-label"><span>日付</span></div>
            <div className="row">
              <input type="date" value={date} onChange={(e) => { touched.current.date = true; setDate(e.target.value) }} required style={{ flex: 1, minWidth: 160 }} />
              <button type="button" className={`chip ${date === today() ? 'active' : ''}`} onClick={() => { touched.current.date = true; setDate(today()) }}>今日</button>
              <button type="button" className={`chip ${date === yesterday() ? 'active' : ''}`} onClick={() => { touched.current.date = true; setDate(yesterday()) }}>昨日</button>
            </div>
          </div>

          <div>
            <div className="field-label"><span><Term name="勘定科目">科目</Term></span></div>
            <div className="chips" style={{ marginBottom: '0.5rem' }}>
              {frequent.map((a) => (
                <button key={a.id} type="button" className={`chip ${accountId === a.id ? 'active' : ''}`} onClick={() => chooseAccount(a.id)}>{a.name}</button>
              ))}
            </div>
            <select aria-label="科目" value={accountId ?? ''} onChange={(e) => chooseAccount(Number(e.target.value))}>
              {targetAccounts.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </div>

          <div>
            <div className="field-label"><span>{kind === 'expense' ? '支払方法' : '入金'}{kind === 'expense'
              ? <Tip label="支払方法について">お金がどこから出たかを選びます。個人のカードや財布で払ったときは「個人払い」を選ぶと<Term name="事業主借" />で記帳します。</Tip>
              : <Tip label="入金について">お金がどこに入ったかを選びます。自分の生活用の口座に振り込まれたときは「個人口座」を選ぶと<Term name="事業主貸" />で記帳します。</Tip>}</span><span>{(() => { const h = payments.find((p) => p.code === paymentCode)?.hint; return h ? <Term name={h} /> : null })()}</span></div>
            <div className="segmented">
              {payments.map((p) => (
                <button key={p.code} type="button" className={paymentCode === p.code ? 'active' : ''} onClick={() => setPaymentCode(p.code)}>{p.label}</button>
              ))}
            </div>
          </div>

          {kind === 'income' && (
            <div className="form-stack">
              <label className="inline">
                <input type="checkbox" checked={withheld} onChange={(e) => setWithheld(e.target.checked)} />
                <span><Term name="源泉徴収" />されて入金された</span>
              </label>
              {withheld && (
                <div>
                  <div className="field-label"><span>差し引かれた源泉徴収税額</span></div>
                  <AmountInput value={withholdingEdited ? withholding : suggestedWithholding > 0 ? String(suggestedWithholding) : ''} onChange={(v) => { setWithholdingEdited(true); setWithholding(v) }} />
                  <p className="hint" style={{ margin: '0.25rem 0 0' }}>
                    {suggestedWithholding > 0 && <>{includedTax > 0 ? '税抜' : ''} {yen(withholdingBase)} × 10.21% = {yen(suggestedWithholding)}。</>}
                    支払明細の額と違うときは直してください。
                    {amountValue > 0 && withholdingValue > 0 && <> 入金額は {yen(amountValue - withholdingValue)} です。</>}
                  </p>
                </div>
              )}
            </div>
          )}

          <label>
            <span><Term name="取引先" /></span>
            <input list="partners" value={partner} placeholder="例: カフェ・ミナト" onChange={(e) => onPartner(e.target.value)} />
            <datalist id="partners">{partnersForKind.map((p) => <option key={p} value={p} />)}</datalist>
          </label>

          {kind === 'expense' && !pendingReceipt && <EquipmentIssueField value={issue} onChange={setIssue} />}

          <details className="more" open={detailsOpen} onToggle={(e) => setDetailsOpen(e.currentTarget.open)}>
            <summary>登録番号・税区分</summary>
            <div className="form-stack">
              <label>
                <span><Term name="登録番号" />（<Term name="インボイス" />）</span>
                <input value={invoiceNo} placeholder="T1234567890123" onChange={(e) => setInvoiceNo(e.target.value.normalize('NFKC').toUpperCase())} />
                {invoiceInvalid && <span className="field-error">T と13桁の数字で入力してください</span>}
              </label>
              <label>
                <span><Term name="税区分" /></span>
                <select value={taxCode} onChange={(e) => { touched.current.tax = true; setTaxCode(e.target.value) }}>
                  {taxes.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
                </select>
              </label>
            </div>
          </details>

          {error && <div className="notice error"><Icon name="alert" size={18} />{error}</div>}

          {pendingReceipt ? (
            <div className="row">
              <button type="submit" className="big" disabled={saving || !file} style={{ flex: 1 }}>{saving ? '送信中…' : 'レシートだけ再送信'}</button>
              <button type="button" className="secondary big" onClick={resetForm}>レシートなしで終える</button>
            </div>
          ) : (
            <button type="submit" className="big block" disabled={saving}>{saving ? '登録中…' : amountValue > 0 ? `${yen(amountValue)} を登録` : '登録'}</button>
          )}
          <p className="hint" style={{ textAlign: 'center', margin: 0 }}>複数行の仕訳は <Link to="/journal/new">仕訳の入力</Link> から</p>
        </div>
      </div>
    </form>
  )
}

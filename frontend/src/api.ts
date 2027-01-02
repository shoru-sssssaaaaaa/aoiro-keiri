export type Side = 'D' | 'C'

export interface Account {
  id: number
  code: string
  name: string
  category: 'ASSET' | 'LIABILITY' | 'EQUITY' | 'REVENUE' | 'EXPENSE'
  statementLine: string | null
  defaultTaxCode: string | null
  active: boolean
}

export interface TaxCategory {
  code: string
  name: string
  kind: 'SALES' | 'PURCHASE' | 'NONE'
  rate: number
}

export interface JournalLineInput {
  side: Side
  accountId: number
  amount: number
  taxCode?: string
  memo?: string
}

export interface JournalEntryInput {
  entryDate: string
  description: string
  partner?: string
  partnerInvoiceNo?: string
  kind?: string
  /** 買った物に資産管理番号を付ける（新しく登録するときだけ） */
  equipment?: EquipmentIssue
  lines: JournalLineInput[]
}

export interface EquipmentIssue {
  quantity: number
  /** 自分で決めた番号（1つのときだけ）。なければ自動 */
  assetNo?: string
}

/** 資産管理番号を付けた備品1つ */
export interface Equipment {
  id: number
  assetNo: string
  name: string
  acquiredOn: string | null
  cost: number | null
  location: string | null
  memo: string | null
  entryId: number | null
  /** 買ったときの仕訳が削除されている */
  entryDeleted: boolean
  /** 最後に棚卸しで確かめた日 */
  lastCheckedOn: string | null
  disposedOn: string | null
  version: number
}

export type EquipmentInput = Pick<Equipment, 'name' | 'acquiredOn' | 'cost' | 'location' | 'memo' | 'disposedOn'> & { assetNo: string | null; version?: number }

export interface JournalEntry {
  id: number
  entryDate: string
  description: string
  partner: string | null
  partnerInvoiceNo: string | null
  kind: string
  version: number
  deleted: boolean
  lines: (JournalLineInput & { lineNo: number; accountName: string; taxCode: string })[]
  receiptIds: number[]
}

export interface Receipt {
  id: number
  entryId: number | null
  originalFilename: string
  contentType: string
  sha256: string
  sizeBytes: number
  transactionDate: string | null
  amount: number | null
  partner: string | null
  uploadedAt: string
  /** 取引にひも付けられる（未ひも付け、またはひも付け先が削除済み。「経費にしない」は除く） */
  linkable: boolean
  /** 請求書から作った PDF なら、その請求書 */
  invoiceId: number | null
  /** 削除した日時と人。削除していなければ null */
  deletedAt: string | null
  deletedBy: string | null
}

/** 撮るだけ受信箱。PENDING/ANALYZING は AI が読み取り中、READY は確認待ち、FAILED は読み取り失敗（手で入力できる） */
export type InboxStatus = 'PENDING' | 'ANALYZING' | 'READY' | 'FAILED' | 'DONE' | 'DISMISSED'

export interface InboxItem {
  id: number
  receiptId: number
  status: InboxStatus
  suggestion: ReceiptSuggestion | null
  error: string | null
  contentType: string
  originalFilename: string
  createdAt: string
  entryId: number | null
}

/** 「面倒を減らす」の案。needsApproval は、始める前に頼んだ人の OK がいるもの */
export interface ChoreProposal {
  title: string
  benefit: string
  steps: string[]
  needsApproval: boolean
}

/** 面倒だった作業。proposals が null なら案はまだない。chosen は選んだ案の番号 */
export interface Chore {
  id: number
  body: string
  proposals: ChoreProposal[] | null
  chosen: number | null
  doneAt: string | null
  /** AI が考えている */
  thinking: boolean
  /** OK がいる方法に、会社管理者が OK と答えた */
  approved: boolean
  /** 案が出なかった理由 */
  error: string | null
}

/** この7日間の結果 */
export interface WeeklyReport {
  receiptsDone: number
  receiptsWaiting: number
  bought: string[]
  toBuy: string[]
  /** 30日以内か過ぎた期限のうち、済ませていないもの */
  deadlines: Errand[]
}

/** 「今週のしごと」の買う物（BUY）と、期限のある用事（DEADLINE） */
export interface Errand {
  id: number
  kind: 'BUY' | 'DEADLINE'
  title: string
  note: string | null
  url: string | null
  dueOn: string | null
  doneAt: string | null
  receiptId: number | null
}

export interface TrialBalanceRow {
  accountId: number
  code: string
  name: string
  category: string
  debit: number
  credit: number
  balance: number
}

export interface ProfitAndLoss {
  year: number
  revenue: TrialBalanceRow[]
  expenses: TrialBalanceRow[]
  totalRevenue: number
  totalExpenses: number
  incomeBeforeBlueDeduction: number
}

export interface ConsumptionTaxResult {
  method: string
  taxableBase10: number
  taxableBase8: number
  nationalTaxOnSales: number
  deemedInputTax: number
  nationalTaxPayable: number
  localTaxPayable: number
  totalPayable: number
}

export interface HouseholdAdjustment {
  ruleId: number
  ruleName: string
  accountId: number
  accountName: string
  total: number
  businessRatio: number
  privatePortion: number
}

export type RatioBasis = 'AREA' | 'TIME' | 'OTHER'

export interface HouseholdRuleInput {
  name: string
  accountId: number
  keyword: string | null
  businessRatio: number
  basis: RatioBasis
  basisBusiness: number | null
  basisTotal: number | null
  memo: string | null
}

export interface HouseholdRule extends HouseholdRuleInput {
  id: number
}

export interface MonthlyPaymentInput {
  name: string
  accountId: number
  keyword: string | null
  /** 支払日のめやす。31 は月末、null は決まっていない */
  dueDay: number | null
  /** yyyy-MM */
  startMonth: string
  endMonth: string | null
}

export interface MonthlyPaymentMonth {
  month: string
  entries: { id: number; date: string; amount: number }[]
  skipped: boolean
}

/** 毎月の支払いと、月ごとの記帳の状態 */
export interface MonthlyPayment extends MonthlyPaymentInput {
  id: number
  accountName: string
  months: MonthlyPaymentMonth[]
  /** 前回の内容（登録の初期値に使う） */
  last: { date: string; fixedAmount: number | null; partner: string | null; partnerInvoiceNo: string | null; taxCode: string; paymentCode: string | null } | null
}

export interface MonthlySuggestion {
  name: string
  keyword: string
  accountId: number
  accountName: string
  dueDay: number
  startMonth: string
  amount: number
}

export interface HouseholdRuleProposal {
  name: string
  accountCode: string
  keyword: string | null
  businessRatio: number
  source: string
}

export interface PreviousReturnSummary {
  year: number | null
  proposals: HouseholdRuleProposal[]
  expenses: { accountCode: string | null; label: string; amount: number }[]
  notes: string[]
}

export interface FixedAsset {
  id: number
  name: string
  accountId: number
  acquiredOn: string
  serviceStart: string
  cost: number
  usefulLife: number
  method: 'STRAIGHT_LINE' | 'LUMP_SUM_3Y' | 'SMALL_AMOUNT'
  businessRatio: number
  disposedOn: string | null
  memo: string | null
}

export interface DepreciationRow {
  asset: FixedAsset
  result: { year: number; openingBookValue: number; depreciation: number; deductible: number; closingBookValue: number }
}

export interface OpeningBalance {
  accountId: number
  amount: number
}

export interface StatementLine {
  label: string
  amount: number
}

export interface BalanceSheetRow {
  accountId: number
  name: string
  opening: number
  closing: number
}

export interface BlueReturnStatement {
  year: number
  sales: number
  purchases: number
  grossProfit: number
  expenses: StatementLine[]
  totalExpenses: number
  miscIncome: number
  incomeBeforeBlueDeduction: number
  blueDeductionMaximum: number
  blueDeduction: number
  income: number
  monthly: { month: number; sales: number; purchases: number }[]
  depreciation: DepreciationRow[]
  rent: { partner: string; total: number; deductible: number }[]
  balanceSheet: {
    assets: BalanceSheetRow[]
    liabilities: BalanceSheetRow[]
    capitalOpening: number
    capitalClosing: number
    incomeBeforeBlueDeduction: number
    totalAssetsOpening: number
    totalAssetsClosing: number
    totalLiabilitiesAndCapitalOpening: number
    totalLiabilitiesAndCapitalClosing: number
  }
}

export interface HistoryItem {
  version: number
  operation: 'CREATE' | 'UPDATE' | 'DELETE'
  changedAt: string
  snapshot: string
}

export interface ImportRule {
  id: number
  keyword: string
  accountId: number
  taxCode: string
  partner: string | null
}

export interface ImportRow {
  entryDate: string
  description: string
  partner?: string
  amount: number
  direction: 'OUT' | 'IN'
  sourceAccountId: number
  counterAccountId: number
  taxCode: string
  importKey: string
}

/** 請求元（自分）の情報と振込先 */
export interface InvoiceIssuer {
  name: string
  address: string
  phone: string
  email: string
  registrationNo: string
  bankName: string
  branchName: string
  accountType: string
  accountNumber: string
  accountHolder: string
  feeBearer: string
}

/** saved が false なら未保存（issuer は申告者情報から作った下書きで、請求書には入らない） */
export interface InvoiceIssuerSettings {
  issuer: InvoiceIssuer
  saved: boolean
}

export interface InvoiceItem {
  name: string
  amount: number
}

export type InvoiceTaxMode = 'EXCLUSIVE' | 'INCLUSIVE'

export interface InvoiceInput {
  invoiceNo: string
  title: string
  issueDate: string
  clientName: string
  clientHonorific: string
  periodFrom: string | null
  periodTo: string | null
  items: InvoiceItem[]
  taxMode: InvoiceTaxMode
  taxRate: number
  withholding: boolean
  withholdingAmount: number | null
  dueDate: string | null
  notes: string
  issuer: InvoiceIssuer
}

export interface InvoiceTotals {
  subtotal: number
  tax: number
  total: number
  withholdingTax: number
  billed: number
}

export interface InvoiceEntryRef {
  id: number
  entryDate: string
  amount: number
  deleted: boolean
  /** 売掛金（後日入金）で記帳した額。0 なら入金済みとして記帳してある */
  receivable: number
}

export interface Invoice {
  id: number
  input: InvoiceInput
  totals: InvoiceTotals
  version: number
  issued: boolean
  receiptId: number | null
  receiptCount: number
  entry: InvoiceEntryRef | null
  paidEntry: InvoiceEntryRef | null
  /** この請求書から次の月の下書きを作ってある */
  nextCreated: boolean
  /** 「この月は作らない」と決めた最後の月（yyyy-MM） */
  nextSkippedMonth: string | null
  /** 今の内容で送ってよいと、会社管理者が答えた */
  sendApproved: boolean
  /** 今の内容で取引先に送った */
  sent: boolean
  createdAt: string
  updatedAt: string
  /** 削除した日時と人。削除していなければ null */
  deletedAt: string | null
  deletedBy: string | null
}

export class ApiError extends Error {
  status: number
  errors: string[]
  constructor(status: number, errors: string[]) {
    super(errors.join('\n'))
    this.status = status
    this.errors = errors
  }
}

/** ログインが切れた（401）ときに画面へ知らせるイベント */
export const UNAUTHORIZED_EVENT = 'keiri:unauthorized'

/** エラー（JSON）を ApiError にして投げる fetch */
async function rawFetch(path: string, init?: RequestInit): Promise<Response> {
  const headers = new Headers(init?.headers)
  // サーバーは書き込みにこのヘッダーを求める（他のサイトからの書き込み対策）
  headers.set('X-Requested-With', 'aoiro-keiri')
  const res = await fetch(`/api${path}`, { credentials: 'same-origin', ...init, headers })
  if (res.status === 401 && !path.startsWith('/auth/')) window.dispatchEvent(new Event(UNAUTHORIZED_EVENT))
  if (!res.ok) {
    let errors = [`エラー (${res.status})`]
    try {
      const body = await res.json()
      if (Array.isArray(body.errors)) errors = body.errors
    } catch {
      /* 本文なし */
    }
    throw new ApiError(res.status, errors)
  }
  return res
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await rawFetch(path, init)
  if (res.status === 204) return undefined as T
  return res.json() as Promise<T>
}

const json = (method: string, body: unknown): RequestInit => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
})

export interface ReceiptSuggestion {
  transactionDate: string | null
  totalAmount: number | null
  partner: string | null
  invoiceNo: string | null
  amount10: number | null
  amount8: number | null
  accountCode: string | null
  description: string | null
  notes: string[]
}

let currentCompanyId: number | null = null

/** 帳簿を開いている会社。以降の api.* はこの会社の帳簿を読み書きする */
export function setCurrentCompany(id: number | null) {
  currentCompanyId = id
}

const companyPath = (path: string) => {
  if (currentCompanyId === null) throw new ApiError(0, ['会社が選ばれていません'])
  return `/companies/${currentCompanyId}${path}`
}

/** 開いている会社の帳簿へのリクエスト */
const cr = <T>(path: string, init?: RequestInit) => request<T>(companyPath(path), init)

export type Role = 'ADMIN' | 'ACCOUNTANT'

export const ROLE_LABEL: Record<Role, string> = { ADMIN: '会社管理者', ACCOUNTANT: '経理担当' }

export interface User {
  id: number
  loginId: string
  displayName: string
  superAdmin: boolean
  active: boolean
}

export interface CompanyAccess {
  id: number
  name: string
  role: Role
  /** false はシステム管理者としてメンバー外から開いている */
  member: boolean
}

export interface Me {
  user: User
  companies: CompanyAccess[]
}

export interface Company {
  id: number
  name: string
  consumptionTaxMethod: string
  memberCount: number
  adminCount: number
}

export interface Member {
  userId: number
  loginId: string
  displayName: string
  role: Role
  active: boolean
}

/** ログイン・ユーザー・会社の管理（会社の帳簿の外） */
export const auth = {
  me: () => request<Me>('/me'),
  login: (loginId: string, password: string) => request<Me>('/auth/login', json('POST', { loginId, password })),
  logout: () => request<void>('/auth/logout', { method: 'POST' }),
  changePassword: (currentPassword: string, newPassword: string) =>
    request<void>('/me/password', json('PUT', { currentPassword, newPassword })),

  // システム管理者
  companies: () => request<Company[]>('/admin/companies'),
  createCompany: (name: string, adminUserId?: number) =>
    request<Company>('/admin/companies', json('POST', { name, adminUserId })),
  users: () => request<User[]>('/admin/users'),
  createUser: (input: { loginId: string; displayName: string; password: string; superAdmin: boolean }) =>
    request<User>('/admin/users', json('POST', input)),
  updateUser: (id: number, change: Partial<Pick<User, 'displayName' | 'superAdmin' | 'active'>> & { password?: string }) =>
    request<User>(`/admin/users/${id}`, json('PUT', change)),

  // 会社（id を指定）
  settings: (companyId: number) => request<Company>(`/companies/${companyId}/settings`),
  updateSettings: (companyId: number, input: { name: string; consumptionTaxMethod?: string }) =>
    request<Company>(`/companies/${companyId}/settings`, json('PUT', input)),
  members: (companyId: number) => request<Member[]>(`/companies/${companyId}/members`),
  addMember: (companyId: number, input: { loginId: string; role: Role; displayName?: string; password?: string }) =>
    request<Member>(`/companies/${companyId}/members`, json('POST', input)),
  setRole: (companyId: number, userId: number, role: Role) =>
    request<Member>(`/companies/${companyId}/members/${userId}`, json('PUT', { role })),
  removeMember: (companyId: number, userId: number) =>
    request<void>(`/companies/${companyId}/members/${userId}`, { method: 'DELETE' }),
}


// ---- 確定申告（所得税） ----

export interface RefundAccount {
  bankName: string
  /** 1 銀行, 2 金庫, 3 組合, 4 農協, 5 漁協 */
  bankKind: number
  branchName: string
  /** 1 本店, 2 支店, 3 本所, 4 支所, 5 出張所 */
  branchKind: number
  /** 1 普通, 2 当座, 3 納税準備, 6 貯蓄 */
  accountType: number
  accountNumber: string
  yuchoSymbol: string
  yuchoNumber: string
}

export interface TaxFiler {
  name: string
  nameKana: string
  birthDate: string | null
  phone: string
  zipCode: string
  address: string
  jan1Address: string
  businessAddress: string
  occupation: string
  tradeName: string
  taxOfficeCode: string
  taxOfficeName: string
  etaxUserId: string
  refundAccount: RefundAccount
}

export interface PremiumItem { kind: string; amount: number }
export interface DonationItem { name: string; address: string; amount: number; hometown: boolean }

/** 本業などの給与（源泉徴収票1枚分） */
export interface SalarySlip {
  payer: string
  /** 法人番号または所在地 */
  payerLocation: string
  revenue: number
  withheld: number
  /** 給与から差し引かれた社会保険料 */
  socialInsurance: number
  yearEndAdjusted: boolean
}

/** 0 なし, 1 障害者, 2 特別障害者 */
export type DisabilityKind = 0 | 1 | 2

export interface SpouseInfo {
  name: string
  birthDate: string
  /** 合計所得金額（見積） */
  income: number
  disability: DisabilityKind
  livingTogether: boolean
  address: string
}

export interface Dependent extends SpouseInfo {
  relation: string
}

export interface IncomeTaxInputs {
  socialInsurance: PremiumItem[]
  smallBusinessMutualAid: PremiumItem[]
  lifeInsurance: { newGeneral: number; oldGeneral: number; newPension: number; oldPension: number; careMedical: number }
  earthquakeInsurance: { earthquake: number; oldLongTerm: number }
  donations: DonationItem[]
  prepaidTax: number
  blueDeductionMaximum: number
  /** 住民税の徴収方法 1 特別徴収, 2 自分で納付 */
  residentTaxCollection: number
  /** 副業モード: 本業などの給与。空なら事業所得だけ */
  salaries: SalarySlip[]
  spouse: SpouseInfo | null
  dependents: Dependent[]
  /** 源泉徴収された報酬の支払者 → 法人番号または所在地 */
  payerLocations: Record<string, string>
}

export interface IncomeTaxResult {
  year: number
  businessRevenue: number
  businessIncome: number
  salaryRevenue: number
  salaryDeduction: number
  incomeAdjustmentDeduction: number
  salaryIncome: number
  totalIncome: number
  socialInsuranceDeduction: number
  smallBusinessMutualAidDeduction: number
  lifeInsuranceDeduction: number
  earthquakeInsuranceDeduction: number
  disabilityDeduction: number
  spouseDeduction: number
  spouseSpecial: boolean
  dependentDeduction: number
  basicDeduction: number
  subtotalDeductions: number
  donationDeduction: number
  totalDeductions: number
  taxableIncome: number
  incomeTax: number
  incomeTaxAfterCredits: number
  reconstructionTax: number
  totalIncomeTax: number
  withholdingTax: number
  salaryWithholdingTax: number
  declaredTax: number
  prepaidTax: number
  taxDue: number
  refund: number
  blueDeduction: number
}

export type CheckLevel = 'OK' | 'WARN' | 'ERROR' | 'INFO'
export interface ReturnCheck { level: CheckLevel; title: string; detail: string; link: string | null }

export interface CertifiedDonation { name: string; date: string | null; amount: number; hometown: boolean }

/** 読み込んだ寄附金控除の証明書（XML） */
export interface DonationCertificate {
  id: number
  fileName: string
  formId: string
  donorName: string
  issuer: string
  donations: CertifiedDonation[]
  total: number
  /** true 署名OK, false 不一致, null 確かめられない */
  signatureValid: boolean | null
}

export interface IncomeTaxReturn {
  year: number
  filer: TaxFiler
  inputs: IncomeTaxInputs
  withholding: { payer: string; revenue: number; withheld: number; location: string }[]
  certificates: DonationCertificate[]
  result: IncomeTaxResult
  hometownDonations: number
  checks: ReturnCheck[]
}

export interface ConsumptionTaxInputs { basePeriodSales: number; interimNational: number; interimLocal: number }

export interface ConsumptionTaxFigures {
  method: string
  sales8: number; sales10: number; salesTotal: number
  base8: number; base10: number; base: number
  tax8: number; tax10: number; tax: number
  deduction8: number; deduction10: number; deduction: number
  shortfallRefund: number
  netTax: number
  interimNational: number
  nationalPayable: number
  nationalInterimRefund: number
  taxableSalesForRatio: number
  allSalesForRatio: number
  localBase: number
  localTax: number
  interimLocal: number
  localPayable: number
  localInterimRefund: number
  total: number
}

export interface ConsumptionTaxReturn {
  year: number
  method: 'SPECIAL_20' | 'SPECIAL_30' | 'SIMPLIFIED' | 'GENERAL'
  inputs: ConsumptionTaxInputs
  figures: ConsumptionTaxFigures | null
  xtxSupported: boolean
  checks: ReturnCheck[]
}

// ---- 税金の見込みと節税シミュレーター ----

/** 「もし〜したら」。今の帳簿・申告の入力に足す金額 */
export interface OutlookScenario {
  sales: number
  expenses: number
  donations: number
  /** iDeCo・小規模企業共済 */
  mutualAid: number
  /** 青色申告特別控除の上限を変える。null なら今のまま */
  blueDeductionMaximum: number | null
}

export interface OutlookRequest {
  expectedSales: number
  expectedExpenses: number
  scenario: OutlookScenario
  includeBusinessTax: boolean
}

export interface TaxOutlook {
  sales: number
  expenses: number
  incomeBeforeBlueDeduction: number
  incomeTax: IncomeTaxResult
  residentTax: {
    totalDeductions: number
    taxableIncome: number
    adjustmentCredit: number
    donationCredit: number
    incomeLevy: number
    flatLevy: number
    total: number
    hometownLimit: number
  }
  businessTax: number
  consumptionTax: number | null
  total: number
}

export type LeverKind = 'SALES' | 'EXPENSES' | 'DONATIONS' | 'MUTUAL_AID' | 'BLUE_DEDUCTION'

export interface TaxOutlookReport {
  year: number
  base: TaxOutlook
  simulated: TaxOutlook
  /** 条件を1つだけ変えたときの効果。マイナスは減る */
  effects: { kind: LeverKind; amount: number; taxChange: number; cashChange: number }[]
  cashChange: number
  /** 給与だけのときと比べて、事業で増えた税金。給与がなければ null */
  taxFromBusiness: number | null
  hometownDonated: number
  /** 上限の目安まで寄附したときの自己負担 */
  hometownBurden: number
  blueDeductionMaximum: number
  pendingDepreciation: number
  pendingHousehold: number
  forecast: { sales: number; expenses: number } | null
  provisionalFrom: number | null
  inputsMissing: boolean
  uncountedRelatives: string[]
}

/** ファイルを受け取るリクエスト（エラーは JSON） */
async function download(path: string, init: RequestInit): Promise<{ blob: Blob; filename: string }> {
  const res = await rawFetch(path, init)
  const disposition = res.headers.get('Content-Disposition') ?? ''
  const filename = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? 'download'
  return { blob: await res.blob(), filename }
}

/** AI に質問する。答えはできたところから届くので、レスポンスの本文をそのまま返す */
export async function openChat(messages: { role: 'user' | 'assistant'; text: string }[], screen: string, signal: AbortSignal): Promise<ReadableStream<Uint8Array>> {
  const res = await rawFetch(companyPath('/ai/chat'), { ...json('POST', { messages, screen }), signal })
  if (!res.body) throw new Error('答えを受け取れませんでした')
  return res.body
}

export const api = {
  aiStatus: () => cr<{ enabled: boolean; model: string | null; chat: boolean }>('/ai/status'),
  receiptSuggestion: (file: Blob, name: string) => {
    const form = new FormData()
    form.append('file', file, name)
    return cr<ReceiptSuggestion>('/ai/receipt-suggestion', { method: 'POST', body: form })
  },
  /** 計算するだけで、何も保存しない */
  taxOutlook: (year: number, request: Partial<OutlookRequest> = {}) => cr<TaxOutlookReport>(`/tax-outlook/${year}`, json('POST', request)),
  accounts: () => cr<Account[]>('/accounts'),
  taxCategories: () => cr<TaxCategory[]>('/tax-categories'),

  journalEntries: (year: number) => cr<JournalEntry[]>(`/journal-entries?year=${year}`),
  createEntry: (input: JournalEntryInput) => cr<JournalEntry>('/journal-entries', json('POST', input)),
  getEntry: (id: number) => cr<JournalEntry>(`/journal-entries/${id}`),
  updateEntry: (id: number, version: number, entry: JournalEntryInput) =>
    cr<JournalEntry>(`/journal-entries/${id}`, json('PUT', { version, entry })),
  entryHistory: (id: number) => cr<HistoryItem[]>(`/journal-entries/${id}/history`),
  deleteEntry: (id: number, version: number) =>
    cr<void>(`/journal-entries/${id}?version=${version}`, { method: 'DELETE' }),
  /** 仕訳と、それに付けた資産管理番号を消す（登録した直後の取り消しなど） */
  undoEntry: (id: number, version: number) =>
    cr<void>(`/journal-entries/${id}?version=${version}&withEquipment=true`, { method: 'DELETE' }),

  equipment: (entryId?: number) => cr<Equipment[]>(`/equipment${entryId ? `?entryId=${entryId}` : ''}`),
  nextAssetNo: () => cr<{ assetNo: string }>('/equipment/next-number'),
  createEquipment: (input: EquipmentInput) => cr<Equipment>('/equipment', json('POST', input)),
  updateEquipment: (id: number, input: EquipmentInput) => cr<Equipment>(`/equipment/${id}`, json('PUT', input)),
  /** 棚卸しで確かめた日を記録する。null で取り消す */
  checkEquipment: (id: number, date: string | null) => cr<Equipment>(`/equipment/${id}/check`, json('PUT', { date })),
  deleteEquipment: (id: number) => cr<void>(`/equipment/${id}`, { method: 'DELETE' }),
  /** 登録済みの仕訳に資産管理番号を付ける */
  issueEquipment: (entryId: number, issue: EquipmentIssue) => cr<Equipment[]>(`/journal-entries/${entryId}/equipment`, json('POST', issue)),

  monthlyPayments: (year: number) => cr<{ payments: MonthlyPayment[]; suggestions: MonthlySuggestion[] }>(`/monthly-payments?year=${year}`),
  createMonthlyPayment: (input: MonthlyPaymentInput) => cr<{ id: number }>('/monthly-payments', json('POST', input)),
  updateMonthlyPayment: (id: number, input: MonthlyPaymentInput) => cr<void>(`/monthly-payments/${id}`, json('PUT', input)),
  deleteMonthlyPayment: (id: number) => cr<void>(`/monthly-payments/${id}`, { method: 'DELETE' }),
  /** 「この月は支払いなし」を付ける・外す */
  skipMonthlyPayment: (id: number, month: string, skipped: boolean) =>
    cr<void>(`/monthly-payments/${id}/skips/${month}`, { method: skipped ? 'PUT' : 'DELETE' }),

  searchReceipts: (params: Record<string, string>) => {
    const q = new URLSearchParams(Object.entries(params).filter(([, v]) => v !== ''))
    return cr<Receipt[]>(`/receipts?${q}`)
  },
  uploadReceipt: (file: File, meta: { entryId?: number; transactionDate?: string; amount?: number; partner?: string }) => {
    const form = new FormData()
    Object.entries(meta).forEach(([k, v]) => v !== undefined && v !== '' && form.append(k, String(v)))
    form.append('file', file)
    return cr<Receipt>('/receipts', { method: 'POST', body: form })
  },
  receiptFileUrl: (id: number) => `/api${companyPath(`/receipts/${id}/file`)}`,
  /** 取引にまだひも付いていない証憑（スマホから写真だけ送ったものなど） */
  unlinkedReceipts: () => cr<Receipt[]>('/receipts?unlinked=true'),
  getReceipt: (id: number) => cr<Receipt>(`/receipts/${id}`),
  /** 削除（「削除済み」に移る）と、元に戻す */
  deleteReceipt: (id: number) => cr<void>(`/receipts/${id}`, { method: 'DELETE' }),
  restoreReceipt: (id: number) => cr<void>(`/receipts/${id}/restore`, { method: 'POST' }),
  attachReceipt: (id: number, entryId: number) => cr<void>(`/receipts/${id}/entry`, json('PUT', { entryId })),
  /** 間違えたひも付けを外して「ひも付け待ち」に戻す */
  detachReceipt: (id: number, entryId: number) => cr<void>(`/receipts/${id}/entry?entryId=${entryId}`, { method: 'DELETE' }),
  inbox: () => cr<InboxItem[]>('/inbox'),
  /** 原本は証憑としてそのまま保存し、aiImage（縮小した JPEG）を AI に読ませる */
  inboxUpload: (file: File, aiImage?: Blob) => {
    const form = new FormData()
    form.append('file', file, file.name)
    if (aiImage) form.append('aiImage', aiImage, 'receipt.jpg')
    return cr<InboxItem>('/inbox', { method: 'POST', body: form })
  },
  inboxPost: (id: number, entry: JournalEntryInput) =>
    cr<{ item: InboxItem; entry: JournalEntry }>(`/inbox/${id}/post`, json('POST', { entry })),
  inboxUndo: (id: number, version: number) => cr<InboxItem>(`/inbox/${id}/undo`, json('POST', { version })),
  inboxDismiss: (id: number) => cr<InboxItem>(`/inbox/${id}/dismiss`, { method: 'POST' }),
  inboxRetry: (id: number) => cr<InboxItem>(`/inbox/${id}/retry`, { method: 'POST' }),

  /** これからの買う物と期限のある用事 */
  errands: () => cr<Errand[]>('/errands'),
  createErrand: (input: Pick<Errand, 'kind' | 'title' | 'note' | 'url' | 'dueOn'>) => cr<Errand>('/errands', json('POST', input)),
  errandDone: (id: number, receiptId?: number) => cr<Errand>(`/errands/${id}/done`, json('POST', { receiptId })),
  reopenErrand: (id: number) => cr<Errand>(`/errands/${id}/reopen`, { method: 'POST' }),
  deleteErrand: (id: number) => cr<void>(`/errands/${id}`, { method: 'DELETE' }),

  /** 期限のある用事を、頼んだ人が済ませた */
  settleErrand: (id: number) => cr<Errand>(`/errands/${id}/settle`, { method: 'POST' }),
  unsettleErrand: (id: number) => cr<Errand>(`/errands/${id}/unsettle`, { method: 'POST' }),
  weeklyReport: () => cr<WeeklyReport>('/weekly-report'),

  chores: () => cr<Chore[]>('/chores'),
  createChore: (body: string) => cr<Chore>('/chores', json('POST', { body })),
  rewriteChore: (id: number, body: string) => cr<Chore>(`/chores/${id}`, json('PUT', { body })),
  /** AI に案を聞き始める。答えは裏で保存されるので、thinking が終わるまで chores を読み直す */
  proposeChore: (id: number) => cr<Chore>(`/chores/${id}/propose`, { method: 'POST' }),
  /** 案を選ぶ。null で選ぶ前に戻す */
  chooseProposal: (id: number, title: string | null) => cr<Chore>(`/chores/${id}/choice`, json('PUT', { title })),
  /** OK がいる方法への答え。会社管理者だけ */
  answerChore: (id: number, title: string, ok: boolean) => cr<Chore>(`/chores/${id}/answer`, json('PUT', { title, ok })),
  choreDone: (id: number) => cr<Chore>(`/chores/${id}/done`, { method: 'POST' }),
  reopenChore: (id: number) => cr<Chore>(`/chores/${id}/reopen`, { method: 'POST' }),
  deleteChore: (id: number) => cr<void>(`/chores/${id}`, { method: 'DELETE' }),
  monthlyReward: () => cr<{ amount: number | null }>('/monthly-reward'),
  /** 変更できるのは会社管理者だけ */
  saveMonthlyReward: (amount: number | null) => cr<{ amount: number | null }>('/monthly-reward', json('PUT', { amount })),

  profitAndLoss: (year: number) => cr<ProfitAndLoss>(`/reports/profit-and-loss?year=${year}`),
  trialBalance: (year: number) => cr<TrialBalanceRow[]>(`/reports/trial-balance?year=${year}`),
  consumptionTax: (year: number, method?: string) =>
    cr<ConsumptionTaxResult>(`/reports/consumption-tax?year=${year}${method ? `&method=${method}` : ''}`),
  householdRules: () => cr<HouseholdRule[]>('/household/rules'),
  createHouseholdRule: (input: HouseholdRuleInput) => cr<HouseholdRule>('/household/rules', json('POST', input)),
  updateHouseholdRule: (id: number, input: HouseholdRuleInput) => cr<HouseholdRule>(`/household/rules/${id}`, json('PUT', input)),
  deleteHouseholdRule: (id: number) => cr<void>(`/household/rules/${id}`, { method: 'DELETE' }),
  previousReturn: (files: File[]) => {
    const form = new FormData()
    files.forEach((f) => form.append('file', f, f.name))
    return cr<PreviousReturnSummary>('/ai/previous-return', { method: 'POST', body: form })
  },
  householdPreview: (year: number) => cr<HouseholdAdjustment[]>(`/closing/${year}/household`),
  createHousehold: (year: number) => cr<JournalEntry>(`/closing/${year}/household`, { method: 'POST' }),

  blueReturn: (year: number, deduction: number) =>
    cr<BlueReturnStatement>(`/reports/blue-return?year=${year}&deduction=${deduction}`),
  openingBalances: (year: number) => cr<OpeningBalance[]>(`/opening/${year}`),
  carryForward: (year: number) => cr<OpeningBalance[]>(`/opening/${year}/carry-forward`),
  saveOpening: (year: number, balances: OpeningBalance[]) =>
    cr<JournalEntry | undefined>(`/opening/${year}`, json('PUT', { balances })),
  createDepreciation: (year: number) => cr<JournalEntry>(`/closing/${year}/depreciation`, { method: 'POST' }),

  importRules: () => cr<ImportRule[]>('/import/rules'),
  saveImportRule: (rule: Omit<ImportRule, 'id' | 'partner'> & { partner?: string }) =>
    cr<ImportRule>('/import/rules', json('POST', rule)),
  deleteImportRule: (id: number) => cr<void>(`/import/rules/${id}`, { method: 'DELETE' }),
  existingImportKeys: (keys: string[]) =>
    cr<{ key: string; deleted: boolean }[]>('/import/existing-keys', json('POST', { keys })),
  importEntries: (rows: ImportRow[]) =>
    cr<{ created: number; skipped: number }>('/import/entries', json('POST', { rows })),

  taxFiler: () => cr<TaxFiler>('/tax-filer'),
  saveTaxFiler: (filer: TaxFiler) => cr<TaxFiler>('/tax-filer', json('PUT', filer)),
  incomeTaxReturn: (year: number) => cr<IncomeTaxReturn>(`/income-tax/${year}`),
  saveIncomeTaxInputs: (year: number, inputs: IncomeTaxInputs) => cr<IncomeTaxInputs>(`/income-tax/${year}/inputs`, json('PUT', inputs)),
  /** マイナンバーはこのリクエストでだけ送り、サーバーには保存しない */
  addDonationCertificate: (year: number, fileName: string, xml: string) =>
    cr<DonationCertificate>(`/income-tax/${year}/donation-certificates`, json('POST', { fileName, xml })),
  deleteDonationCertificate: (year: number, id: number) =>
    cr<void>(`/income-tax/${year}/donation-certificates/${id}`, { method: 'DELETE' }),
  donationCertificateUrl: (year: number, id: number) => `/api${companyPath(`/income-tax/${year}/donation-certificates/${id}/xml`)}`,
  incomeTaxXtx: (year: number, myNumber: string, familyNumbers: Record<string, string> = {}) =>
    download(companyPath(`/income-tax/${year}/xtx`), json('POST', { myNumber: myNumber || null, familyNumbers })),

  consumptionTaxReturn: (year: number) => cr<ConsumptionTaxReturn>(`/consumption-tax-return/${year}`),
  saveConsumptionTaxInputs: (year: number, inputs: ConsumptionTaxInputs) =>
    cr<ConsumptionTaxInputs>(`/consumption-tax-return/${year}/inputs`, json('PUT', inputs)),
  consumptionTaxXtx: (year: number, myNumber: string) =>
    download(companyPath(`/consumption-tax-return/${year}/xtx`), json('POST', { myNumber: myNumber || null })),

  invoices: (deleted = false) => cr<Invoice[]>(`/invoices${deleted ? '?deleted=true' : ''}`),
  invoice: (id: number) => cr<Invoice>(`/invoices/${id}`),
  /** prefer が空いていればそれ、なければ続きの番号。送ったあとで削除した請求書の番号も、使われているとみなす */
  nextInvoiceNumber: (prefer?: string | null) => cr<{ invoiceNo: string }>(`/invoices/next-number${prefer ? `?prefer=${encodeURIComponent(prefer)}` : ''}`),
  /** 請求書の発行元（会社の設定）。すべての請求書にこれが入る */
  invoiceIssuer: () => cr<InvoiceIssuerSettings>('/invoice-issuer'),
  /** 会社管理者だけが変更できる */
  saveInvoiceIssuer: (issuer: InvoiceIssuer) => cr<InvoiceIssuerSettings>('/invoice-issuer', json('PUT', issuer)),
  createInvoice: (invoice: InvoiceInput) => cr<Invoice>('/invoices', json('POST', { invoice })),
  updateInvoice: (id: number, version: number, invoice: InvoiceInput) =>
    cr<Invoice>(`/invoices/${id}`, json('PUT', { invoice, version })),
  /** 前の請求書から次の月の下書きを作る（同じ請求書からは1枚だけ） */
  createNextInvoice: (sourceId: number, invoice: InvoiceInput) => cr<Invoice>(`/invoices/${sourceId}/next`, json('POST', { invoice })),
  /** month（yyyy-MM）までは作らないと決める。null で取り消す */
  skipNextInvoice: (sourceId: number, month: string | null) => cr<Invoice>(`/invoices/${sourceId}/next-skip`, json('PUT', { month })),
  /** 削除（「削除済み」に移る）。entryIds は画面で見ている売上と入金の仕訳で、withEntries ならそれも削除する */
  deleteInvoice: (id: number, entryIds: number[], withEntries: boolean) =>
    cr<void>(`/invoices/${id}?entryIds=${entryIds.join(',')}&withEntries=${withEntries}`, { method: 'DELETE' }),
  restoreInvoice: (id: number) => cr<Invoice>(`/invoices/${id}/restore`, { method: 'POST' }),
  /** 保存せずに PDF を作る（確認用） */
  previewInvoice: (invoice: InvoiceInput, id?: number) =>
    download(companyPath(`/invoices/preview${id ? `?id=${id}` : ''}`), json('POST', invoice)),
  /** PDF を作って証憑として保存する */
  /** 取引先に送ってよいと答える（会社管理者だけ）。アプリから送ることはない */
  approveInvoice: (i: Pick<Invoice, 'id' | 'version'>, value: boolean) => cr<Invoice>(`/invoices/${i.id}/send-approval`, json('PUT', { version: i.version, value })),
  markInvoiceSent: (i: Pick<Invoice, 'id' | 'version'>, value: boolean) => cr<Invoice>(`/invoices/${i.id}/sent`, json('PUT', { version: i.version, value })),
  issueInvoice: (id: number) => cr<Invoice>(`/invoices/${id}/issue`, { method: 'POST' }),
  bookInvoice: (id: number, entryDate: string, payment: 'RECEIVABLE' | 'PERSONAL' | 'BANK' | 'CASH', paidOn?: string) =>
    cr<Invoice>(`/invoices/${id}/book`, json('POST', { entryDate, payment, paidOn })),
  linkInvoice: (id: number, entryId: number) => cr<Invoice>(`/invoices/${id}/entry`, json('PUT', { entryId })),
  unlinkInvoice: (id: number) => cr<Invoice>(`/invoices/${id}/entry`, { method: 'DELETE' }),
  invoicePayment: (id: number, entryDate: string, account: 'PERSONAL' | 'BANK' | 'CASH') =>
    cr<Invoice>(`/invoices/${id}/payment`, json('POST', { entryDate, account })),

  fixedAssets: () => cr<FixedAsset[]>('/fixed-assets'),
  createFixedAsset: (input: Omit<FixedAsset, 'id' | 'disposedOn'>) =>
    cr<FixedAsset>('/fixed-assets', json('POST', input)),
  depreciation: (year: number) => cr<DepreciationRow[]>(`/fixed-assets/depreciation?year=${year}`),
}

export const yen = (n: number) => `${n.toLocaleString('ja-JP')} 円`
export const today = () => new Date().toLocaleDateString('sv-SE') // yyyy-MM-dd

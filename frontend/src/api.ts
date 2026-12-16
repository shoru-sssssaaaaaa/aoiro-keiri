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
  lines: JournalLineInput[]
}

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

export class ApiError extends Error {
  status: number
  errors: string[]
  constructor(status: number, errors: string[]) {
    super(errors.join('\n'))
    this.status = status
    this.errors = errors
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`/api${path}`, { credentials: 'same-origin', ...init })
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

export const api = {
  aiStatus: () => request<{ enabled: boolean; model: string | null }>('/ai/status'),
  receiptSuggestion: (file: Blob, name: string) => {
    const form = new FormData()
    form.append('file', file, name)
    return request<ReceiptSuggestion>('/ai/receipt-suggestion', { method: 'POST', body: form })
  },
  accounts: () => request<Account[]>('/accounts'),
  taxCategories: () => request<TaxCategory[]>('/tax-categories'),

  journalEntries: (year: number) => request<JournalEntry[]>(`/journal-entries?year=${year}`),
  createEntry: (input: JournalEntryInput) => request<JournalEntry>('/journal-entries', json('POST', input)),
  getEntry: (id: number) => request<JournalEntry>(`/journal-entries/${id}`),
  updateEntry: (id: number, version: number, entry: JournalEntryInput) =>
    request<JournalEntry>(`/journal-entries/${id}`, json('PUT', { version, entry })),
  entryHistory: (id: number) => request<HistoryItem[]>(`/journal-entries/${id}/history`),
  deleteEntry: (id: number, version: number) =>
    request<void>(`/journal-entries/${id}?version=${version}`, { method: 'DELETE' }),

  searchReceipts: (params: Record<string, string>) => {
    const q = new URLSearchParams(Object.entries(params).filter(([, v]) => v !== ''))
    return request<Receipt[]>(`/receipts?${q}`)
  },
  uploadReceipt: (file: File, meta: { entryId?: number; transactionDate?: string; amount?: number; partner?: string }) => {
    const form = new FormData()
    Object.entries(meta).forEach(([k, v]) => v !== undefined && v !== '' && form.append(k, String(v)))
    form.append('file', file)
    return request<Receipt>('/receipts', { method: 'POST', body: form })
  },
  receiptFileUrl: (id: number) => `/api/receipts/${id}/file`,

  profitAndLoss: (year: number) => request<ProfitAndLoss>(`/reports/profit-and-loss?year=${year}`),
  trialBalance: (year: number) => request<TrialBalanceRow[]>(`/reports/trial-balance?year=${year}`),
  consumptionTax: (year: number, method?: string) =>
    request<ConsumptionTaxResult>(`/reports/consumption-tax?year=${year}${method ? `&method=${method}` : ''}`),
  householdRules: () => request<HouseholdRule[]>('/household/rules'),
  createHouseholdRule: (input: HouseholdRuleInput) => request<HouseholdRule>('/household/rules', json('POST', input)),
  updateHouseholdRule: (id: number, input: HouseholdRuleInput) => request<HouseholdRule>(`/household/rules/${id}`, json('PUT', input)),
  deleteHouseholdRule: (id: number) => request<void>(`/household/rules/${id}`, { method: 'DELETE' }),
  previousReturn: (files: File[]) => {
    const form = new FormData()
    files.forEach((f) => form.append('file', f, f.name))
    return request<PreviousReturnSummary>('/ai/previous-return', { method: 'POST', body: form })
  },
  householdPreview: (year: number) => request<HouseholdAdjustment[]>(`/closing/${year}/household`),
  createHousehold: (year: number) => request<JournalEntry>(`/closing/${year}/household`, { method: 'POST' }),

  blueReturn: (year: number, deduction: number) =>
    request<BlueReturnStatement>(`/reports/blue-return?year=${year}&deduction=${deduction}`),
  openingBalances: (year: number) => request<OpeningBalance[]>(`/opening/${year}`),
  carryForward: (year: number) => request<OpeningBalance[]>(`/opening/${year}/carry-forward`),
  saveOpening: (year: number, balances: OpeningBalance[]) =>
    request<JournalEntry | undefined>(`/opening/${year}`, json('PUT', { balances })),
  createDepreciation: (year: number) => request<JournalEntry>(`/closing/${year}/depreciation`, { method: 'POST' }),

  importRules: () => request<ImportRule[]>('/import/rules'),
  saveImportRule: (rule: Omit<ImportRule, 'id' | 'partner'> & { partner?: string }) =>
    request<ImportRule>('/import/rules', json('POST', rule)),
  deleteImportRule: (id: number) => request<void>(`/import/rules/${id}`, { method: 'DELETE' }),
  existingImportKeys: (keys: string[]) =>
    request<{ key: string; deleted: boolean }[]>('/import/existing-keys', json('POST', { keys })),
  importEntries: (rows: ImportRow[]) =>
    request<{ created: number; skipped: number }>('/import/entries', json('POST', { rows })),

  fixedAssets: () => request<FixedAsset[]>('/fixed-assets'),
  createFixedAsset: (input: Omit<FixedAsset, 'id' | 'disposedOn'>) =>
    request<FixedAsset>('/fixed-assets', json('POST', input)),
  depreciation: (year: number) => request<DepreciationRow[]>(`/fixed-assets/depreciation?year=${year}`),
}

export const yen = (n: number) => `${n.toLocaleString('ja-JP')} 円`
export const today = () => new Date().toLocaleDateString('sv-SE') // yyyy-MM-dd

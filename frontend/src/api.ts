export type Side = 'D' | 'C'

export interface Account {
  id: number
  code: string
  name: string
  category: 'ASSET' | 'LIABILITY' | 'EQUITY' | 'REVENUE' | 'EXPENSE'
  statementLine: string | null
  defaultTaxCode: string | null
  businessRatio: number | null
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
  accountId: number
  accountName: string
  total: number
  businessRatio: number
  privatePortion: number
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

export const api = {
  accounts: () => request<Account[]>('/accounts'),
  setBusinessRatio: (id: number, businessRatio: number | null) =>
    request<void>(`/accounts/${id}/business-ratio`, json('PUT', { businessRatio })),
  taxCategories: () => request<TaxCategory[]>('/tax-categories'),

  journalEntries: (year: number) => request<JournalEntry[]>(`/journal-entries?year=${year}`),
  createEntry: (input: JournalEntryInput) => request<JournalEntry>('/journal-entries', json('POST', input)),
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
  householdPreview: (year: number) => request<HouseholdAdjustment[]>(`/closing/${year}/household`),
  createHousehold: (year: number) => request<JournalEntry>(`/closing/${year}/household`, { method: 'POST' }),

  fixedAssets: () => request<FixedAsset[]>('/fixed-assets'),
  createFixedAsset: (input: Omit<FixedAsset, 'id' | 'disposedOn'>) =>
    request<FixedAsset>('/fixed-assets', json('POST', input)),
  depreciation: (year: number) => request<DepreciationRow[]>(`/fixed-assets/depreciation?year=${year}`),
}

export const yen = (n: number) => `${n.toLocaleString('ja-JP')} 円`
export const today = () => new Date().toLocaleDateString('sv-SE') // yyyy-MM-dd

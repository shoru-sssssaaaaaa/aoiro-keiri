/** 経費の支払に使う科目（コードと短い表示名）。取引登録と受信箱で共通 */
export const PAYMENTS: { code: string; label: string; hint: string }[] = [
  { code: '290', label: '個人払い', hint: '事業主借' },
  { code: '102', label: '事業口座', hint: '普通預金' },
  { code: '202', label: 'カード', hint: '未払金' },
  { code: '101', label: '現金', hint: '現金' },
]

/** 売上の代金が入った先の科目（コードと短い表示名） */
export const INCOME_PAYMENTS: { code: string; label: string; hint: string }[] = [
  { code: '190', label: '個人の口座', hint: '事業主貸' },
  { code: '102', label: '事業口座', hint: '普通預金' },
  { code: '103', label: '後日入金', hint: '売掛金' },
  { code: '101', label: '現金', hint: '現金' },
]

/** 前回選んだ支払方法（次の登録の初期値にする） */
export const LAST_PAYMENT_KEY = 'last-payment-code'

export const lastPayment = () => localStorage.getItem(LAST_PAYMENT_KEY) ?? '290'

/** 前回選んだ売上の入金先 */
export const LAST_INCOME_PAYMENT_KEY = 'last-income-payment-code'

export const lastIncomePayment = () => localStorage.getItem(LAST_INCOME_PAYMENT_KEY) ?? '190'

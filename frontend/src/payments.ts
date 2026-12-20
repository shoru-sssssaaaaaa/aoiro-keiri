/** 経費の支払に使う科目（コードと短い表示名）。取引登録と受信箱で共通 */
export const PAYMENTS: { code: string; label: string; hint: string }[] = [
  { code: '290', label: '個人払い', hint: '事業主借' },
  { code: '102', label: '事業口座', hint: '普通預金' },
  { code: '202', label: 'カード', hint: '未払金' },
  { code: '101', label: '現金', hint: '現金' },
]

/** 前回選んだ支払方法（次の登録の初期値にする） */
export const LAST_PAYMENT_KEY = 'last-payment-code'

export const lastPayment = () => localStorage.getItem(LAST_PAYMENT_KEY) ?? '290'

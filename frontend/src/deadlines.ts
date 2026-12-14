/** 土日なら翌月曜にずらす（祝日は考慮しない簡易版） */
function nextBusinessDay(d: Date): Date {
  const day = d.getDay()
  if (day === 6) return new Date(d.getFullYear(), d.getMonth(), d.getDate() + 2)
  if (day === 0) return new Date(d.getFullYear(), d.getMonth(), d.getDate() + 1)
  return d
}

export interface Deadline {
  label: string
  date: Date
  daysLeft: number
}

/** 対象年分の申告・納付期限（所得税 3/15、消費税 3/31。土日は翌月曜） */
export function filingDeadlines(taxYear: number, today = new Date()): Deadline[] {
  const start = new Date(today.getFullYear(), today.getMonth(), today.getDate())
  const make = (label: string, month: number, day: number) => {
    const date = nextBusinessDay(new Date(taxYear + 1, month - 1, day))
    return { label, date, daysLeft: Math.round((date.getTime() - start.getTime()) / 86_400_000) }
  }
  return [make('所得税の確定申告・納付', 3, 15), make('消費税の申告・納付', 3, 31)]
}

/** いま準備すべき申告の対象年（1〜3月は前年分、それ以外は今年分） */
export function currentTaxYear(today = new Date()): number {
  return today.getMonth() < 3 ? today.getFullYear() - 1 : today.getFullYear()
}

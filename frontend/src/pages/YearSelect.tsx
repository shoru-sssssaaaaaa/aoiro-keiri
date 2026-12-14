const THIS_YEAR = new Date().getFullYear()
const YEARS = Array.from({ length: 6 }, (_, i) => THIS_YEAR + 1 - i)

export default function YearSelect({ year, onChange }: { year: number; onChange: (y: number) => void }) {
  return (
    <label>
      年分
      <select value={year} onChange={(e) => onChange(Number(e.target.value))}>
        {YEARS.map((y) => (
          <option key={y} value={y}>{y}年（令和{y - 2018}年）</option>
        ))}
      </select>
    </label>
  )
}

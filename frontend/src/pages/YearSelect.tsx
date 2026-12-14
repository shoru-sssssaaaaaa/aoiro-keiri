export default function YearSelect({ year, onChange }: { year: number; onChange: (y: number) => void }) {
  const thisYear = new Date().getFullYear()
  const years = Array.from({ length: 6 }, (_, i) => thisYear + 1 - i)
  if (!years.includes(year)) years.push(year)
  return (
    <label>
      年分
      <select value={year} onChange={(e) => onChange(Number(e.target.value))}>
        {years.map((y) => (
          <option key={y} value={y}>{y}年（令和{y - 2018}年）</option>
        ))}
      </select>
    </label>
  )
}

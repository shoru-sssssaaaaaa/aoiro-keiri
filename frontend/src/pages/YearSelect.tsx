export default function YearSelect({ year, onChange }: { year: number; onChange: (y: number) => void }) {
  const current = new Date().getFullYear()
  const years = Array.from({ length: 6 }, (_, i) => current + 1 - i)
  return (
    <label className="inline">
      年分
      <select value={year} onChange={(e) => onChange(Number(e.target.value))}>
        {years.map((y) => (
          <option key={y} value={y}>{y}年</option>
        ))}
      </select>
    </label>
  )
}

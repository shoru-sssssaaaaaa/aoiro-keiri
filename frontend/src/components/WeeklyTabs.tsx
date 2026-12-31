import { NavLink } from 'react-router-dom'

/** 「今週のしごと」の中の画面の切り替え */
export default function WeeklyTabs() {
  return (
    <nav className="segmented weekly-tabs" aria-label="今週のしごとの画面">
      <NavLink to="/week" end>まとめて確認</NavLink>
      <NavLink to="/week/less">面倒を減らす</NavLink>
      <NavLink to="/week/report">今週の報告</NavLink>
    </nav>
  )
}

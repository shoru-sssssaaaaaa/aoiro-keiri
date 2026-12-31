import { lazy, Suspense, useCallback, useEffect, useState, type ComponentType } from 'react'
import { Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import Icon, { type IconName } from './components/Icon'
import { ToastProvider } from './components/Toast'
import ThemeToggle from './components/ThemeToggle'
import Home from './pages/Home'
import LessWork from './pages/LessWork'
import WeeklyReport from './pages/WeeklyReport'
import WeeklyWork from './pages/WeeklyWork'
import TransactionForm from './pages/TransactionForm'
import JournalList from './pages/JournalList'
import JournalEditor from './pages/JournalEditor'
import Import from './pages/Import'
import Receipts from './pages/Receipts'
import Invoices from './pages/Invoices'
import InvoiceEditor from './pages/InvoiceEditor'
import Inbox from './pages/Inbox'
import EquipmentList from './pages/EquipmentList'
import MonthlyPayments from './pages/MonthlyPayments'
import Reports from './pages/Reports'
import Closing from './pages/Closing'
import BlueReturn from './pages/BlueReturn'
import TaxReturn from './pages/TaxReturn'
import TaxOutlook from './pages/TaxOutlook'
import Household from './pages/Household'
import Guide from './pages/Guide'
import CompanySettings from './pages/CompanySettings'
import SystemAdmin from './pages/SystemAdmin'
import Account from './pages/Account'
import { useSession } from './session'
import { api, ROLE_LABEL } from './api'

/** 読み込めないとき（新しい版に入れ替わった直後や、電波が切れたとき）も、入力中の画面を消さない */
function ChatLoadFailed({ open, onClose }: { open: boolean; onClose: () => void }) {
  if (!open) return null
  return (
    <div className="chat-load-failed card" role="alert">
      <p>「AIに質問」を読み込めませんでした。入力中のものを保存してから、ページを読み込み直してください。</p>
      <button type="button" className="secondary small" onClick={onClose}>閉じる</button>
    </div>
  )
}
const ChatPanel = lazy<ComponentType<{ open: boolean; screen: string; onClose: () => void }>>(() =>
  import('./chat/ChatPanel').catch(() => ({ default: ChatLoadFailed })))

type Visibility = 'all' | 'superAdmin'

const NAV: { to: string; label: string; icon: IconName; group: string; show?: Visibility }[] = [
  { to: '/', label: 'ホーム', icon: 'home', group: '日々の記帳' },
  { to: '/week', label: '今週のしごと', icon: 'week', group: '日々の記帳' },
  { to: '/inbox', label: '受信箱', icon: 'inbox', group: '日々の記帳' },
  { to: '/new', label: '取引登録', icon: 'plus', group: '日々の記帳' },
  { to: '/invoices', label: '請求書', icon: 'doc', group: '日々の記帳' },
  { to: '/journal', label: '仕訳帳', icon: 'list', group: '日々の記帳' },
  { to: '/import', label: '明細取込', icon: 'upload', group: '日々の記帳' },
  { to: '/monthly', label: '毎月の支払い', icon: 'calendar', group: '日々の記帳' },
  { to: '/receipts', label: '証憑', icon: 'receipt', group: '日々の記帳' },
  { to: '/equipment', label: '備品管理', icon: 'tag', group: '日々の記帳' },
  { to: '/reports', label: '集計', icon: 'chart', group: '決算・申告' },
  { to: '/tax-outlook', label: '税金の見込み', icon: 'sparkle', group: '決算・申告' },
  { to: '/household', label: '家事按分', icon: 'pie', group: '決算・申告' },
  { to: '/closing', label: '決算', icon: 'calc', group: '決算・申告' },
  { to: '/statement', label: '決算書', icon: 'doc', group: '決算・申告' },
  { to: '/tax-return', label: '確定申告', icon: 'check', group: '決算・申告' },
  { to: '/company', label: '会社とメンバー', icon: 'users', group: '設定' },
  { to: '/admin', label: 'システム管理', icon: 'shield', group: '設定', show: 'superAdmin' },
  { to: '/account', label: 'アカウント', icon: 'user', group: '設定' },
  { to: '/guide', label: '用語とつかい方', icon: 'help', group: 'ヘルプ' },
]

/** 開いている会社の表示と切り替え（複数の会社を使える人だけ選べる） */
function CompanySwitcher() {
  const { me, company, switchCompany } = useSession()
  if (!company) return null
  return (
    <div className="company-switcher">
      <Icon name="building" size={18} />
      {me.companies.length > 1 ? (
        <select value={company.id} onChange={(e) => switchCompany(Number(e.target.value))} aria-label="開く会社">
          {me.companies.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
        </select>
      ) : (
        <span className="company-name">{company.name}</span>
      )}
      <span className="company-role">{company.member ? ROLE_LABEL[company.role] : 'システム管理者'}</span>
    </div>
  )
}

/** 開ける会社がないとき */
function NoCompany() {
  const { me } = useSession()
  return (
    <div className="card">
      <h2>開ける会社がありません</h2>
      {me.user.superAdmin ? (
        <p>「<NavLink to="/admin">システム管理</NavLink>」で会社を登録してください。</p>
      ) : (
        <p>まだどの会社のメンバーにもなっていません。会社の管理者に、あなたのログインID（{me.user.loginId}）を伝えて追加してもらってください。</p>
      )}
    </div>
  )
}

/** システム管理はシステム管理者だけ。ほかの人が URL を直接開いてもホームに戻す */
function AdminOnly() {
  const { me } = useSession()
  return me.user.superAdmin ? <SystemAdmin /> : <Navigate to="/" replace />
}

const TITLES: Record<string, string> = Object.fromEntries(NAV.map((n) => [n.to, n.label]))

function SideNav({ onNavigate, inboxCount }: { onNavigate?: () => void; inboxCount: number }) {
  const { me } = useSession()
  const items = NAV.filter((n) => n.show !== 'superAdmin' || me.user.superAdmin)
  const groups = [...new Set(items.map((n) => n.group))]
  return (
    <nav className="side-nav">
      <CompanySwitcher />
      {groups.map((g) => (
        <div key={g} className="nav-group">
          <div className="nav-group-label">{g}</div>
          {items.filter((n) => n.group === g).map((n) => (
            <NavLink key={n.to} to={n.to} end={n.to === '/'} onClick={onNavigate}>
              <Icon name={n.icon} />
              <span>{n.label}</span>
              {n.to === '/inbox' && inboxCount > 0 && <span className="nav-count" aria-label={`確認待ち ${inboxCount}件`}>{inboxCount}</span>}
            </NavLink>
          ))}
          {g === 'ヘルプ' && (
            <a href="/manual" target="_blank" rel="noopener" onClick={onNavigate}>
              <Icon name="book" />
              <span>使い方マニュアル</span>
              <Icon name="external" size={14} className="nav-external" />
            </a>
          )}
        </div>
      ))}
    </nav>
  )
}

export default function App() {
  const [menuOpen, setMenuOpen] = useState(false)
  const location = useLocation()
  const { company } = useSession()
  const title = location.pathname.startsWith('/journal/') ? '仕訳' : location.pathname.startsWith('/invoices/') ? '請求書' : location.pathname === '/week/less' ? '面倒を減らす' : location.pathname === '/week/report' ? '今週の報告' : TITLES[location.pathname] ?? '青色経理'

  useEffect(() => {
    document.title = `${title} | 青色経理`
  }, [title])

  // 受信箱の確認待ちの件数（画面を移るたびに数え直す）
  const [inboxCount, setInboxCount] = useState(0)
  const companyId = company?.id
  useEffect(() => {
    if (!companyId) return
    let cancelled = false
    api.inbox().then((list) => { if (!cancelled) setInboxCount(list.length) }, () => undefined)
    return () => { cancelled = true }
  }, [companyId, location.pathname])

  // AIに質問: API キーがあるときだけボタンを出す。閉じても会話が残るよう、一度開いたら画面に置いたままにする
  const [chatEnabled, setChatEnabled] = useState(false)
  const [chat, setChat] = useState<'unused' | 'open' | 'closed'>('unused')
  useEffect(() => {
    if (!companyId) return
    let cancelled = false
    api.aiStatus().then((s) => { if (!cancelled) setChatEnabled(s.chat) }, () => undefined)
    return () => { cancelled = true }
  }, [companyId])
  const closeChat = useCallback(() => setChat('closed'), [])
  const showChat = chatEnabled && !!company

  return (
    <ToastProvider>
      <div className={`shell ${showChat && chat === 'open' ? 'chat-open' : ''}`}>
        <aside className="sidebar">
          <div className="brand">
            <span className="brand-mark">青</span>
            <span>青色経理</span>
            <ThemeToggle />
          </div>
          <SideNav inboxCount={inboxCount} />
        </aside>

        <header className="topbar">
          <span className="brand-mark small">青</span>
          <h1>{title}</h1>
          {company && <span className="topbar-company">{company.name}</span>}
          {showChat && <button type="button" className="icon-button topbar-chat" aria-label="AIに質問" onClick={() => setChat('open')}><Icon name="chat" />AI</button>}
          <ThemeToggle />
        </header>

        {/* 会社を切り替えたら、前の会社のデータを持った画面を作り直す */}
        <main className="content" key={company?.id ?? 0}>
          {company ? <Routes>
            <Route path="/" element={<Home />} />
            <Route path="/week" element={<WeeklyWork />} />
            <Route path="/week/report" element={<WeeklyReport />} />
            <Route path="/week/less" element={<LessWork />} />
            <Route path="/inbox" element={<Inbox />} />
            <Route path="/new" element={<TransactionForm />} />
            <Route path="/journal" element={<JournalList />} />
            <Route path="/journal/new" element={<JournalEditor />} />
            <Route path="/journal/:id" element={<JournalEditor />} />
            <Route path="/import" element={<Import />} />
            <Route path="/receipts" element={<Receipts />} />
            <Route path="/invoices" element={<Invoices />} />
            <Route path="/invoices/new" element={<InvoiceEditor />} />
            <Route path="/invoices/:id" element={<InvoiceEditor />} />
            <Route path="/monthly" element={<MonthlyPayments />} />
            <Route path="/equipment" element={<EquipmentList />} />
            <Route path="/reports" element={<Reports />} />
            <Route path="/closing" element={<Closing />} />
            <Route path="/statement" element={<BlueReturn />} />
            <Route path="/tax-outlook" element={<TaxOutlook />} />
            <Route path="/tax-return" element={<TaxReturn />} />
            <Route path="/household" element={<Household />} />
            <Route path="/guide" element={<Guide />} />
            <Route path="/company" element={<CompanySettings />} />
            <Route path="/admin" element={<AdminOnly />} />
            <Route path="/account" element={<Account />} />
          </Routes> : <Routes>
            <Route path="/admin" element={<AdminOnly />} />
            <Route path="/account" element={<Account />} />
            <Route path="/guide" element={<Guide />} />
            <Route path="*" element={<NoCompany />} />
          </Routes>}
        </main>

        {/* スマホ: よく使う画面を親指の届く下部に。中央の大きいボタンでレシートを撮る（受信箱） */}
        <nav className="bottom-nav">
          <NavLink to="/" end><Icon name="home" /><span>ホーム</span></NavLink>
          <NavLink to="/journal"><Icon name="list" /><span>仕訳帳</span></NavLink>
          <NavLink to="/inbox" className="fab" aria-label="レシートを撮る（受信箱）">
            <Icon name="camera" size={26} />
            {inboxCount > 0 && <span className="fab-count">{inboxCount}</span>}
          </NavLink>
          <NavLink to="/receipts"><Icon name="receipt" /><span>証憑</span></NavLink>
          <button type="button" onClick={() => setMenuOpen(true)}><Icon name="menu" /><span>メニュー</span></button>
        </nav>

        {showChat && chat !== 'open' && (
          <button type="button" className="chat-launcher no-print" onClick={() => setChat('open')}><Icon name="chat" />AIに質問</button>
        )}
        {showChat && chat !== 'unused' && (
          <Suspense fallback={null}><ChatPanel open={chat === 'open'} screen={title} onClose={closeChat} /></Suspense>
        )}

        {menuOpen && (
          <div className="sheet-backdrop" onClick={() => setMenuOpen(false)}>
            <div className="sheet" onClick={(e) => e.stopPropagation()}>
              <div className="sheet-head">
                <strong>メニュー</strong>
                <button className="icon-button" aria-label="閉じる" onClick={() => setMenuOpen(false)}><Icon name="close" /></button>
              </div>
              <SideNav onNavigate={() => setMenuOpen(false)} inboxCount={inboxCount} />
            </div>
          </div>
        )}
      </div>
    </ToastProvider>
  )
}

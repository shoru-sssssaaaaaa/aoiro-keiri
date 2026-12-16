import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'
import { ApiError, auth, setCurrentCompany, UNAUTHORIZED_EVENT, type CompanyAccess, type Me } from './api'
import Login from './pages/Login'

const STORAGE_KEY = 'keiri.companyId'

interface Session {
  me: Me
  /** 帳簿を開いている会社。開ける会社がなければ null */
  company: CompanyAccess | null
  switchCompany: (id: number) => void
  /** 会社名の変更・会社の追加などのあとに読み直す */
  refresh: () => Promise<void>
  logout: () => Promise<void>
}

const SessionContext = createContext<Session | null>(null)

// eslint-disable-next-line react-refresh/only-export-components
export function useSession(): Session {
  const s = useContext(SessionContext)
  if (!s) throw new Error('SessionProvider の外で使われています')
  return s
}

function pickCompany(me: Me, preferred: number | null): CompanyAccess | null {
  return me.companies.find((c) => c.id === preferred) ?? me.companies.find((c) => c.member) ?? me.companies[0] ?? null
}

/** ログイン状態と、開いている会社。ログインしていなければログイン画面を出す */
export function SessionProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>()
  const [companyId, setCompanyId] = useState<number | null>(() => Number(localStorage.getItem(STORAGE_KEY)) || null)
  const [error, setError] = useState('')

  const load = useCallback(async () => {
    try {
      setMe(await auth.me())
      setError('')
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) setMe(null)
      else setError(e instanceof Error ? e.message : String(e))
    }
  }, [])

  useEffect(() => {
    load()
    const onUnauthorized = () => setMe(null)
    window.addEventListener(UNAUTHORIZED_EVENT, onUnauthorized)
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, onUnauthorized)
  }, [load])

  const company = me ? pickCompany(me, companyId) : null
  // 子の画面が api.* を呼ぶ前に会社を決めておく（描画中に設定する）
  setCurrentCompany(company?.id ?? null)

  const switchCompany = useCallback((id: number) => {
    localStorage.setItem(STORAGE_KEY, String(id))
    setCompanyId(id)
  }, [])

  const logout = useCallback(async () => {
    await auth.logout().catch(() => {})
    setMe(null)
  }, [])

  if (me === undefined) {
    return <div className="boot">{error ? <p className="field-error">読み込めませんでした: {error}</p> : '読み込み中…'}</div>
  }
  if (me === null) return <Login onLogin={(m) => setMe(m)} />

  return (
    <SessionContext.Provider value={{ me, company, switchCompany, refresh: load, logout }}>
      {children}
    </SessionContext.Provider>
  )
}

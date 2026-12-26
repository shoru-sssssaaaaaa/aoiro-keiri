import { useEffect, useState, type FormEvent } from 'react'
import { auth, type Me } from '../api'

export default function Login({ onLogin }: { onLogin: (me: Me) => void }) {
  const [loginId, setLoginId] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    document.title = 'ログイン | 青色経理'
  }, [])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      onLogin(await auth.login(loginId, password))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
      setPassword('')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="login-page">
      <form className="card login-card form-stack" onSubmit={submit}>
        <div className="brand">
          <span className="brand-mark">青</span>
          <span>青色経理</span>
        </div>
        <label>
          <div className="field-label">ログインID</div>
          <input value={loginId} onChange={(e) => setLoginId(e.target.value)} autoComplete="username" autoCapitalize="none" required autoFocus />
        </label>
        <label>
          <div className="field-label">パスワード</div>
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required />
        </label>
        {error && <p className="field-error" role="alert">{error}</p>}
        <button type="submit" disabled={busy}>{busy ? 'ログイン中…' : 'ログイン'}</button>
        <p className="hint" style={{ margin: 0 }}>IDやパスワードを忘れたときは、会社の管理者かシステム管理者に聞いてください。</p>
        <p className="hint" style={{ margin: 0 }}><a href="/manual" target="_blank" rel="noopener">使い方マニュアルを見る</a></p>
      </form>
    </div>
  )
}

import { useState, type FormEvent } from 'react'
import { auth, ROLE_LABEL } from '../api'
import { useToast } from '../components/Toast'
import { useSession } from '../session'

/** 自分のアカウント: 使える会社と権限、パスワード変更、ログアウト */
export default function Account() {
  const { me, logout } = useSession()
  const toast = useToast()
  const [form, setForm] = useState({ current: '', next: '', confirm: '' })
  const [error, setError] = useState('')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (form.next !== form.confirm) {
      setError('新しいパスワードが確認用と一致しません')
      return
    }
    try {
      await auth.changePassword(form.current, form.next)
      setForm({ current: '', next: '', confirm: '' })
      setError('')
      toast('success', 'パスワードを変更しました。ほかの端末はログアウトされます')
    } catch (err) {
      setError((err as Error).message)
    }
  }

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>アカウント</h2>
          <p>{me.user.displayName}（{me.user.loginId}）{me.user.superAdmin && <span className="badge accent">システム管理者</span>}</p>
        </div>
        <button type="button" className="secondary" onClick={logout}>ログアウト</button>
      </div>

      <div className="card">
        <h2>使える会社</h2>
        {me.companies.length === 0 ? (
          <p className="hint">まだどの会社のメンバーにもなっていません。会社の管理者に追加してもらってください。</p>
        ) : (
          <table>
            <tbody>
              {me.companies.map((c) => (
                <tr key={c.id}>
                  <td>{c.name}</td>
                  <td>{c.member ? ROLE_LABEL[c.role] : 'システム管理者として管理'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>

      <form className="card form-stack" onSubmit={submit}>
        <h2>パスワード変更</h2>
        <label>
          <div className="field-label">今のパスワード</div>
          <input type="password" value={form.current} onChange={(e) => setForm({ ...form, current: e.target.value })} autoComplete="current-password" required />
        </label>
        <div className="form-row">
          <label>
            <div className="field-label">新しいパスワード（10文字以上）</div>
            <input type="password" value={form.next} onChange={(e) => setForm({ ...form, next: e.target.value })} minLength={10} autoComplete="new-password" required />
          </label>
          <label>
            <div className="field-label">新しいパスワード（確認）</div>
            <input type="password" value={form.confirm} onChange={(e) => setForm({ ...form, confirm: e.target.value })} minLength={10} autoComplete="new-password" required />
          </label>
        </div>
        {error && <p className="field-error" role="alert">{error}</p>}
        <div><button type="submit">変更する</button></div>
      </form>
    </section>
  )
}

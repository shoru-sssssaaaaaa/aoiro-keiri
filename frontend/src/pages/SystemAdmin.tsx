import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { auth, type Company, type User } from '../api'
import { useToast } from '../components/Toast'
import { useSession } from '../session'

/** システム管理者: 会社の登録と、すべてのユーザーの管理 */
export default function SystemAdmin() {
  const { me, refresh, switchCompany } = useSession()
  const toast = useToast()
  const [companies, setCompanies] = useState<Company[]>()
  const [users, setUsers] = useState<User[]>()
  const [companyForm, setCompanyForm] = useState({ name: '', adminUserId: '' })
  const [userForm, setUserForm] = useState({ loginId: '', displayName: '', password: '', superAdmin: false })

  const load = useCallback(() => {
    Promise.all([auth.companies(), auth.users()])
      .then(([c, u]) => { setCompanies(c); setUsers(u) })
      .catch((e) => toast('error', e.message))
  }, [toast])

  useEffect(load, [load])

  const fail = (err: unknown) => toast('error', (err as Error).message)

  const createCompany = async (e: FormEvent) => {
    e.preventDefault()
    try {
      const c = await auth.createCompany(companyForm.name, companyForm.adminUserId ? Number(companyForm.adminUserId) : undefined)
      toast('success', `「${c.name}」を登録しました`)
      setCompanyForm({ name: '', adminUserId: '' })
      load()
      await refresh()
    } catch (err) {
      fail(err)
    }
  }

  const createUser = async (e: FormEvent) => {
    e.preventDefault()
    try {
      const u = await auth.createUser(userForm)
      toast('success', `${u.displayName} さん（${u.loginId}）を作成しました。会社の「会社とメンバー」で権限を付けてください`)
      setUserForm({ loginId: '', displayName: '', password: '', superAdmin: false })
      load()
    } catch (err) {
      fail(err)
    }
  }

  const update = async (u: User, change: Parameters<typeof auth.updateUser>[1], done: string) => {
    try {
      await auth.updateUser(u.id, change)
      toast('success', done)
      load()
      if (u.id === me.user.id) await refresh()
    } catch (err) {
      fail(err)
    }
  }

  const resetPassword = (u: User) => {
    const password = window.prompt(`${u.displayName} さんの新しいパスワード（10文字以上）。本人のログイン中の端末はログアウトされます`)
    if (password) update(u, { password }, `${u.displayName} さんのパスワードを再設定しました`)
  }

  const activeUsers = users?.filter((u) => u.active) ?? []

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>システム管理</h2>
          <p>会社（事業）の登録と、ログインするユーザーの管理です。会社ごとのメンバーと権限は、その会社を開いて「会社とメンバー」で設定します。</p>
        </div>
      </div>

      <div className="card">
        <h2>会社</h2>
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>会社名</th><th className="num">メンバー</th><th className="num">会社管理者</th><th /></tr>
            </thead>
            <tbody>
              {companies?.map((c) => (
                <tr key={c.id}>
                  <td>{c.name}</td>
                  <td className="num">{c.memberCount}</td>
                  <td className="num">{c.adminCount === 0 ? <span className="badge warn">未設定</span> : c.adminCount}</td>
                  <td><button type="button" className="secondary" onClick={() => switchCompany(c.id)}>開く</button></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <form className="card form-stack" onSubmit={createCompany}>
        <h2>会社を登録</h2>
        <div className="form-row">
          <label>
            <div className="field-label">会社（事業）の名前</div>
            <input value={companyForm.name} onChange={(e) => setCompanyForm({ ...companyForm, name: e.target.value })} maxLength={100} required />
          </label>
          <label>
            <div className="field-label">会社管理者（あとで決めてもよい）</div>
            <select value={companyForm.adminUserId} onChange={(e) => setCompanyForm({ ...companyForm, adminUserId: e.target.value })}>
              <option value="">あとで決める</option>
              {activeUsers.map((u) => <option key={u.id} value={u.id}>{u.displayName}（{u.loginId}）</option>)}
            </select>
          </label>
        </div>
        <div><button type="submit">登録</button></div>
      </form>

      <div className="card">
        <h2>ユーザー</h2>
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>名前</th><th>ログインID</th><th>システム管理者</th><th /></tr>
            </thead>
            <tbody>
              {users?.map((u) => (
                <tr key={u.id}>
                  <td>
                    {u.displayName}
                    {u.id === me.user.id && <span className="badge">あなた</span>}
                    {!u.active && <span className="badge warn">無効</span>}
                  </td>
                  <td>{u.loginId}</td>
                  <td>
                    <input
                      type="checkbox" checked={u.superAdmin} aria-label={`${u.displayName} さんをシステム管理者にする`}
                      onChange={(e) => update(u, { superAdmin: e.target.checked }, e.target.checked ? `${u.displayName} さんをシステム管理者にしました` : `${u.displayName} さんをシステム管理者から外しました`)}
                    />
                  </td>
                  <td>
                    <div className="row">
                      <button type="button" className="secondary" onClick={() => resetPassword(u)}>パスワード再設定</button>
                      {u.id !== me.user.id && (
                        <button type="button" className="secondary" onClick={() => update(u, { active: !u.active }, u.active ? `${u.displayName} さんを無効にしました` : `${u.displayName} さんを有効にしました`)}>
                          {u.active ? '無効にする' : '有効にする'}
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className="hint">無効にした人はすぐにログアウトされ、ログインできなくなります。記帳した履歴は残ります。</p>
      </div>

      <form className="card form-stack" onSubmit={createUser}>
        <h2>ユーザーを作成</h2>
        <div className="form-row">
          <label>
            <div className="field-label">ログインID（半角英数字）</div>
            <input value={userForm.loginId} onChange={(e) => setUserForm({ ...userForm, loginId: e.target.value })} autoCapitalize="none" required />
          </label>
          <label>
            <div className="field-label">名前</div>
            <input value={userForm.displayName} onChange={(e) => setUserForm({ ...userForm, displayName: e.target.value })} required />
          </label>
        </div>
        <div className="form-row">
          <label>
            <div className="field-label">初期パスワード（10文字以上）</div>
            <input type="password" value={userForm.password} onChange={(e) => setUserForm({ ...userForm, password: e.target.value })} minLength={10} autoComplete="new-password" required />
          </label>
          <label style={{ alignSelf: 'end', display: 'flex', flexDirection: 'row', alignItems: 'center', gap: '0.5rem', paddingBottom: '0.6rem' }}>
            <input type="checkbox" checked={userForm.superAdmin} onChange={(e) => setUserForm({ ...userForm, superAdmin: e.target.checked })} />
            システム管理者にする
          </label>
        </div>
        <div><button type="submit">作成</button></div>
      </form>
    </section>
  )
}

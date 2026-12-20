import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { auth, ROLE_LABEL, type Member, type Role } from '../api'
import { useToast } from '../components/Toast'
import { useSession } from '../session'
import InvoiceIssuerSettings from '../components/InvoiceIssuerSettings'

const ROLE_HELP: Record<Role, string> = {
  ADMIN: '経理作業すべてと、メンバーの追加・権限の変更、会社名の変更ができます',
  ACCOUNTANT: '記帳・明細取込・決算・決算書など経理作業はすべてできます。メンバーの管理はできません',
}

/** 会社の設定とメンバー（会社管理者・システム管理者だけが変更できる） */
export default function CompanySettings() {
  const { me, company, refresh } = useSession()
  const toast = useToast()
  const isAdmin = company?.role === 'ADMIN'
  const [name, setName] = useState(company?.name ?? '')
  const [members, setMembers] = useState<Member[]>()
  const [form, setForm] = useState({ loginId: '', role: 'ACCOUNTANT' as Role, displayName: '', password: '' })
  const [needsNewUser, setNeedsNewUser] = useState(false)
  const [busy, setBusy] = useState(false)
  const companyId = company?.id

  const loadMembers = useCallback(() => {
    if (companyId && isAdmin) auth.members(companyId).then(setMembers).catch((e) => toast('error', e.message))
  }, [companyId, isAdmin, toast])

  useEffect(loadMembers, [loadMembers])

  if (!company) return null

  const saveName = async (e: FormEvent) => {
    e.preventDefault()
    try {
      await auth.updateSettings(company.id, { name })
      await refresh()
      toast('success', '会社名を変更しました')
    } catch (err) {
      toast('error', (err as Error).message)
    }
  }

  const add = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    try {
      const m = await auth.addMember(company.id, {
        loginId: form.loginId,
        role: form.role,
        ...(needsNewUser ? { displayName: form.displayName, password: form.password } : {}),
      })
      toast('success', `${m.displayName} さんを${ROLE_LABEL[m.role]}にしました`)
      setForm({ loginId: '', role: 'ACCOUNTANT', displayName: '', password: '' })
      setNeedsNewUser(false)
      loadMembers()
    } catch (err) {
      const message = (err as Error).message
      // いないユーザーなら、新しく作るための欄を出す
      if (!needsNewUser && message.includes('追加できません')) {
        setNeedsNewUser(true)
        toast('info', 'このIDの人は追加できません（まだいないか、ほかの会社の人です）。新しく作るときは名前と初期パスワードを入れてください')
      } else {
        toast('error', message)
      }
    } finally {
      setBusy(false)
    }
  }

  const changeRole = async (m: Member, role: Role) => {
    try {
      await auth.setRole(company.id, m.userId, role)
      toast('success', `${m.displayName} さんを${ROLE_LABEL[role]}にしました`)
      loadMembers()
      if (m.userId === me.user.id) await refresh()
    } catch (err) {
      toast('error', (err as Error).message)
      loadMembers()
    }
  }

  const remove = async (m: Member) => {
    if (!window.confirm(`${m.displayName} さん（${m.loginId}）をこの会社のメンバーから外します。帳簿は消えません。よろしいですか？`)) return
    try {
      await auth.removeMember(company.id, m.userId)
      toast('success', `${m.displayName} さんを外しました`)
      if (m.userId === me.user.id) await refresh()
      else loadMembers()
    } catch (err) {
      toast('error', (err as Error).message)
    }
  }

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>会社とメンバー</h2>
          <p>帳簿は会社（事業）ごとに分かれています。ここでは「{company.name}」の設定と、帳簿を使える人を管理します。</p>
        </div>
      </div>

      <div className="card">
        <h2>あなたの権限</h2>
        <p>
          <strong>{ROLE_LABEL[company.role]}</strong>
          {!company.member && <span className="badge accent">システム管理者として表示中</span>}
        </p>
        <p className="hint" style={{ margin: 0 }}>{ROLE_HELP[company.role]}</p>
      </div>

      <form className="card form-stack" onSubmit={saveName}>
        <h2>会社名</h2>
        <div className="row">
          <input value={name} onChange={(e) => setName(e.target.value)} disabled={!isAdmin} maxLength={100} required style={{ flex: 1, minWidth: '12rem' }} />
          {isAdmin && <button type="submit" disabled={name.trim() === company.name}>変更</button>}
        </div>
      </form>

      <InvoiceIssuerSettings editable={isAdmin || me.user.superAdmin} />

      {isAdmin && (
        <>
          <div className="card">
            <h2>メンバー</h2>
            <div className="table-wrap">
              <table>
                <thead>
                  <tr><th>名前</th><th>ログインID</th><th>権限</th><th /></tr>
                </thead>
                <tbody>
                  {members?.map((m) => (
                    <tr key={m.userId}>
                      <td>
                        {m.displayName}
                        {m.userId === me.user.id && <span className="badge">あなた</span>}
                        {!m.active && <span className="badge warn">無効</span>}
                      </td>
                      <td>{m.loginId}</td>
                      <td>
                        <select value={m.role} onChange={(e) => changeRole(m, e.target.value as Role)} aria-label={`${m.displayName} さんの権限`}>
                          <option value="ADMIN">{ROLE_LABEL.ADMIN}</option>
                          <option value="ACCOUNTANT">{ROLE_LABEL.ACCOUNTANT}</option>
                        </select>
                      </td>
                      <td><button type="button" className="secondary" onClick={() => remove(m)}>外す</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <p className="hint">会社管理者は最低1人必要です。{ROLE_LABEL.ACCOUNTANT}: {ROLE_HELP.ACCOUNTANT}</p>
          </div>

          <form className="card form-stack" onSubmit={add}>
            <h2>メンバーを追加</h2>
            <p className="hint" style={{ margin: 0 }}>すでにログインIDを持っている人はIDだけで追加できます。まだの人は、名前と初期パスワードを決めて作成し、本人に伝えてください（ログイン後に本人が「パスワード変更」で変えられます）。</p>
            <div className="form-row">
              <label>
                <div className="field-label">ログインID</div>
                <input value={form.loginId} onChange={(e) => { setForm({ ...form, loginId: e.target.value }); setNeedsNewUser(false) }} autoCapitalize="none" required />
              </label>
              <label>
                <div className="field-label">権限</div>
                <select value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value as Role })}>
                  <option value="ACCOUNTANT">{ROLE_LABEL.ACCOUNTANT}</option>
                  <option value="ADMIN">{ROLE_LABEL.ADMIN}</option>
                </select>
              </label>
            </div>
            {needsNewUser && (
              <div className="form-row">
                <label>
                  <div className="field-label">名前</div>
                  <input value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} required />
                </label>
                <label>
                  <div className="field-label">初期パスワード（10文字以上）</div>
                  <input type="password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} minLength={10} autoComplete="new-password" required />
                </label>
              </div>
            )}
            <div><button type="submit" disabled={busy}>{needsNewUser ? '作成して追加' : '追加'}</button></div>
          </form>
        </>
      )}
    </section>
  )
}

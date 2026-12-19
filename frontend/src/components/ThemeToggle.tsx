import Icon from './Icon'
import { setThemePreference, useTheme } from '../theme'

/** ライト／ダークをワンタップで切り替える。細かい設定（自動に戻す）はアカウント画面 */
export default function ThemeToggle() {
  const { theme } = useTheme()
  const next = theme === 'dark' ? 'light' : 'dark'
  const label = next === 'dark' ? 'ダークモードにする' : 'ライトモードにする'
  return (
    <button type="button" className="icon-button theme-toggle" aria-label={label} title={label} onClick={() => setThemePreference(next)}>
      <Icon name={theme === 'dark' ? 'sun' : 'moon'} size={20} />
    </button>
  )
}

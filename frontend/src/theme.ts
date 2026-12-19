import { useEffect, useState } from 'react'

/** 画面の明るさ。auto はブラウザ・OS の設定に合わせる */
export type ThemePreference = 'auto' | 'light' | 'dark'
export type Theme = 'light' | 'dark'

// index.html の先読みスクリプトも同じキーを読む（読み込み直後のちらつき防止）
const KEY = 'theme'
const EVENT = 'themechange'
const media = () => window.matchMedia('(prefers-color-scheme: dark)')

export function themePreference(): ThemePreference {
  const v = localStorage.getItem(KEY)
  return v === 'light' || v === 'dark' ? v : 'auto'
}

export function resolveTheme(pref: ThemePreference = themePreference()): Theme {
  if (pref !== 'auto') return pref
  return media().matches ? 'dark' : 'light'
}

function apply() {
  document.documentElement.dataset.theme = resolveTheme()
}

export function setThemePreference(pref: ThemePreference) {
  if (pref === 'auto') localStorage.removeItem(KEY)
  else localStorage.setItem(KEY, pref)
  apply()
  window.dispatchEvent(new Event(EVENT))
}

/** 「自動」のときは OS の切り替えに追従する。main.tsx で一度だけ呼ぶ */
export function initTheme() {
  apply()
  media().addEventListener('change', () => {
    if (themePreference() === 'auto') {
      apply()
      window.dispatchEvent(new Event(EVENT))
    }
  })
  // 別のタブで切り替えたときもそろえる
  window.addEventListener('storage', (e) => {
    if (e.key === KEY) {
      apply()
      window.dispatchEvent(new Event(EVENT))
    }
  })
}

export function useTheme() {
  const read = () => ({ preference: themePreference(), theme: resolveTheme() })
  const [state, setState] = useState(read)
  useEffect(() => {
    const update = () => setState(read())
    window.addEventListener(EVENT, update)
    return () => window.removeEventListener(EVENT, update)
  }, [])
  return state
}

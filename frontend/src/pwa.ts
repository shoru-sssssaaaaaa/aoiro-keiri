/**
 * ホーム画面に追加して使うための仕組み（PWA）。
 * - service worker（public/sw.js）は、スマホの「共有」から送られた写真を受け取るためだけに使う（画面のキャッシュはしない）
 * - Android の Chrome では「ホーム画面に追加」を画面のボタンから出せる
 */

interface InstallPromptEvent extends Event {
  prompt: () => Promise<void>
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }>
}

let installPrompt: InstallPromptEvent | null = null
const listeners = new Set<() => void>()

export function initPwa() {
  if ('serviceWorker' in navigator && window.isSecureContext) {
    navigator.serviceWorker.register('/sw.js').catch(() => undefined)
  }
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault()
    installPrompt = e as InstallPromptEvent
    listeners.forEach((f) => f())
  })
  window.addEventListener('appinstalled', () => {
    installPrompt = null
    listeners.forEach((f) => f())
  })
}

export const canInstall = () => installPrompt !== null

export function onInstallChange(f: () => void): () => void {
  listeners.add(f)
  return () => listeners.delete(f)
}

export async function install(): Promise<boolean> {
  if (!installPrompt) return false
  const p = installPrompt
  installPrompt = null
  await p.prompt()
  const { outcome } = await p.userChoice
  listeners.forEach((f) => f())
  return outcome === 'accepted'
}

/** ホーム画面から開いているか */
export const isStandalone = () =>
  window.matchMedia('(display-mode: standalone)').matches || (navigator as { standalone?: boolean }).standalone === true

export const isIos = () => /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)

/** sw.js が受け取って一時保存した共有ファイルを取り出す（取り出したら消す） */
export const SHARE_CACHE = 'shared-receipts'

export async function takeSharedFiles(): Promise<File[]> {
  if (!('caches' in window)) return []
  const cache = await caches.open(SHARE_CACHE)
  const files: File[] = []
  for (const req of await cache.keys()) {
    const res = await cache.match(req)
    if (res) {
      const blob = await res.blob()
      const name = decodeURIComponent(res.headers.get('X-File-Name') ?? '') || 'shared'
      files.push(new File([blob], name, { type: blob.type || res.headers.get('Content-Type') || '' }))
    }
    await cache.delete(req)
  }
  return files
}

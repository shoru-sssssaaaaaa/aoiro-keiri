import { lazy, StrictMode, Suspense } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router-dom'
import '@fontsource/zen-maru-gothic/400.css'
import '@fontsource/zen-maru-gothic/700.css'
import './index.css'
import App from './App.tsx'
import { SessionProvider } from './session'
import { initTheme } from './theme'
import { initPwa } from './pwa'

initTheme()
initPwa()

// 使い方マニュアルは別のタブで開く独立したページ。ログインの前でも読める
const ManualPage = lazy(() => import('./manual/ManualPage'))
const isManual = /^\/manual\/?$/.test(window.location.pathname)

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {isManual ? (
      <Suspense fallback={<div className="boot">読み込み中…</div>}>
        <ManualPage />
      </Suspense>
    ) : (
      <BrowserRouter>
        <SessionProvider>
          <App />
        </SessionProvider>
      </BrowserRouter>
    )}
  </StrictMode>,
)

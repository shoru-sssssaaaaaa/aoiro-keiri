import { createContext, useCallback, useContext, useRef, useState, type ReactNode } from 'react'
import Icon from './Icon'

interface ToastItem {
  id: number
  kind: 'success' | 'error' | 'info'
  text: string
  action?: { label: string; run: () => void }
}

type Show = (kind: ToastItem['kind'], text: string, action?: ToastItem['action']) => void

const ToastContext = createContext<Show>(() => {})

// eslint-disable-next-line react-refresh/only-export-components
export const useToast = () => useContext(ToastContext)

/** 画面下に数秒出る通知。取消などの操作ボタンも付けられる */
export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([])
  const nextId = useRef(1)

  const dismiss = useCallback((id: number) => setItems((list) => list.filter((t) => t.id !== id)), [])

  const show = useCallback<Show>((kind, text, action) => {
    const id = nextId.current++
    setItems((list) => [...list.slice(-2), { id, kind, text, action }])
    setTimeout(() => dismiss(id), action ? 8000 : kind === 'error' ? 7000 : 4000)
  }, [dismiss])

  return (
    <ToastContext.Provider value={show}>
      {children}
      <div className="toasts" role="status" aria-live="polite">
        {items.map((t) => (
          <div key={t.id} className={`toast toast-${t.kind}`}>
            <Icon name={t.kind === 'error' ? 'alert' : 'check'} size={18} />
            <span>{t.text}</span>
            {t.action && (
              <button className="toast-action" onClick={() => { t.action!.run(); dismiss(t.id) }}>{t.action.label}</button>
            )}
            <button className="toast-close" aria-label="閉じる" onClick={() => dismiss(t.id)}><Icon name="close" size={16} /></button>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  )
}

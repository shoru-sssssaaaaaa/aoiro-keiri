import { useCallback, useEffect, useRef, useState } from 'react'
import Icon from './Icon'

type Phase =
  | { kind: 'starting' }
  | { kind: 'live' }
  | { kind: 'confirm'; blob: Blob; url: string }
  | { kind: 'error'; message: string }

const CAMERA_KEY = 'keiri.cameraDeviceId'

function cameraErrorText(err: unknown): string {
  const name = err instanceof DOMException ? err.name : ''
  switch (name) {
    case 'NotAllowedError':
    case 'SecurityError':
      return 'カメラの使用が許可されていません。アドレスバーのカメラのマークから「許可」にして、もう一度お試しください。'
    case 'NotFoundError':
    case 'OverconstrainedError':
      return 'カメラが見つかりません。カメラがパソコンにつながっているか確かめてください。'
    case 'NotReadableError':
    case 'AbortError':
      return 'カメラを起動できませんでした。ほかのアプリ（Zoom など）がカメラを使っていないか確かめてください。'
    default:
      return `カメラを起動できませんでした${err instanceof Error && err.message ? `（${err.message}）` : ''}`
  }
}

function fileName(d = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `receipt-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}.jpg`
}

/**
 * パソコン（またはスマホ）のカメラでレシートを撮る。
 * 撮影 →「この写真でいいですか？」→「はい」で JPEG ファイルとして onCapture に渡す。
 * continuous のときは確認を挟まず、撮るたびに onCapture に渡して撮影を続ける（受信箱の連続撮影）。
 */
export default function CameraCapture({ onCapture, onClose, continuous = false }: { onCapture: (file: File) => void; onClose: () => void; continuous?: boolean }) {
  const videoRef = useRef<HTMLVideoElement>(null)
  const streamRef = useRef<MediaStream | null>(null)
  const [phase, setPhase] = useState<Phase>({ kind: 'starting' })
  const [devices, setDevices] = useState<MediaDeviceInfo[]>([])
  const [deviceId, setDeviceId] = useState<string>(() => localStorage.getItem(CAMERA_KEY) ?? '')
  const [activeId, setActiveId] = useState('')
  const [attempt, setAttempt] = useState(0)
  const [shots, setShots] = useState(0)
  const [flash, setFlash] = useState(false)

  const stop = useCallback(() => {
    streamRef.current?.getTracks().forEach((t) => t.stop())
    streamRef.current = null
  }, [])

  // カメラの起動（カメラを切り替えたとき・再試行したときも起動し直す）
  useEffect(() => {
    let cancelled = false
    // 同じカメラを二重に開けない機種があるので、先に今の映像を止める
    stop()
    const size = { width: { ideal: 1920 }, height: { ideal: 1080 } }
    const open = (id: string) =>
      navigator.mediaDevices.getUserMedia({
        video: id ? { deviceId: { exact: id }, ...size } : { facingMode: 'environment', ...size },
        audio: false,
      })
    open(deviceId)
      // 選んだカメラが外されている・使用中などで開けなければ、既定のカメラで開き直す（許可がないときは同じなので除く）
      .then((stream) => {
        if (deviceId) localStorage.setItem(CAMERA_KEY, deviceId)
        return stream
      }, (err) => {
        if (!deviceId || (err instanceof DOMException && err.name === 'NotAllowedError')) return Promise.reject(err)
        localStorage.removeItem(CAMERA_KEY)
        return open('')
      })
      .then(async (stream) => {
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop())
          return
        }
        streamRef.current = stream
        const video = videoRef.current
        if (video) {
          video.srcObject = stream
          await video.play().catch(() => undefined)
        }
        setActiveId(stream.getVideoTracks()[0]?.getSettings().deviceId ?? '')
        setPhase({ kind: 'live' })
        // 許可された後でないとカメラ名が取れないので、ここで一覧を読む
        const list = await navigator.mediaDevices.enumerateDevices().catch(() => [])
        if (!cancelled) setDevices(list.filter((d) => d.kind === 'videoinput'))
      })
      .catch((err) => {
        if (cancelled) return
        setPhase({ kind: 'error', message: cameraErrorText(err) })
        // 別のカメラなら使えるかもしれないので、選べるようにする
        void navigator.mediaDevices.enumerateDevices().then((list) => {
          if (!cancelled) setDevices(list.filter((d) => d.kind === 'videoinput' && d.deviceId))
        }, () => undefined)
      })
    return () => {
      cancelled = true
    }
  }, [deviceId, attempt, stop])

  // 閉じたらカメラを止める
  useEffect(() => stop, [stop])

  // 確認用のプレビュー URL を片付ける
  const confirmUrl = phase.kind === 'confirm' ? phase.url : undefined
  useEffect(() => () => { if (confirmUrl) URL.revokeObjectURL(confirmUrl) }, [confirmUrl])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const shoot = () => {
    const video = videoRef.current
    if (!video || !video.videoWidth) return
    const canvas = document.createElement('canvas')
    canvas.width = video.videoWidth
    canvas.height = video.videoHeight
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height)
    canvas.toBlob((blob) => {
      if (!blob) {
        setPhase({ kind: 'error', message: '写真を作れませんでした。もう一度お試しください。' })
        return
      }
      if (continuous) {
        // 同じ秒に何枚撮っても名前が重ならないよう、枚数を付ける
        onCapture(new File([blob], fileName().replace('.jpg', `-${shots + 1}.jpg`), { type: 'image/jpeg' }))
        setShots((n) => n + 1)
        setFlash(true)
        setTimeout(() => setFlash(false), 180)
        return
      }
      video.pause()
      setPhase({ kind: 'confirm', blob, url: URL.createObjectURL(blob) })
    }, 'image/jpeg', 0.92)
  }

  const retake = () => {
    void videoRef.current?.play().catch(() => undefined)
    setPhase({ kind: 'live' })
  }

  const accept = () => {
    if (phase.kind !== 'confirm') return
    onCapture(new File([phase.blob], fileName(), { type: 'image/jpeg' }))
    stop()
    onClose()
  }

  const chooseDevice = (id: string) => {
    setPhase({ kind: 'starting' })
    setDeviceId(id)
  }

  return (
    <div className="modal-backdrop" onClick={(e) => { if (e.target === e.currentTarget) onClose() }}>
      <div className="modal camera-modal" role="dialog" aria-modal="true" aria-labelledby="camera-title">
        <div className="modal-head">
          <h3 id="camera-title">{phase.kind === 'confirm' ? 'この写真でいいですか？' : continuous ? '続けて撮影' : 'カメラでレシートを撮影'}</h3>
          <button type="button" className="icon-button" aria-label="閉じる" onClick={onClose}><Icon name="close" size={22} /></button>
        </div>

        <div className="camera-view">
          {/* video は撮り直しに備えて常に置いておき、確認中は写真を上に重ねる */}
          <video ref={videoRef} playsInline muted aria-label="カメラの映像" hidden={phase.kind === 'error'} />
          {phase.kind === 'confirm' && <img src={phase.url} alt="撮影したレシート" />}
          {flash && <div className="camera-flash" aria-hidden="true" />}
          {continuous && shots > 0 && <div className="camera-count" role="status">{shots}枚 送信</div>}
          {phase.kind === 'starting' && <div className="camera-status"><span className="spinner" aria-hidden="true" />カメラを起動しています…</div>}
          {phase.kind === 'error' && (
            <div className="camera-status error" role="alert">
              <Icon name="alert" size={28} />
              <p>{phase.message}</p>
            </div>
          )}
        </div>

        {phase.kind === 'confirm' ? (
          <>
            <p className="hint" style={{ textAlign: 'center' }}>文字や金額がはっきり読めるか確かめてください。「はい」で証憑として添付します。</p>
            <div className="row camera-actions">
              <button type="button" className="secondary big" onClick={retake}>撮り直す</button>
              <button type="button" className="big" onClick={accept} autoFocus><Icon name="check" size={20} />はい</button>
            </div>
          </>
        ) : phase.kind === 'error' ? (
          <div className="row camera-actions">
            {devices.length > 1 && (
              <select aria-label="使うカメラ" value={activeId || deviceId} onChange={(e) => chooseDevice(e.target.value)}>
                {devices.map((d, i) => <option key={d.deviceId} value={d.deviceId}>{d.label || `カメラ ${i + 1}`}</option>)}
              </select>
            )}
            <button type="button" className="secondary big" onClick={onClose}>閉じる</button>
            <button type="button" className="big" onClick={() => { setPhase({ kind: 'starting' }); setAttempt((n) => n + 1) }}>もう一度試す</button>
          </div>
        ) : (
          <>
            <p className="hint" style={{ textAlign: 'center' }}>{continuous
              ? 'レシートを1枚ずつ置いて「撮影」。撮るたびに受信箱へ送り、AIが読み取ります。'
              : 'レシート全体が枠に入るようにして、明るい場所で撮ってください。'}</p>
            <div className="row camera-actions">
              {devices.length > 1 && (
                <select aria-label="使うカメラ" value={activeId || deviceId} onChange={(e) => chooseDevice(e.target.value)}>
                  {devices.map((d, i) => <option key={d.deviceId} value={d.deviceId}>{d.label || `カメラ ${i + 1}`}</option>)}
                </select>
              )}
              <button type="button" className="big shutter" onClick={shoot} disabled={phase.kind !== 'live'}><Icon name="camera" size={22} />撮影</button>
              {continuous && <button type="button" className="secondary big" onClick={onClose}><Icon name="check" size={20} />{shots > 0 ? `完了（${shots}枚）` : '閉じる'}</button>}
            </div>
          </>
        )}
      </div>
    </div>
  )
}

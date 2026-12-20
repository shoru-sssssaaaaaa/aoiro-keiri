// 青色経理の service worker。
// スマホの「共有」から送られた写真・PDF を受け取り、受信箱の画面に渡すためだけに使う。
// 画面やデータはキャッシュしない（いつも最新の画面を開く）。
const SHARE_CACHE = 'shared-receipts' // src/pwa.ts と同じ名前

self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()))

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'POST' || url.origin !== self.location.origin || url.pathname !== '/share-target') return
  event.respondWith((async () => {
    let count = 0
    try {
      const form = await event.request.formData()
      const files = form.getAll('receipts').filter((f) => typeof f !== 'string')
      const cache = await caches.open(SHARE_CACHE)
      const stamp = Date.now()
      await Promise.all(files.map((f, i) => cache.put(
        `/shared/${stamp}-${i}`,
        new Response(f, { headers: { 'Content-Type': f.type || 'application/octet-stream', 'X-File-Name': encodeURIComponent(f.name || 'shared') } }),
      )))
      count = files.length
    } catch {
      // 受け取れなくても受信箱は開く（画面でもう一度選び直せる）
    }
    return Response.redirect(`/inbox?shared=${count}`, 303)
  })())
})

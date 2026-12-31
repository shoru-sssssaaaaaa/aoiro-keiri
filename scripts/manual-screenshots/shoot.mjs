/**
 * 使い方マニュアルのスクリーンショットを撮り直す。画面を変えたら実行する。
 *
 * 1. 空のDBを用意する（見本の帳簿を作るので、ふだんのDBでは動かさない）
 *      createdb keiri_manual
 * 2. バックエンドを起動する（AI はこのスクリプトの中の見本サーバーが答える）
 *      APP_USERNAME=sysadmin APP_PASSWORD=sysadmin-pass DB_URL=jdbc:postgresql://localhost:5432/keiri_manual \
 *      RECEIPT_DIR=$(mktemp -d) ANTHROPIC_API_KEY=dummy ANTHROPIC_BASE_URL=http://localhost:9099 ./gradlew run
 * 3. cd frontend && npm run dev
 * 4. LANG=C.UTF-8 node scripts/manual-screenshots/shoot.mjs（playwright と ffmpeg が必要）
 *
 * frontend/public/manual-images/*.webp と frontend/src/manual/images.json（画像の大きさ）を書き出す。
 */
import { createRequire } from 'node:module'
import { execFileSync } from 'node:child_process'
import { createServer } from 'node:http'
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const { chromium } = createRequire(import.meta.url)('playwright')
const BASE = process.env.BASE_URL ?? 'http://localhost:5173'
const ROOT = new URL('../../frontend/', import.meta.url).pathname
const OUT = join(ROOT, 'public/manual-images')
// 見本の帳簿は2026年分。翌年以降に撮り直しても同じ画面になるよう、ブラウザの日付を止める
const TODAY = '2026-12-26T10:00:00+09:00'
const tmp = mkdtempSync(join(tmpdir(), 'manual-'))

// ---- AI の見本サーバー: 送られてきた順に、下のレシートの中身を返す ----
const RECEIPTS = [
  { shop: '文具のミナト 駅前店', date: '2026-12-22', item: 'コピー用紙 A4 500枚', amount: 1980, no: 'T1234567890123', code: '510' },
  { shop: 'カフェ ひだまり', date: '2026-12-23', item: '打ち合わせ コーヒー 2杯', amount: 1100, no: 'T2345678901234', code: '521' },
  { shop: 'ほんの森書店', date: '2026-12-24', item: 'Webデザインの教科書', amount: 2860, no: 'T3456789012345', code: '520' },
]
// 「AIに質問」の見本: 1回目はマニュアルを読み、2回目に答える
const CHAT_ANSWER = `はい、仕事に使っている分だけ経費にできます。これを[家事按分](#term-家事按分)といいます。

1. 左のメニューの**「家事按分」**を開きます。
2. **「かんたん設定」**で、仕事に使う広さなどを入れます。
3. 家賃は、ふだんは**全額をそのまま登録**します。年末に、生活に使った分をアプリが引きます。

くわしくは[自宅の家賃・電気代](#setup-household)を見てください。`
function chatReply(res, body) {
  const answered = body.messages.at(-1).content?.[0]?.type === 'tool_result'
  const [start, delta] = answered
    ? [{ type: 'text', text: '' }, { type: 'text_delta', text: CHAT_ANSWER }]
    : [{ type: 'tool_use', id: 'toolu_x', name: 'read_manual', input: {} }, { type: 'input_json_delta', partial_json: '{"ids":["setup-household","term-家事按分"]}' }]
  res.writeHead(200, { 'Content-Type': 'text/event-stream' })
  for (const e of [
    { type: 'message_start', message: { id: 'msg_x', type: 'message', role: 'assistant', model: 'mock', content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 1, output_tokens: 1 } } },
    { type: 'content_block_start', index: 0, content_block: start },
    { type: 'content_block_delta', index: 0, delta },
    { type: 'content_block_stop', index: 0 },
    { type: 'message_delta', delta: { stop_reason: answered ? 'end_turn' : 'tool_use', stop_sequence: null }, usage: { output_tokens: 1 } },
    { type: 'message_stop' },
  ]) res.write(`event: ${e.type}\ndata: ${JSON.stringify(e)}\n\n`)
  res.end()
}
// 「面倒を減らす」の見本
const CHORE_ADVICE = {
  proposals: [
    { title: 'いつもの品リストを作る', benefit: '型番を毎回さがさなくてよくなります', steps: ['よく買う物の型番と買うページを書き出す', '「今週のしごと」の買う物に、リンクをつけて入れる'], needs_approval: false },
    { title: '定期便に切り替える', benefit: '毎月の注文がいらなくなります', steps: ['使う量を確かめる', '定期便があるか確かめて申し込む'], needs_approval: true },
  ],
  question: null,
}
let aiCalls = 0
const ai = createServer((req, res) => {
  const chunks = []
  req.on('data', (d) => chunks.push(d))
  req.on('end', () => {
    const body = JSON.parse(Buffer.concat(chunks).toString())
    if (body.stream) return chatReply(res, body)
    const chore = JSON.stringify(body.messages).includes('面倒だった作業')
    const r = chore ? {} : RECEIPTS[aiCalls++ % RECEIPTS.length]
    const text = JSON.stringify(chore ? CHORE_ADVICE : {
      is_receipt: true, transaction_date: r.date, total_amount: r.amount, partner: r.shop, invoice_registration_number: r.no,
      amount_10_percent: r.amount, amount_8_percent: null, account_code: r.code, description: r.item,
    })
    res.writeHead(200, { 'Content-Type': 'application/json' })
    res.end(JSON.stringify({
      id: 'msg_x', type: 'message', role: 'assistant', model: 'mock', stop_reason: 'end_turn', stop_sequence: null,
      content: [{ type: 'text', text }], usage: { input_tokens: 1, output_tokens: 1 },
    }))
  })
}).listen(9099)

// 日付の欄を「2026/12/25」の形で出すために、ブラウザの言語も日本語にする
const browser = await chromium.launch({ args: ['--lang=ja-JP'], env: { ...process.env, LANGUAGE: 'ja' } })
const sizes = {}

// ---- 見本のレシート画像 ----
const paper = await browser.newPage({ viewport: { width: 420, height: 640 }, deviceScaleFactor: 2 })
await paper.goto(BASE + '/manual')
async function receiptImage(r, i) {
  await paper.setContent(`<body style="margin:0;background:#b99b7a;font-family:'Zen Maru Gothic',sans-serif"><div style="margin:28px 46px;background:#fffef8;padding:26px 24px;color:#333;box-shadow:0 6px 16px #0005">
    <h2 style="text-align:center;margin:0 0 4px;font-size:22px">${r.shop}</h2><div style="text-align:center;font-size:13px">登録番号 ${r.no}</div>
    <p style="font-size:14px">${r.date.replaceAll('-', '/')} 14:25</p><h3 style="text-align:center;letter-spacing:.4em">領収書</h3><hr>
    <div style="display:flex;justify-content:space-between;font-size:15px;margin:14px 0"><span>${r.item}</span><span>¥${r.amount.toLocaleString()}</span></div><hr>
    <div style="display:flex;justify-content:space-between;font-size:24px;font-weight:700;margin:14px 0"><span>合計</span><span>¥${r.amount.toLocaleString()}</span></div>
    <div style="font-size:13px">（10%対象 ¥${r.amount.toLocaleString()} 内消費税 ¥${Math.floor(r.amount / 11).toLocaleString()}）</div><p style="text-align:center;margin-top:40px">ありがとうございました</p></div>`)
  const path = join(tmp, `receipt-${i}.png`)
  await paper.screenshot({ path })
  return path
}
const receiptFiles = []
for (const [i, r] of RECEIPTS.entries()) receiptFiles.push(await receiptImage(r, i))

// ---- 会社・人・帳簿を用意 ----
const contextOptions = { baseURL: BASE, locale: 'ja-JP', timezoneId: 'Asia/Tokyo', colorScheme: 'light', reducedMotion: 'reduce', deviceScaleFactor: 2 }
const newContext = async (options) => {
  const context = await browser.newContext(options)
  await context.clock.setFixedTime(new Date(TODAY))
  return context
}
const headers = { 'X-Requested-With': 'aoiro-keiri' }
async function call(ctx, method, path, data) {
  const res = await ctx.request.fetch(`/api${path}`, { method, headers, data })
  if (!res.ok()) throw new Error(`${method} ${path}: ${res.status()} ${await res.text()}`)
  return res.status() === 204 ? undefined : res.json()
}

const admin = await newContext(contextOptions)
await call(admin, 'POST', '/auth/login', { loginId: 'sysadmin', password: 'sysadmin-pass' })
const user = await call(admin, 'POST', '/admin/users', { loginId: 'aoi', displayName: '青井 はな', password: 'manual-sample', superAdmin: false })
const company = await call(admin, 'POST', '/admin/companies', { name: 'あおいデザイン', adminUserId: user.id })
await admin.close()

const pc = await newContext({ ...contextOptions, viewport: { width: 1180, height: 820 }, acceptDownloads: true })
await call(pc, 'POST', '/auth/login', { loginId: 'aoi', password: 'manual-sample' })
const c = (method, path, data) => call(pc, method, `/companies/${company.id}${path}`, data)
const accounts = await c('GET', '/accounts')
const id = (code) => accounts.find((a) => a.code === code).id
const defaultTax = (code) => accounts.find((a) => a.code === code).defaultTaxCode ?? 'OUT'
const expense = (entryDate, description, partner, code, amount, pay = '102', taxCode = defaultTax(code)) => c('POST', '/journal-entries', {
  entryDate, description, partner,
  lines: [{ side: 'D', accountId: id(code), amount, taxCode }, { side: 'C', accountId: id(pay), amount }],
})
const attach = async (entry, amount, partner, buffer) => {
  const res = await pc.request.post(`/api/companies/${company.id}/receipts`, {
    headers, multipart: { entryId: String(entry.id), transactionDate: entry.entryDate, amount: String(amount), partner, file: { name: '明細.png', mimeType: 'image/png', buffer } },
  })
  if (!res.ok()) throw new Error(await res.text())
}

await c('PUT', '/opening/2026', { balances: [{ accountId: id('102'), amount: 850_000 }] })
const mm = (m) => String(m).padStart(2, '0')
for (let m = 1; m <= 12; m++) {
  const monthly = [
    [`2026-${mm(m)}-05`, `${m}月分 家賃`, 'さくら不動産', '516', 120_000, '102', 'NONTAX'],
    [`2026-${mm(m)}-10`, `${m}月分 電気代`, 'みどり電力', '503', 7_800 + ((m * 1370) % 4100), '290'],
    [`2026-${mm(m)}-15`, `${m}月分 スマホ・ネット代`, 'そらモバイル', '505', 6_600, '290'],
    [`2026-${mm(m)}-18`, 'デザインソフト 利用料', 'ピクセルソフト', '518', 3_280, '202'],
  ]
  for (const e of monthly) {
    const image = readFileSync(await receiptImage({ shop: e[2], date: e[0], item: e[1], amount: e[4], no: 'T1234567890123' }, 'monthly'))
    await attach(await expense(...e), e[4], e[2], image)
  }
  const sale = 264_000 + ((m * 7) % 5) * 55_000
  await c('POST', '/journal-entries', {
    entryDate: `2026-${mm(m)}-28`, description: `${m}月分 Webサイト制作`, partner: '株式会社みなと商事',
    lines: [{ side: 'D', accountId: id('102'), amount: sale }, { side: 'C', accountId: id('401'), amount: sale, taxCode: 'SALES10' }],
  })
}
for (const e of [
  ['2026-02-12', '新幹線 大阪出張', 'JR', '504', 28_400, '290'], ['2026-06-03', '名刺 100枚', 'プリント工房', '506', 4_400, '290'],
  ['2026-08-20', '外付けハードディスク', 'でんきのカワセ', '510', 13_800, '202'], ['2026-10-07', '打ち合わせ ランチ', 'カフェ ひだまり', '521', 2_640, '101'],
  ['2026-12-03', 'USBケーブル', 'でんきのカワセ', '510', 1_480, '290'],
]) await expense(...e)

const CLIENT_INVOICE = { name: '青井 はな', address: '東京都渋谷区見本町1-2-3\nみほんマンション101', phone: '03-0000-0000', email: 'aoi@example.com', registrationNo: 'T1234567890123', bankName: 'みほん銀行', branchName: '渋谷支店', accountType: '普通', accountNumber: '1234567', accountHolder: 'アオイ ハナ', feeBearer: '振込側負担' }

// ---- 撮影の道具 ----
const onRight = (locator) => ({ locator, right: true })
/** marks: 印を付ける場所（順に①②③。番号を右に出すときは onRight）。clip: 切り抜く要素（なければ画面全体） */
async function shot(page, name, { marks = [], clip, pad = 12, inView = false, below } = {}) {
  await page.evaluate(() => document.fonts.ready)
  await page.waitForTimeout(250)
  const boxes = []
  for (const m of marks) {
    const box = await (m.right ? m.locator : m).first().boundingBox({ timeout: 5000 })
    if (!box) throw new Error(`${name}: 印を付ける場所が見えません`)
    boxes.push({ ...box, right: m.right === true })
  }
  await page.evaluate((list) => {
    document.querySelectorAll('.manual-mark').forEach((e) => e.remove())
    list.forEach((b, i) => {
      const d = document.createElement('div')
      d.className = 'manual-mark'
      d.style.cssText = `position:absolute;z-index:9999;pointer-events:none;box-sizing:border-box;left:${b.x + scrollX - 5}px;top:${b.y + scrollY - 5}px;width:${b.width + 10}px;height:${b.height + 10}px;border:3px solid #1559d6;border-radius:14px`
      const n = document.createElement('span')
      n.textContent = String(i + 1)
      // 欄の名前を隠さないよう、左の線の上に置く（背の高い枠は上のほうに）
      // 小さいもの（チェックや文字だけのボタン）は、番号で隠れないよう枠の外に出す
      const out = b.width < 40 ? -34 : -20
      const left = b.x < 24 ? -2 : out
      const top = b.height > 130 ? 24 : b.height / 2 - 12
      n.style.cssText = `position:absolute;${b.right ? `right:${out}px` : `left:${left}px`};top:${top}px;width:28px;height:28px;border-radius:50%;background:#1559d6;color:#fff;font:700 16px/28px sans-serif;text-align:center;box-shadow:0 0 0 2px #fff`
      d.append(n)
      document.body.append(d)
    })
  }, boxes)
  // 切り抜いた写真に、右下に浮いているボタンが重ならないようにする
  await page.evaluate((hide) => document.querySelector('.chat-launcher')?.style.setProperty('visibility', hide ? 'hidden' : ''), !!clip && !inView)
  const png = join(tmp, `${name}.png`)
  let area
  if (clip) {
    const list = Array.isArray(clip) ? clip : [clip]
    const rects = []
    for (const l of list) rects.push(await l.first().boundingBox())
    const scroll = await page.evaluate(() => ({ x: scrollX, y: scrollY, w: document.documentElement.scrollWidth, h: document.documentElement.scrollHeight }))
    const x1 = Math.max(0, Math.min(...rects.map((r) => r.x)) - pad)
    const y1 = Math.max(0, Math.min(...rects.map((r) => r.y)) + scroll.y - pad)
    const x2 = Math.min(scroll.w, Math.max(...rects.map((r) => r.x + r.width)) + pad)
    let y2 = Math.min(scroll.h, Math.max(...rects.map((r) => r.y + r.height)) + scroll.y + pad)
    if (below) y2 = Math.min(y2, y1 + below)
    area = { x: x1, y: y1, width: x2 - x1, height: y2 - y1 }
  }
  await page.screenshot({ path: png, fullPage: !!clip && !inView, ...(area ? { clip: area } : {}) })
  await page.evaluate(() => document.querySelectorAll('.manual-mark').forEach((e) => e.remove()))
  execFileSync('ffmpeg', ['-y', '-loglevel', 'error', '-i', png, '-c:v', 'libwebp', '-quality', '78', '-compression_level', '6', join(OUT, `${name}.webp`)])
  const dim = readFileSync(png)
  sizes[`${name}.webp`] = { width: Math.round(dim.readUInt32BE(16) / 2), height: Math.round(dim.readUInt32BE(20) / 2) }
  console.log(name, sizes[`${name}.webp`])
}
const button = (scope, name, exact = false) => scope.getByRole('button', { name, exact })
const card = (page, title) => page.locator('.card').filter({ has: page.getByRole('heading', { name: title }) })
const field = (scope, label) => scope.locator('label').filter({ hasText: label }).locator('input, select, textarea').first()
const amountField = (scope, label) => scope.locator('div').filter({ has: scope.page().locator(`:scope > .field-label`, { hasText: label }) }).last().locator('.amount-input input').first()
const amountBox = (scope, label) => scope.locator('div').filter({ has: scope.page().locator(`:scope > .field-label`, { hasText: label }) }).last()
const open = async (page, path) => { await page.goto(path); await page.waitForLoadState('networkidle') }
const closeToasts = (page) => page.addStyleTag({ content: '.toasts{display:none!important}' })

rmSync(OUT, { recursive: true, force: true })
execFileSync('mkdir', ['-p', OUT])

// ---- ログイン ----
{
  const ctx = await newContext({ ...contextOptions, viewport: { width: 720, height: 560 } })
  const page = await ctx.newPage()
  await open(page, '/')
  await field(page, 'ログインID').fill('aoi')
  await field(page, 'パスワード').fill('manual-sample')
  await shot(page, 'login', { marks: [field(page, 'ログインID'), field(page, 'パスワード'), button(page, 'ログイン')], clip: page.locator('.login-card'), pad: 26 })
  await ctx.close()
}

const page = await pc.newPage()
page.on('dialog', (d) => d.accept())
// マウスが乗ったままの見た目にしない
const rest = () => page.mouse.move(2, 2)

// ---- 最初の準備 ----
await open(page, '/company')
{
  const f = page.locator('#invoice-issuer')
  for (const [label, v] of [['正式名称', CLIENT_INVOICE.name], ['登録番号', CLIENT_INVOICE.registrationNo], ['住所', CLIENT_INVOICE.address], ['電話', CLIENT_INVOICE.phone], ['メール', CLIENT_INVOICE.email], ['金融機関名', CLIENT_INVOICE.bankName], ['支店名', CLIENT_INVOICE.branchName], ['口座番号', CLIENT_INVOICE.accountNumber], ['口座名義', CLIENT_INVOICE.accountHolder]]) await field(f, label).fill(v)
  await shot(page, 'company-issuer', { marks: [field(f, '正式名称'), field(f, '登録番号'), field(f, '金融機関名'), button(f, '保存')], clip: f })
  await button(f, '保存').click()
  await closeToasts(page)
  await shot(page, 'company-members', { marks: [field(page, 'ログインID'), page.locator('form.card').last().locator('select'), button(page.locator('form.card').last(), '追加')], clip: page.locator('form.card').last() })
}

await open(page, '/closing?year=2026')
{
  const o = card(page, /期首残高/)
  const bank = o.getByRole('row').filter({ hasText: '普通預金' })
  await shot(page, 'opening', { marks: [bank.locator('.amount-input'), button(o, '前年から繰り越す'), button(o, '保存', true)], clip: o })
}

await open(page, '/household?year=2026')
{
  const q = card(page, 'かんたん設定')
  await button(q, 'はじめる').click()
  await field(q, '仕事スペース').fill('10')
  await field(q, '家全体').fill('50')
  await field(q, '仕事で使う（時間').fill('40')
  await field(q, '使う時間全体').fill('100')
  await rest()
  await shot(page, 'household-setup', { marks: [q.locator('.preset-grid'), q.locator('.basis-box').nth(0), q.locator('.basis-box').nth(1), button(q, '件のルールを保存')], clip: q })
  await button(q, '件のルールを保存').click()
  await page.waitForTimeout(600)
}

// ---- ふだん: 取引登録 ----
await open(page, '/new')
{
  const layout = page.locator('.entry-layout')
  const form = layout.locator('.card').nth(1)
  await form.locator('.chips').getByRole('button', { name: '消耗品費' }).or(form.locator('select[aria-label="科目"]')).first().waitFor()
  await shot(page, 'entry-map', {
    marks: [page.locator('.page-head .segmented'), layout.locator('.capture-choices'), field(form, '品名'), form.locator('.amount-input'), form.locator('input[type="date"]'),
      form.locator('select[aria-label="科目"]'), form.locator('.segmented'), form.locator('button[type="submit"]')],
    clip: [page.locator('.page-head'), layout],
  })
  await field(form, '品名').fill('USBハブ')
  await form.locator('.amount-input input').fill('2480')
  await form.locator('select[aria-label="科目"]').selectOption({ label: '消耗品費' })
  await button(form, '個人払い').click()
  await form.locator('details summary').click()
  await field(form, '取引先').fill('でんきのカワセ')
  await rest()
  await shot(page, 'entry-filled', { marks: [field(form, '品名'), form.locator('.amount-input'), form.locator('select[aria-label="科目"]'), form.locator('.segmented'), form.locator('button[type="submit"]')], clip: form })
  await form.locator('button[type="submit"]').click()
  await page.locator('.toast').waitFor()
  await shot(page, 'entry-toast', { marks: [button(page.locator('.toast'), '取り消す')], clip: page.locator('.toast'), pad: 24 })

  await open(page, '/new')
  await page.locator('.capture.upload input').setInputFiles(receiptFiles[0])
  await page.locator('.ai-banner', { hasText: '入力しました' }).waitFor()
  await rest()
  await shot(page, 'entry-ai', { marks: [layout.locator('.capture-preview'), page.locator('.ai-banner'), form.locator('button[type="submit"]')], clip: layout })
}

// ---- 用語の説明 ----
await open(page, '/new')
{
  const form = page.locator('.entry-layout .card').nth(1)
  const term = form.locator('.term-trigger', { hasText: '科目' }).first()
  await term.hover()
  await page.locator('.term-pop').waitFor()
  await shot(page, 'term-tip', { marks: [term], clip: [term, page.locator('.term-pop')], pad: 40, inView: true })
  await rest()
}

// ---- 売上 ----
await open(page, '/new')
{
  await button(page, '売上・収入').click()
  const form = page.locator('.entry-layout .card').nth(1)
  await field(form, '内容').fill('雑誌のコラム 原稿料')
  // 見本の会社は事業用の口座を使っている
  await button(form, '事業口座').click()
  await form.locator('.amount-input input').first().fill('110000')
  await form.locator('input[type="date"]').fill('2026-12-21')
  await form.getByText('されて入金された').locator('xpath=ancestor-or-self::label').locator('input').check()
  if (!(await form.locator('details').evaluate((d) => d.open))) await form.locator('details summary').click()
  await field(form, '取引先').fill('株式会社ほしぞら出版')
  await rest()
  await shot(page, 'income', { marks: [button(page, '売上・収入'), field(form, '内容'), form.locator('.amount-input').first(), form.locator('.segmented'), form.locator('.amount-input').nth(1), field(form, '取引先'), form.locator('button[type="submit"]')], clip: [page.locator('.page-head'), form] })
  await form.locator('button[type="submit"]').click()
  await page.locator('.toast').waitFor()
}

await open(page, '/invoices/new')
{
  const [to, items] = [card(page, '宛先と期間'), card(page, '請求明細')]
  await field(to, '請求先').fill('株式会社こもれび企画')
  await field(to, '発行日').fill('2026-12-25')
  await items.locator('.invoice-item input').first().fill('ロゴデザイン制作')
  await items.locator('.invoice-item .amount-input input').fill('150000')
  await rest()
  await shot(page, 'invoice-form', { marks: [field(to, '請求先'), field(to, '発行日'), field(to, '支払期日'), items.locator('.invoice-item'), items.locator('.segmented'), items.locator('.invoice-totals')], clip: [to, items] })
  const actions = page.locator('.invoice-actions')
  await shot(page, 'invoice-save', { marks: [button(actions, 'プレビュー'), button(actions, '保存して PDF を作る')], clip: actions, pad: 26 })
  await button(actions, '保存して PDF を作る').click()
  const after = card(page, 'PDF と売上')
  await after.waitFor()
  await closeToasts(page)
  await page.waitForTimeout(500)
  await rest()
  await shot(page, 'invoice-book', { marks: [after.getByRole('link', { name: 'ダウンロード' }), after.locator('.segmented'), button(after, /売上 .* を記帳/)], clip: after })
  await button(after, /売上 .* を記帳/).click()
  await button(after, '個人の口座に入金された').waitFor()
  await rest()
  await shot(page, 'invoice-paid', { marks: [after.getByLabel('入金日'), button(after, '個人の口座に入金された'), button(after, '事業用の口座に入金された')], clip: after })
  await open(page, '/invoices')
  await shot(page, 'invoice-list', { marks: [page.getByRole('link', { name: '前回をコピーして作成' }), page.getByRole('link', { name: '新しい請求書' }), page.locator('.invoice-row .sub').nth(1)], clip: page.locator('main section') })
}

// ---- 明細取込 ----
await open(page, '/import')
{
  const csv = join(tmp, '入出金明細.csv')
  writeFileSync(csv, ['日付,摘要,お支払金額,お預り金額', '2026/12/08,サーバー代 クモノス,1320,', '2026/12/11,ミンナノ文具,880,', '2026/12/17,カード引落 ピクセルカード,3280,', '2026/12/20,ATM 生活費,80000,'].join('\n'))
  await page.locator('input[type="file"]').setInputFiles(csv)
  const [f, map] = [card(page, '1. ファイルを選ぶ'), card(page, '2. 列の対応')]
  await map.waitFor()
  await shot(page, 'import-file', { marks: [f.locator('select'), f.locator('input[type="file"]'), map.locator('.search'), button(map, '明細を確認')], clip: [f, map] })
  await button(map, '明細を確認').click()
  const rows = card(page, '3. 取り込む明細')
  await rows.waitFor()
  const pick = async (i, label, remember) => {
    const tr = rows.locator('tbody tr').nth(i)
    await tr.locator('select').first().selectOption({ label })
    if (remember) await tr.locator('input[type="checkbox"]').last().check()
  }
  await pick(0, '通信費', true)
  await pick(1, '消耗品費', false)
  await pick(2, '未払金', true)
  await pick(3, '事業主貸', true)
  await rest()
  const tr = rows.locator('tbody tr').first()
  await shot(page, 'import-rows', { marks: [tr.locator('select').first(), onRight(tr.locator('input[type="checkbox"]').last()), button(rows, '件を仕訳にする')], clip: rows })
  await button(rows, '件を仕訳にする').click()
  await page.locator('.notice.info').waitFor()
}

// ---- 仕訳帳・仕訳 ----
await open(page, '/journal')
{
  const tabs = page.locator('.journal-tabs')
  await page.locator('.donut').waitFor()
  await shot(page, 'journal', { marks: [tabs, page.locator('.journal-filters'), page.locator('.breakdown'), page.locator('.entry-table tbody tr').first()], clip: page.locator('main section'), pad: 24, below: 1140 })
  const row = page.locator('.entry-table tbody tr').filter({ hasText: 'USBハブ' })
  const list = row.locator('xpath=ancestor::table')
  await shot(page, 'journal-row', { marks: [row.getByRole('link', { name: '訂正' }), onRight(button(row, '削除'))], clip: [list.locator('thead'), row], pad: 26 })
  await row.getByRole('link', { name: '訂正' }).click()
  await page.getByRole('heading', { name: '仕訳の訂正' }).waitFor()
  await page.waitForLoadState('networkidle')
  const form = page.locator('form.card')
  await page.locator('input.amount').first().fill('2840')
  await page.locator('input.amount').nth(1).fill('2840')
  await rest()
  await shot(page, 'journal-edit', { marks: [field(form, '品名'), page.locator('input.amount').first(), page.locator('input.amount').nth(1), button(form, '訂正を保存')], clip: form })
  await shot(page, 'journal-attach', { marks: [page.locator('label.button', { hasText: 'ファイルをアップロード' }), button(page, 'アップロード済みから選ぶ')], clip: card(page, '証憑') })
  await button(form, '訂正を保存').click()
  await page.waitForURL(/journal(\?|$)/)
}

// ---- 高い買い物（固定資産） ----
await open(page, '/journal/new')
{
  const form = page.locator('form.card')
  await field(form, '品名').fill('ノートパソコン')
  await field(form, '日付').fill('2026-07-10')
  await field(form, '取引先').fill('でんきのカワセ')
  const [d, cr] = [form.locator('tbody tr').nth(0), form.locator('tbody tr').nth(1)]
  await d.locator('select').nth(1).selectOption({ label: '110 工具器具備品' })
  await d.locator('input.amount').fill('248000')
  await d.locator('select').nth(2).selectOption('PURCH10')
  await cr.locator('select').nth(1).selectOption({ label: '102 普通預金' })
  await cr.locator('input.amount').fill('248000')
  await rest()
  await shot(page, 'asset-journal', { marks: [field(form, '品名'), d, cr, button(form, '登録', true)], clip: form })
  await button(form, '登録', true).click()
  await page.waitForURL(/journal\?/)
}
await open(page, '/closing?year=2026')
{
  const a = card(page, /減価償却/).last()
  await field(a, '資産名').fill('ノートパソコン')
  await field(a, '取得日').fill('2026-07-10')
  await field(a, '使用開始日').fill('2026-07-10')
  await field(a, '取得価額').fill('248000')
  await rest()
  await shot(page, 'asset-form', { marks: [field(a, '資産名'), field(a, '取得日'), field(a, '取得価額'), field(a, '耐用年数'), a.locator('select').last(), button(a, '資産を登録')], clip: a.locator('form'), pad: 22 })
  await button(a, '資産を登録').click()
  await button(a, '減価償却費の仕訳を作成').waitFor()
  await rest()
  await shot(page, 'depreciation', { marks: [button(a, '減価償却費の仕訳を作成')], clip: a, below: 260 })
  await button(a, '減価償却費の仕訳を作成').click()
  await page.locator('.notice.info').waitFor()
}

// ---- AIに質問 ----
const askHome = async (p) => {
  const chat = p.locator('.chat-panel')
  await chat.getByRole('button', { name: '自宅の家賃は経費にできる？' }).click()
  await chat.locator('.chat-sources').waitFor()
  await rest()
  return chat
}
{
  const ctx = await newContext({ ...contextOptions, viewport: { width: 1280, height: 820 }, storageState: await pc.storageState() })
  const p = await ctx.newPage()
  await open(p, '/')
  await shot(p, 'chat-button', { marks: [button(p, 'AIに質問')] })
  await button(p, 'AIに質問').click()
  const chat = await askHome(p)
  await shot(p, 'chat', { marks: [chat.getByRole('textbox'), chat.locator('.chat-answer'), chat.locator('.chat-sources')] })
  await ctx.close()
}

// ---- 家事按分の仕訳 ----
await open(page, '/household?year=2026')
{
  const p = card(page, '2026年の振替予定')
  await shot(page, 'household-entry', { marks: [p.locator('tr.total'), button(p, '家事按分の仕訳を作成')], clip: p })
}

// ---- スマホ ----
const phone = await newContext({ ...contextOptions, viewport: { width: 390, height: 780 }, isMobile: true, hasTouch: true, storageState: await pc.storageState() })
const m = await phone.newPage()
await open(m, '/')
{
  const nav = m.locator('.bottom-nav')
  await shot(m, 'm-home', { marks: [nav.locator('.fab'), button(nav, 'メニュー')] })
  await button(nav, 'メニュー').click()
  await m.waitForTimeout(300)
  await shot(m, 'm-menu')
}
await open(m, '/')
await button(m.locator('.topbar'), 'AIに質問').click()
await askHome(m)
await shot(m, 'm-chat')
await open(m, '/inbox')
{
  await m.getByRole('button', { name: '説明を閉じる' }).click()
  const buttons = m.locator('.inbox-capture-buttons')
  await shot(m, 'm-inbox-empty', { marks: [buttons.locator(':scope > *').first(), buttons.locator(':scope > *').nth(1)] })
  const input = m.locator('input[type="file"][multiple]')
  aiCalls = 1
  await input.setInputFiles(receiptFiles[1])
  const box = m.locator('.inbox-card').first()
  await button(box, /OK .* を登録/).waitFor({ timeout: 30_000 })
  await m.addStyleTag({ content: '.toasts,.topbar,.bottom-nav{display:none!important}' })
  await box.scrollIntoViewIfNeeded()
  await shot(m, 'm-inbox-card', { marks: [field(box, '品名'), box.locator('.amount-input'), box.locator('select').first(), box.locator('.segmented'), button(box, /OK .* を登録/)], clip: box, pad: 16 })
}
await phone.close()

// ---- 証憑 ----
await open(page, '/receipts')
{
  await shot(page, 'receipts', { marks: [page.locator('label.button', { hasText: 'ファイルをアップロード' }), page.locator('form.card .search'), button(page, 'ひも付け待ちだけ')], clip: page.locator('main section'), below: 640 })
  await button(page, 'ひも付け待ちだけ').click()
  const r = page.locator('.receipt').first()
  await button(r, 'ひも付ける').waitFor()
  await page.waitForTimeout(400)
  await rest()
  await shot(page, 'receipt-link', { marks: [button(r, 'ひも付ける'), r.getByRole('link', { name: '取引を作る' })], clip: r, pad: 26 })
}

// ---- ホーム・集計・決算書 ----
await open(page, '/')
{
  await page.locator('.todo li').first().waitFor()
  await page.locator('.outlook-card').waitFor()
  // やることと申告の期限まで1枚に入るよう、この画面だけ縦に長く撮る
  await page.setViewportSize({ width: 1180, height: 1300 })
  await shot(page, 'home', { marks: [page.locator('.side-nav'), page.getByRole('link', { name: '使い方マニュアル' }).last(), page.locator('.kpis'), card(page, 'やること'), card(page, '申告の期限')] })
  await page.setViewportSize({ width: 1180, height: 820 })
}
await open(page, '/reports')
{
  await shot(page, 'reports-pl', { marks: [page.locator('tr.total').nth(0), page.locator('tr.total').nth(1), page.locator('tr.total').nth(2)], clip: card(page, /損益計算書/) })
  await shot(page, 'reports-tax', { marks: [card(page, '消費税（概算）').locator('tr.total')], clip: card(page, '消費税（概算）') })
}
await open(page, '/household?year=2026')
await button(card(page, '2026年の振替予定'), '家事按分の仕訳を作成').click()
await page.locator('.toast').waitFor()
await open(page, '/statement')
await shot(page, 'statement', { marks: [page.locator('.toolbar select').first(), page.locator('.toolbar select').nth(1), button(page, '印刷・PDF保存'), page.locator('.card.page').first().locator('tr.total').last()], clip: [page.locator('.page-head'), page.locator('.card.page').first()] })

// ---- 確定申告 ----
await open(page, '/tax-outlook')
{
  await shot(page, 'outlook', { marks: [page.locator('#outlook-kpis .kpi').first(), page.locator('#outlook-kpis .kpi').last()], clip: page.locator('#outlook-kpis'), pad: 14 })
  const sim = page.locator('#simulator')
  await amountField(sim, '経費をあと').fill('100000')
  await amountField(sim, 'ふるさと納税').fill('20000')
  await sim.locator('.outlook-answer:not(.busy) tbody tr').nth(1).waitFor()
  await shot(page, 'outlook-simulator', { marks: [amountBox(sim, '経費をあと').locator('.amount-input'), amountBox(sim, 'ふるさと納税').locator('.amount-input'), onRight(sim.locator('.outlook-result'))], clip: sim })
}

await open(page, '/tax-return')
{
  const filer = page.locator('#filer')
  for (const [label, v] of [['氏名', '青井 はな'], ['フリガナ', 'アオイ ハナ'], ['生年月日', '1990-04-01'], ['電話番号', '03-0000-0000'], ['郵便番号', '1500002'], ['住所（納税地）', '東京都渋谷区見本町1-2-3 みほんマンション101'], ['職業・業種', 'Webデザイナー'], ['屋号', 'あおいデザイン'], ['提出先の税務署', '渋谷'], ['利用者識別番号', '1234-5678-9012-3456'], ['金融機関名', 'みほん'], ['支店名', '渋谷'], ['口座番号', '1234567']]) await field(filer, label).fill(v)
  await rest()
  await shot(page, 'tax-filer', { marks: [field(filer, '氏名'), field(filer, '提出先の税務署'), field(filer, '利用者識別番号'), field(filer, '金融機関名'), button(filer, '申告者の情報を保存')], clip: filer })
  await button(filer, '申告者の情報を保存').click()
  await page.waitForTimeout(600)

  const inputs = card(page, '給与・家族')
  await closeToasts(page)
  await shot(page, 'tax-family', { marks: [inputs.getByText('副業モード: 会社からの給与もある').locator('xpath=ancestor-or-self::label'), inputs.getByText('配偶者がいる').locator('xpath=ancestor-or-self::label'), button(inputs, '扶養親族を追加')], clip: inputs, below: 420 })
  const line = (name) => inputs.getByPlaceholder(name, { exact: true }).first()
  const amountNext = (l) => l.locator('xpath=ancestor::div[contains(@class,"row")][1]').locator('.amount-input input')
  await line('国民年金').fill('国民年金')
  await amountNext(line('国民年金')).fill('210120')
  await line('小規模企業共済').fill('小規模企業共済')
  await amountNext(line('小規模企業共済')).fill('120000')
  const donation = inputs.getByPlaceholder('寄附先（例: 北海道○○町）').first()
  await donation.fill('北海道みほん町')
  await amountNext(donation).fill('30000')
  const loc = inputs.locator('#withholding input').first()
  if (await loc.count()) await loc.fill('東京都千代田区見本町4-5-6')
  await rest()
  await shot(page, 'tax-deductions', { marks: [line('国民年金'), line('小規模企業共済'), inputs.locator('summary', { hasText: '生命保険料' }), donation, field(inputs, '青色申告特別控除'), button(inputs, '保存して計算し直す')], clip: [inputs.getByRole('heading', { name: /所得控除/ }), button(inputs, '保存して計算し直す')], pad: 26 })
  await button(inputs, '保存して計算し直す').click()
  await page.waitForTimeout(900)
  await closeToasts(page)
  await rest()
  const checks = card(page, '提出前チェック')
  await shot(page, 'tax-checks', { marks: [checks.locator('li').first()], clip: checks })
  const result = card(page, '計算結果')
  await shot(page, 'tax-result', { marks: [result.locator('.kpi').first()], clip: result.locator('.kpis'), pad: 22 })
  const exp = card(page, 'を書き出す')
  await shot(page, 'tax-export', { marks: [field(exp, 'マイナンバー'), button(exp, 'e-Tax 用ファイルを書き出す')], clip: exp, below: 300 })
  const [dl] = await Promise.all([page.waitForEvent('download'), button(exp, 'e-Tax 用ファイルを書き出す').click()])
  console.log('download', dl.suggestedFilename())

  await button(page.locator('.toolbar'), '消費税').click()
  const res = card(page, '計算結果')
  await res.waitFor()
  await rest()
  const base = card(page, '帳簿の外から入れる数字')
  await shot(page, 'tax-consumption', { marks: [button(page.locator('.toolbar'), '消費税'), res.locator('.kpi').first()], clip: [page.locator('.toolbar'), res.locator('.kpis')], pad: 18 })
  await shot(page, 'tax-consumption-base', { marks: [amountBox(base, '基準期間').locator('.amount-input'), button(base, '保存して計算し直す')], clip: base })
}

// ---- 毎月の支払い（ホームの「やること」を変えないよう、ホームのあとに登録する） ----
await open(page, '/monthly?year=2026')
{
  await page.getByRole('button', { name: '最初の支払いを追加' }).click()
  const d = page.locator('.modal')
  await button(d, '電気代').click()
  await field(d, '支払日のめやす').selectOption('10')
  await field(d, 'キーワード').fill('みどり電力')
  await rest()
  await shot(page, 'monthly-add', { marks: [d.locator('.chips'), field(d, '名前'), field(d, '科目'), field(d, '支払日のめやす'), field(d, 'キーワード'), field(d, '最初の月'), button(d, '追加', true)], clip: d })
  await button(d, '追加', true).click()
  await page.locator('.monthly-table').waitFor()
  await c('POST', '/monthly-payments', { name: '家賃', accountId: id('516'), keyword: 'さくら不動産', dueDay: 5, startMonth: '2026-01' })
  await c('POST', '/monthly-payments', { name: 'スマホ・ネット代', accountId: id('505'), keyword: 'そらモバイル', dueDay: 15, startMonth: '2026-01' })
  // 明細取込で入れた12月分だけがあり、11月分が抜けている
  await c('POST', '/monthly-payments', { name: 'サーバー代', accountId: id('505'), keyword: 'サーバー代', dueDay: 8, startMonth: '2026-11' })
  await open(page, '/monthly?year=2026')
  const missing = page.locator('#monthly-missing')
  const table = page.locator('#monthly-table')
  await missing.getByRole('link', { name: '登録する' }).waitFor()
  await rest()
  await shot(page, 'monthly-payments', { marks: [missing.getByRole('link', { name: '登録する' }), onRight(button(missing, '支払いなし')), table.locator('.month-mark.missing'), onRight(button(table, 'サーバー代 を編集'))], clip: [missing, table] })
}

// ---- 資産管理番号（ほかの画面の数字を変えないよう、最後に登録する） ----
await open(page, '/new')
{
  const form = page.locator('.entry-layout .card').nth(1)
  await field(form, '品名').fill('外付けモニター 27インチ')
  await form.locator('.amount-input input').fill('32800')
  await form.locator('select[aria-label="科目"]').selectOption({ label: '消耗品費' })
  await button(form, 'カード').click()
  const issue = form.locator('.equipment-issue')
  await issue.locator('input[type="checkbox"]').check()
  await issue.locator('input[placeholder="A-0001"]').waitFor()
  await rest()
  await shot(page, 'equipment-issue', { marks: [issue.locator('input[type="checkbox"]'), field(issue, '個数'), field(issue, '番号（')], clip: [issue, form.locator('button[type="submit"]')], pad: 44 })
  await form.locator('button[type="submit"]').click()
  await page.locator('.toast').waitFor()
  await shot(page, 'equipment-toast', { clip: page.locator('.toast'), pad: 24 })
  await c('POST', '/equipment', { name: '仕事用のいす', acquiredOn: '2024-04-08', cost: 24_800, location: '仕事部屋' })
  const camera = await c('POST', '/equipment', { name: '撮影用カメラ', acquiredOn: '2025-05-20', cost: 88_000, location: '棚の2段目', memo: 'レンズつき' })
  await c('PUT', `/equipment/${camera.id}/check`, { date: '2026-12-26' })
  await open(page, '/equipment')
  const row = page.locator('.equipment-row').first()
  await row.waitFor()
  await rest()
  await shot(page, 'equipment-list', { marks: [page.locator('input[type="search"]'), button(page, '棚卸しがまだ'), row.locator('.asset-no'), button(row, '確認した'), onRight(button(row, '編集'))], clip: [page.locator('.card').filter({ has: page.locator('input[type="search"]') }), page.locator('.equipment-row').last()], pad: 28 })
}

// ---- 今週のしごと（請求書の一覧などを変えないよう、最後に登録する） ----
await c('POST', '/invoices', { invoice: { invoiceNo: '2026-11', title: '2026年11月分', issueDate: '2026-11-30', periodFrom: '2026-11-01', periodTo: '2026-11-30', dueDate: '2026-12-31', clientName: '株式会社みなと商事', items: [{ name: 'Webサイト制作', amount: 240_000 }] } })
await c('POST', '/errands', { kind: 'BUY', title: 'プリンターのインク', url: 'https://example.com/', note: '4色パック' })
await c('POST', '/errands', { kind: 'DEADLINE', title: 'ドメインの更新', dueOn: '2027-01-10' })
await open(page, '/week')
{
  const row = (text) => page.locator('.weekly-row').filter({ hasText: text })
  const receipt = page.locator('.weekly-card').filter({ hasText: '品名と金額は入力済み' }).locator('.weekly-row').first()
  await button(receipt, 'OK').click()
  await button(row('株式会社みなと商事'), 'OK').click()
  // 下に貼り付くボタンが途中のカードに重ならないよう、縦に長く撮る
  await page.setViewportSize({ width: 1180, height: 1500 })
  await rest()
  await shot(page, 'week', { marks: [button(receipt, 'OK'), button(row('株式会社みなと商事'), 'OK'), row('プリンターのインク').locator('label.button'), button(row('ドメインの更新'), '知らせた'), page.locator('.weekly-submit')], clip: [page.locator('.page-head'), page.locator('.weekly-submit')] })
  await page.setViewportSize({ width: 1180, height: 820 })
}

// ---- 面倒を減らす ----
await c('PUT', '/monthly-reward', { amount: 10_000 })
await open(page, '/week/less')
{
  const form = page.locator('form.card').first()
  await form.locator('textarea').fill('プリンターのインクを、毎月さがして注文するのが面倒')
  await button(form, '減らし方を考えてもらう').click()
  // 時計を止めているので画面の定期的な読み直しが動かない。案ができるのを待って開き直す
  for (let i = 0; i < 50 && !(await c('GET', '/chores'))[0]?.proposals; i++) await new Promise((r) => setTimeout(r, 200))
  await open(page, '/week/less')
  await button(page, 'この方法にする').first().waitFor()
  await form.locator('textarea').fill('プリンターのインクを、毎月さがして注文するのが面倒')
  await page.locator('.toast').waitFor({ state: 'detached' }).catch(() => undefined)
  await rest()
  await shot(page, 'week-less', { marks: [form.locator('textarea'), button(form, '減らし方を考えてもらう'), button(page, 'この方法にする').first()], clip: [page.locator('.weekly-tabs'), page.locator('.chore')] })
}

// ---- 今週の報告 ----
{
  const [chore] = await c('GET', '/chores')
  // 経理担当が選んだことにして、会社管理者への質問を出す
  await c('POST', '/members', { loginId: 'tetsudai', role: 'ACCOUNTANT', displayName: '手伝う人', password: 'tetsudai-pass' })
  const helper = await newContext(contextOptions)
  await call(helper, 'POST', '/auth/login', { loginId: 'tetsudai', password: 'tetsudai-pass' })
  await call(helper, 'PUT', `/companies/${company.id}/chores/${chore.id}/choice`, { title: '定期便に切り替える' })
  await helper.close()
}
await open(page, '/week/report')
{
  const row = (text) => page.locator('.weekly-row').filter({ hasText: text })
  await row('定期便に切り替える').waitFor()
  await page.setViewportSize({ width: 1180, height: 1500 })
  await rest()
  await shot(page, 'week-report', { marks: [page.locator('.card').first(), button(page, '送ってOK').first(), button(page, '始めてOK'), button(page, '済ませた')], clip: [page.locator('.weekly-tabs'), page.locator('.weekly .card').last()] })
  await page.setViewportSize({ width: 1180, height: 820 })
}

await open(page, '/account')
{
  const f = page.locator('form.card')
  await shot(page, 'account', { marks: [card(page, '画面の明るさ').locator('.segmented'), field(f, '今のパスワード'), button(f, '変更する'), button(page, 'ログアウト')], clip: page.locator('main section') })
}

writeFileSync(join(ROOT, 'src/manual/images.json'), `${JSON.stringify(sizes, null, 2)}\n`)
console.log(`${readdirSync(OUT).length} 枚`)
await browser.close()
ai.close()
rmSync(tmp, { recursive: true, force: true })

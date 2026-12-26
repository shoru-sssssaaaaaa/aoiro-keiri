import { Marked, type TokenizerAndRendererExtension, type Tokens } from 'marked'

/**
 * 使い方マニュアルの本文。1章 = content/NN-<章id>.md の1ファイル。
 * - 1行目「# 題 {#章id}」、節「## 題 {#節id}」。id は /manual#id で開くリンクに使うので変えない
 * - 画像は public/manual-images/ のファイル名だけを書く。見えなくても意味が通る代替テキストを付ける
 * - 用語は [仕訳](#term-仕訳) と書くと用語集（help/glossary.ts）に飛ぶ
 * - 「> [!TIP]」「> [!WARN]」「> [!EXAMPLE]」で始まる引用は、色つきの囲みになる
 */
export interface ManualSection {
  id: string
  title: string
  markdown: string
}

export interface ManualChapter {
  id: string
  title: string
  /** 最初の節より前の本文 */
  intro: string
  sections: ManualSection[]
}

export type ImageSizes = Record<string, { width: number; height: number }>

const HEADING = /^(#{1,2}) (.+?) \{#([a-z0-9-]+)\}$/

export function parseChapter(source: string): ManualChapter {
  let chapter: ManualChapter | undefined
  let buffer: string[] = []
  const flush = () => {
    const text = buffer.join('\n').trim()
    buffer = []
    if (!chapter) return
    const last = chapter.sections.at(-1)
    if (last) last.markdown = text
    else chapter.intro = text
  }
  for (const line of source.split('\n')) {
    const m = HEADING.exec(line)
    if (!m) {
      if (/^#{1,2} /.test(line)) throw new Error(`見出しに {#id} がありません: ${line}`)
      buffer.push(line)
      continue
    }
    flush()
    if (m[1] === '#') chapter = { id: m[3], title: m[2], intro: '', sections: [] }
    else chapter?.sections.push({ id: m[3], title: m[2], markdown: '' })
  }
  flush()
  if (!chapter) throw new Error('章の見出し（# 題 {#id}）がありません')
  return chapter
}

const files = import.meta.glob<string>('./content/*.md', { query: '?raw', import: 'default', eager: true })

export const CHAPTERS: ManualChapter[] = Object.keys(files).sort().map((k) => parseChapter(files[k]))

/** 開きたい id（章・節）がどの章にあるか */
export const chapterOf = (id: string) => CHAPTERS.find((c) => c.id === id || c.sections.some((s) => s.id === id))

const CALLOUTS: Record<string, string> = { TIP: 'ヒント', WARN: '注意', EXAMPLE: '例' }

const escape = (s: string) => s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!)

/** 本文は自分たちで書いた Markdown だけなので、変換した HTML をそのまま表示する */
/**
 * 太字。標準の Markdown は「**「保存」**を押す」のように、かっこと日本語が隣り合うと太字にしないので、
 * ** で囲まれた部分は必ず太字にする
 */
const STRONG: TokenizerAndRendererExtension = {
  name: 'jaStrong',
  level: 'inline',
  start: (src) => src.indexOf('**'),
  tokenizer(src) {
    const m = /^\*\*(?=\S)([^\n]*?\S)\*\*/.exec(src)
    return m ? { type: 'jaStrong', raw: m[0], tokens: this.lexer.inlineTokens(m[1]) } : undefined
  },
  renderer(token) {
    return `<strong>${this.parser.parseInline(token.tokens ?? [])}</strong>`
  },
}

export function toHtml(markdown: string, sizes: ImageSizes): string {
  const md = new Marked({
    extensions: [STRONG],
    gfm: true,
    renderer: {
      blockquote({ tokens }: Tokens.Blockquote) {
        const html = this.parser.parse(tokens)
        const m = /^<p>\[!([A-Z]+)\]\s*/.exec(html)
        if (!m || !CALLOUTS[m[1]]) return `<blockquote>${html}</blockquote>`
        return `<div class="callout ${m[1].toLowerCase()}"><strong class="callout-label">${CALLOUTS[m[1]]}</strong>${html.replace(m[0], '<p>')}</div>`
      },
      link({ href, tokens }: Tokens.Link) {
        const text = this.parser.parseInline(tokens)
        if (href.startsWith('#')) return `<a href="${escape(href)}"${href.startsWith('#term-') ? ' class="term-link"' : ''}>${text}</a>`
        // アプリの画面と外のサイトは、マニュアルを閉じずに別のタブで開く
        return `<a href="${escape(href)}" target="_blank" rel="noopener">${text}</a>`
      },
      image({ href, text }: Tokens.Image) {
        const size = sizes[href]
        const src = `/manual-images/${escape(href)}`
        const dim = size ? ` width="${size.width}" height="${size.height}"` : ''
        const phone = href.startsWith('m-') ? ' class="phone"' : ''
        return `<a class="shot" href="${src}" target="_blank" rel="noopener" title="押すと大きく見られます"><img src="${src}" alt="${escape(text)}"${dim}${phone} loading="lazy"></a>`
      },
      table(token: Tokens.Table) {
        const row = (cells: Tokens.TableCell[], tag: string) => `<tr>${cells.map((c) => `<${tag}>${this.parser.parseInline(c.tokens)}</${tag}>`).join('')}</tr>`
        return `<div class="table-wrap"><table><thead>${row(token.header, 'th')}</thead><tbody>${token.rows.map((r) => row(r, 'td')).join('')}</tbody></table></div>`
      },
    },
  })
  return md.parse(markdown, { async: false })
}

/** 検索用に、Markdown の記号を取った本文 */
export const plainText = (markdown: string) =>
  markdown
    .replace(/!\[[^\]]*\]\([^)]*\)/g, '')
    .replace(/\[([^\]!][^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[![A-Z]+\]/g, '')
    .replace(/[*|>#`]|^\s*[-\d]+[.]?\s/gm, ' ')
    .replace(/\s+/g, ' ')
    .trim()

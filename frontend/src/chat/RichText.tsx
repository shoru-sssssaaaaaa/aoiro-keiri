import { Fragment, useMemo, type ReactNode } from 'react'
import { Marked, type Token, type Tokens } from 'marked'
import { JA_STRONG } from '../manual/jaStrong'

const md = new Marked({ gfm: true, breaks: true, extensions: [JA_STRONG] })

function Link({ href, children }: { href: string; children: ReactNode }) {
  // マニュアルの中の場所（#id）と Web ページだけをリンクにする。どちらも作業中の画面を残して別のタブで開く
  const url = href.startsWith('#') ? `/manual${href}` : /^https?:\/\//.test(href) ? href : null
  return url ? <a href={url} target="_blank" rel="noopener noreferrer">{children}</a> : <>{children}</>
}

const all = (tokens: Token[] | undefined) => tokens?.map((t, i) => <Fragment key={i}>{render(t)}</Fragment>)

function render(token: Token): ReactNode {
  const t = token as Tokens.Generic
  switch (t.type) {
    case 'space': return null
    case 'br': return <br />
    case 'hr': return <hr />
    case 'paragraph': return <p>{all(t.tokens)}</p>
    case 'heading': return <h4>{all(t.tokens)}</h4>
    case 'strong':
    case 'jaStrong': return <strong>{all(t.tokens)}</strong>
    case 'em': return <em>{all(t.tokens)}</em>
    case 'del': return <del>{all(t.tokens)}</del>
    case 'codespan': return <code>{t.text}</code>
    case 'code': return <pre>{t.text}</pre>
    case 'blockquote': return <blockquote>{all(t.tokens)}</blockquote>
    case 'link': {
      // そのまま書かれた URL は、日本語の文や「）」まで URL に含まれてしまうので、英数字の部分で切る
      const bare = /^(https?:\/\/[!-~]+)([^!-~][\s\S]*)$/.exec(t.raw)
      if (bare) return <><Link href={bare[1]}>{bare[1]}</Link>{bare[2]}</>
      return <Link href={t.href}>{all(t.tokens)}</Link>
    }
    case 'list': {
      const items = (t as Tokens.List).items.map((item, i) => <li key={i}>{all(item.tokens)}</li>)
      return t.ordered ? <ol start={t.start || 1}>{items}</ol> : <ul>{items}</ul>
    }
    case 'table': {
      const { header, rows } = t as Tokens.Table
      return (
        <div className="table-wrap">
          <table>
            <thead><tr>{header.map((c, i) => <th key={i}>{all(c.tokens)}</th>)}</tr></thead>
            <tbody>{rows.map((r, i) => <tr key={i}>{r.map((c, j) => <td key={j}>{all(c.tokens)}</td>)}</tr>)}</tbody>
          </table>
        </div>
      )
    }
    case 'escape': return t.text
    // 入れ子の文字（リストの中など）は中身があれば中身を描く。HTML や画像は、書かれたとおりの文字で出す
    case 'text': return t.tokens ? all(t.tokens) : decode(t.text)
    default: return t.raw
  }
}

/** marked は文字の中の &amp; などをそのまま残すので、画面に出す文字に戻す */
const ENTITIES: Record<string, string> = { '&amp;': '&', '&lt;': '<', '&gt;': '>', '&quot;': '"', '&#39;': "'" }
const decode = (s: string) => s.replace(/&(?:amp|lt|gt|quot|#39);/g, (e) => ENTITIES[e])

/** AI の答え（Markdown）を表示する。AI の文は信用せず、HTML にはしないで部品に組み立てる */
export default function RichText({ text }: { text: string }) {
  const tokens = useMemo(() => md.lexer(text), [text])
  return <div className="rich">{all(tokens)}</div>
}

import { useEffect, useLayoutEffect, useMemo, useState } from 'react'
import Icon from '../components/Icon'
import ThemeToggle from '../components/ThemeToggle'
import { GLOSSARY, GLOSSARY_GROUPS, glossaryKeys } from '../help/glossary'
import { CHAPTERS, chapterOf, plainText, toHtml, type ManualChapter } from './manual'
import sizes from './images.json'
import './manual.css'

const GLOSSARY_ID = 'glossary'
const PAGES = [...CHAPTERS.map((c) => ({ id: c.id, title: c.title })), { id: GLOSSARY_ID, title: '用語集' }]

const readHash = () => {
  try {
    return decodeURIComponent(window.location.hash.slice(1))
  } catch {
    return ''
  }
}
const pageOf = (id: string) => (id === GLOSSARY_ID || id.startsWith('term-') ? GLOSSARY_ID : chapterOf(id)?.id ?? CHAPTERS[0].id)

/** 使い方マニュアル（/manual）。ログインしていなくても、別のタブで開ける */
export default function ManualPage() {
  const [hash, setHash] = useState(readHash)
  const [query, setQuery] = useState('')
  const [tocOpen, setTocOpen] = useState(false)
  const pageId = pageOf(hash)
  const index = PAGES.findIndex((p) => p.id === pageId)
  const chapter = CHAPTERS.find((c) => c.id === pageId)

  useEffect(() => {
    const onHash = () => { setHash(readHash()); setQuery(''); setTocOpen(false) }
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])

  useEffect(() => {
    document.title = `${PAGES[index].title} | 使い方マニュアル | 青色経理`
  }, [index])

  // 章を描いたあとで、開きたい節・用語まで移動する
  useLayoutEffect(() => {
    const target = hash && hash !== pageId ? document.getElementById(hash) : null
    if (target) target.scrollIntoView({ block: 'start' })
    else window.scrollTo(0, 0)
  }, [hash, pageId])

  const q = query.trim().toLowerCase()

  return (
    <div className="manual">
      <header className="manual-head">
        <a className="manual-brand" href="#start">
          <span className="brand-mark small">青</span>
          <span>青色経理 <span className="manual-brand-sub">使い方マニュアル</span></span>
        </a>
        <ThemeToggle />
      </header>

      <div className="manual-body">
        <aside className={`manual-side ${tocOpen ? 'open' : ''}`}>
          <input type="search" value={query} placeholder="さがす（例: 家賃）" aria-label="マニュアルの中をさがす" onChange={(e) => setQuery(e.target.value)} />
          <button type="button" className="secondary manual-toc-toggle" aria-expanded={tocOpen} onClick={() => setTocOpen((v) => !v)}>
            <Icon name={tocOpen ? 'close' : 'menu'} size={18} />もくじ
          </button>
          <nav aria-label="もくじ">
            <ol className="manual-toc">
              {PAGES.map((p, i) => (
                <li key={p.id}>
                  <a href={`#${p.id}`} className={p.id === pageId && !q ? 'active' : ''} aria-current={p.id === pageId ? 'page' : undefined}>
                    <span className="no">{i + 1}</span>{p.title}
                  </a>
                  {p.id === pageId && chapter && chapter.sections.length > 0 && (
                    <ul>{chapter.sections.map((s) => <li key={s.id}><a href={`#${s.id}`} className={s.id === hash ? 'current' : ''}>{s.title}</a></li>)}</ul>
                  )}
                </li>
              ))}
            </ol>
          </nav>
        </aside>

        <main className="manual-main">
          {q ? <SearchResults query={q} onOpen={() => setQuery('')} /> : (
            <>
              {chapter ? <Chapter chapter={chapter} no={index + 1} /> : <Glossary no={index + 1} />}
              <nav className="manual-pager" aria-label="前後の章">
                {index > 0 && <a className="button secondary" href={`#${PAGES[index - 1].id}`}>← {PAGES[index - 1].title}</a>}
                {index < PAGES.length - 1 && <a className="button" href={`#${PAGES[index + 1].id}`}>次へ: {PAGES[index + 1].title} →</a>}
              </nav>
            </>
          )}
        </main>
      </div>
    </div>
  )
}

function Chapter({ chapter, no }: { chapter: ManualChapter; no: number }) {
  const html = useMemo(() => ({
    intro: toHtml(chapter.intro, sizes),
    sections: chapter.sections.map((s) => toHtml(s.markdown, sizes)),
  }), [chapter])
  return (
    <article>
      <h1 id={chapter.id}><span className="chapter-no">{no}</span>{chapter.title}</h1>
      <div className="prose" dangerouslySetInnerHTML={{ __html: html.intro }} />
      {chapter.sections.map((s, i) => (
        <section key={s.id} className="card">
          <h2 id={s.id}>{s.title}</h2>
          <div className="prose" dangerouslySetInnerHTML={{ __html: html.sections[i] }} />
        </section>
      ))}
    </article>
  )
}

function Glossary({ no }: { no: number }) {
  const keys = useMemo(() => glossaryKeys(), [])
  return (
    <article>
      <h1 id={GLOSSARY_ID}><span className="chapter-no">{no}</span>用語集</h1>
      <div className="prose"><p>経理と申告の言葉を、できるだけやさしく説明します。全部覚える必要はありません。分からない言葉が出てきたときに見てください。</p></div>
      {GLOSSARY_GROUPS.map((g) => (
        <section key={g} className="card">
          <h2>{g}</h2>
          <dl className="glossary">
            {keys.filter((k) => GLOSSARY[k].group === g).map((k) => (
              <div key={k} id={`term-${k}`}>
                <dt>{k}<small>{GLOSSARY[k].reading}</small></dt>
                <dd><p>{GLOSSARY[k].short}</p>{GLOSSARY[k].more && <p>{GLOSSARY[k].more}</p>}</dd>
              </div>
            ))}
          </dl>
        </section>
      ))}
    </article>
  )
}

interface Hit { id: string; title: string; where: string; text: string }

const INDEX: Hit[] = [
  ...CHAPTERS.flatMap((c) => [
    { id: c.id, title: c.title, where: '', text: plainText(c.intro) },
    ...c.sections.map((s) => ({ id: s.id, title: s.title, where: c.title, text: plainText(s.markdown) })),
  ]),
  ...glossaryKeys().map((k) => ({ id: `term-${k}`, title: k, where: '用語集', text: `${GLOSSARY[k].reading} ${GLOSSARY[k].short} ${GLOSSARY[k].more ?? ''}` })),
]

function SearchResults({ query, onOpen }: { query: string; onOpen: () => void }) {
  const words = query.split(/\s+/)
  const hits = INDEX.filter((h) => words.every((w) => `${h.title} ${h.text}`.toLowerCase().includes(w)))
    .sort((a, b) => Number(b.title.toLowerCase().includes(words[0])) - Number(a.title.toLowerCase().includes(words[0])))
  const excerpt = (text: string) => {
    const at = Math.max(0, text.toLowerCase().indexOf(words[0]) - 30)
    return `${at > 0 ? '…' : ''}${text.slice(at, at + 110)}${text.length > at + 110 ? '…' : ''}`
  }
  return (
    <section className="card">
      <h2>「{query}」の検索結果（{hits.length}件）</h2>
      {hits.length === 0 && <p className="hint">見つかりませんでした。短い言葉や、別の言い方でさがしてみてください。</p>}
      <div className="manual-hits">
        {hits.map((h) => (
          // 今と同じ場所を選んだときは hashchange が起きないので、検索もここで閉じる
          <a key={h.id} href={`#${encodeURIComponent(h.id)}`} onClick={onOpen}>
            <strong>{h.title}</strong>{h.where && <small>{h.where}</small>}
            <span>{excerpt(h.text)}</span>
          </a>
        ))}
      </div>
    </section>
  )
}

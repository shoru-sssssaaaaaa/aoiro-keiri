import { useEffect, useLayoutEffect, useMemo, useState, type MouseEvent } from 'react'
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
/** 今の行き先。y は「戻る」「進む」や再読み込みで帰ってきたときの、前に見ていた位置（新しく開いたときはない） */
const readPlace = () => {
  const y: unknown = window.history.state?.y
  return { hash: readHash(), y: typeof y === 'number' ? y : null }
}
const savePosition = () => window.history.replaceState({ y: window.scrollY }, '')
const pageOf = (id: string) => (id === GLOSSARY_ID || id.startsWith('term-') ? GLOSSARY_ID : chapterOf(id)?.id ?? CHAPTERS[0].id)

/** 使い方マニュアル（/manual）。ログインしていなくても、別のタブで開ける */
export default function ManualPage() {
  const [place, setPlace] = useState(readPlace)
  const { hash } = place
  const [query, setQuery] = useState('')
  const [tocOpen, setTocOpen] = useState(false)
  const pageId = pageOf(hash)
  const index = PAGES.findIndex((p) => p.id === pageId)
  const chapter = CHAPTERS.find((c) => c.id === pageId)

  const q = query.trim().toLowerCase()
  const searching = q !== ''

  const go = () => { setPlace(readPlace()); setQuery(''); setTocOpen(false) }

  useEffect(() => {
    window.history.scrollRestoration = 'manual'
    window.addEventListener('hashchange', go)
    return () => window.removeEventListener('hashchange', go)
  }, [])

  // 「戻る」で読んでいた位置に戻れるよう、スクロールが止まるたびに履歴に位置を残す（検索結果の位置は残さない）
  useEffect(() => {
    if (searching) return
    let timer: number | undefined
    const cancel = () => window.clearTimeout(timer)
    const onScroll = () => { cancel(); timer = window.setTimeout(savePosition, 150) }
    window.addEventListener('scroll', onScroll, { passive: true })
    window.addEventListener('popstate', cancel)
    return () => {
      cancel()
      window.removeEventListener('scroll', onScroll)
      window.removeEventListener('popstate', cancel)
    }
  }, [searching])

  const onLinkClick = (e: MouseEvent) => {
    const href = (e.target as Element).closest('a')?.getAttribute('href')
    if (!href?.startsWith('#') || e.ctrlKey || e.metaKey || e.shiftKey) return
    if (!searching) savePosition()
    // 今と同じ場所へのリンクでは hashchange が起きないので、ここで検索ともくじを閉じて移動する
    if (decodeURIComponent(href.slice(1)) === readHash()) {
      e.preventDefault()
      setPlace({ hash: readHash(), y: null })
      setQuery('')
      setTocOpen(false)
    }
  }

  useEffect(() => {
    document.title = `${PAGES[index].title} | 使い方マニュアル | 青色経理`
  }, [index])

  // 章を描いたあとで、開きたい節・用語（「戻る」のときは前に見ていた位置）まで移動する
  useLayoutEffect(() => {
    const target = hash !== pageId ? document.getElementById(hash) : null
    if (place.y !== null) window.scrollTo(0, place.y)
    else if (target) target.scrollIntoView({ block: 'start' })
    else window.scrollTo(0, 0)
  }, [place, hash, pageId])

  return (
    <div className="manual" onClick={onLinkClick}>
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
          {q ? <SearchResults query={q} /> : (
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

function SearchResults({ query }: { query: string }) {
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
          <a key={h.id} href={`#${encodeURIComponent(h.id)}`}>
            <strong>{h.title}</strong>{h.where && <small>{h.where}</small>}
            <span>{excerpt(h.text)}</span>
          </a>
        ))}
      </div>
    </section>
  )
}

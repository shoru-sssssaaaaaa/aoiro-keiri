/// <reference types="node" />
import { existsSync, readdirSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { GLOSSARY } from '../help/glossary'
import sizes from './images.json'
import { CHAPTERS, chapterOf, parseChapter, plainText, toHtml } from './manual'

const IMAGES = 'public/manual-images'
const texts = CHAPTERS.flatMap((c) => [{ id: c.id, markdown: c.intro }, ...c.sections])
const sectionIds = CHAPTERS.flatMap((c) => [c.id, ...c.sections.map((s) => s.id)])
const images = texts.flatMap((t) => [...t.markdown.matchAll(/!\[([^\]]*)\]\(([^)]+)\)/g)].map((m) => ({ at: t.id, alt: m[1], file: m[2] })))

describe('使い方マニュアルの本文', () => {
  it('章と節の id が重ならない', () => {
    expect(sectionIds.filter((id, i) => sectionIds.indexOf(id) !== i)).toEqual([])
    expect(sectionIds).not.toContain('glossary')
    expect(sectionIds.filter((id) => id.startsWith('term-'))).toEqual([])
  })

  it('ページの中のリンクは、すべて行き先がある', () => {
    const targets = new Set([...sectionIds, 'glossary', ...Object.keys(GLOSSARY).map((t) => `term-${t}`)])
    const broken = texts.flatMap((t) => [...t.markdown.matchAll(/\]\(#([^)]+)\)/g)].filter((m) => !targets.has(m[1])).map((m) => `${t.id} → #${m[1]}`))
    expect(broken).toEqual([])
  })

  it('画像はすべてあり、内容の分かる代替テキストが付いている', () => {
    expect(images.length).toBeGreaterThan(30)
    expect(images.filter((i) => !existsSync(`${IMAGES}/${i.file}`)).map((i) => i.file)).toEqual([])
    expect(images.filter((i) => !(i.file in sizes)).map((i) => i.file)).toEqual([])
    expect(images.filter((i) => i.alt.length < 10).map((i) => i.file)).toEqual([])
  })

  it('使っていない画像を置いたままにしない', () => {
    const used = new Set(images.map((i) => i.file))
    expect(readdirSync(IMAGES).filter((f) => !used.has(f))).toEqual([])
    expect(Object.keys(sizes).filter((f) => !used.has(f))).toEqual([])
  })
})

describe('マニュアルの読み取り', () => {
  it('章・前書き・節に分ける', () => {
    const c = parseChapter('# 題 {#top}\n\n前書き\n\n## 節 {#one}\n\n本文\n')
    expect(c).toEqual({ id: 'top', title: '題', intro: '前書き', sections: [{ id: 'one', title: '節', markdown: '本文' }] })
  })

  it('id のない見出しはエラーにする', () => {
    expect(() => parseChapter('# 題 {#top}\n\n## 節\n')).toThrow('見出しに {#id} がありません')
    expect(() => parseChapter('本文だけ')).toThrow('章の見出し')
  })

  it('節の id から章を引ける', () => {
    expect(chapterOf('invoice-create')?.id).toBe('income')
    expect(chapterOf('ない')).toBeUndefined()
  })

  it('囲み・画像・外部リンクを HTML にする', () => {
    const html = toHtml('> [!WARN]\n> 注意です\n\n![説明の文](a.webp)\n\n[外](https://example.com/)', { 'a.webp': { width: 10, height: 20 } })
    expect(html).toContain('warn')
    expect(html).not.toContain('[!WARN]')
    expect(html).toContain('src="/manual-images/a.webp" alt="説明の文" width="10" height="20"')
    expect(html).toContain('href="https://example.com/" target="_blank" rel="noopener"')
  })

  it('かっこと日本語が隣り合っていても太字にする', () => {
    expect(toHtml('メニューの**「請求書」**を開く。**[用語](#term-仕訳)**は', {})).toMatch(/<strong>「請求書」<\/strong>を開く。<strong><a [^>]+>用語<\/a><\/strong>は/)
    expect(texts.filter((t) => toHtml(t.markdown, sizes).includes('**')).map((t) => t.id)).toEqual([])
  })

  it('検索用の本文から記号を取る', () => {
    expect(plainText('> [!TIP]\n> **太字**と[仕訳](#term-仕訳)\n\n![図](a.webp)')).toBe('太字 と仕訳')
  })
})

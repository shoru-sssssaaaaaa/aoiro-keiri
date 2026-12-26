import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import RichText from './RichText'
import { readEvents, toMessages, type ChatEvent, type Turn } from './stream'

const html = (text: string) => renderToStaticMarkup(<RichText text={text} />)

describe('答えの表示', () => {
  it('太字・手順・マニュアルへのリンクを出す', () => {
    const out = html('**「請求書」**を開きます。\n\n1. [作る](#invoice-create)\n2. 保存')
    expect(out).toContain('<strong>「請求書」</strong>を開きます。')
    expect(out).toContain('<ol start="1"><li><a href="/manual#invoice-create" target="_blank"')
  })

  it('HTML・画像・あやしいリンクは動かさない', () => {
    const out = html('<img src=x onerror=alert(1)> [押す](javascript:alert(1)) ![x](https://e.example/a.png)')
    expect(out).not.toMatch(/<img|<a /)
    expect(html('<script>alert(1)</script>')).not.toContain('<script')
  })

  it('そのまま書かれた URL に、続きの文を含めない', () => {
    expect(html('国税庁（https://www.nta.go.jp/）を見てください。')).toBe(
      '<div class="rich"><p>国税庁（<a href="https://www.nta.go.jp/" target="_blank" rel="noopener noreferrer">https://www.nta.go.jp/</a>）を見てください。</p></div>',
    )
  })

  it('出典の番号と記号を正しく出す', () => {
    expect(html('A&B は 1 < 2[※1](<https://e.example/a?x=1&y=(2)>)')).toBe(
      '<div class="rich"><p>A&amp;B は 1 &lt; 2<a href="https://e.example/a?x=1&amp;y=(2)" target="_blank" rel="noopener noreferrer">※1</a></p></div>',
    )
  })
})

describe('途中経過の読み取り', () => {
  it('行や文字の途中で区切られて届いても読める', async () => {
    const bytes = new TextEncoder().encode('{"type":"delta","text":"請求"}\n{"type":"ping"}\n{"type":"done","text":"答え","manual":[],"web":[]}\n')
    const body = new ReadableStream<Uint8Array>({
      start(c) {
        for (let i = 0; i < bytes.length; i += 5) c.enqueue(bytes.slice(i, i + 5))
        c.close()
      },
    })
    const events: ChatEvent[] = []
    for await (const e of readEvents(body)) events.push(e)
    expect(events.map((e) => e.type)).toEqual(['delta', 'ping', 'done'])
    expect(events[0]).toEqual({ type: 'delta', text: '請求' })
  })

  it('失敗した質問は送らず、出典の番号は外す', () => {
    const turn = (t: Partial<Turn>): Turn => ({ id: 1, question: 'q', partial: '', status: '', ...t })
    const turns = [turn({ answer: { text: '答え[※1](<https://a.example/>)。', manual: [], web: [] } }), turn({ error: 'x' })]
    expect(toMessages(turns, '次').map((m) => m.text)).toEqual(['q', '答え。', '次'])
  })
})

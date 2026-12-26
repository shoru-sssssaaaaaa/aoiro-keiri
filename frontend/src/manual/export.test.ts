import { expect, it } from 'vitest'
import { GLOSSARY, glossaryKeys } from '../help/glossary'
import { CHAPTERS } from './manual'

/** AI には画像を見せられないので、画面写真は代替テキストにする */
const forAi = (markdown: string) => markdown.replace(/!\[([^\]]*)\]\([^)]*\)/g, '（画面の写真: $1）').replace(/^> \[!([A-Z]+)\]$/gm, '> $1:')

/**
 * 「AIに質問」がバックエンドで読むマニュアル（backend/src/main/resources/manual.json）を、ここの本文と用語集から作る。
 * マニュアルか用語集を直したら npm run manual:export で作り直す。
 */
it('AIが読む manual.json が、マニュアルと用語集の本文と同じ', async () => {
  const chapters = [
    ...CHAPTERS.map((c) => ({
      id: c.id,
      title: c.title,
      text: forAi(c.intro),
      sections: c.sections.map((s) => ({ id: s.id, title: s.title, text: forAi(s.markdown) })),
    })),
    {
      id: 'glossary',
      title: '用語集',
      text: '',
      sections: glossaryKeys().map((k) => ({ id: `term-${k}`, title: k, text: [GLOSSARY[k].short, GLOSSARY[k].more].filter(Boolean).join('\n') })),
    },
  ]
  await expect(`${JSON.stringify(chapters, null, 1)}\n`, 'npm run manual:export で作り直してください').toMatchFileSnapshot('../../../backend/src/main/resources/manual.json')
})

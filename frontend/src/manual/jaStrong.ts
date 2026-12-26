import type { TokenizerAndRendererExtension } from 'marked'

/**
 * 太字。標準の Markdown は「**「保存」**を押す」のように、かっこと日本語が隣り合うと太字にしないので、
 * ** で囲まれた部分は必ず太字にする
 */
export const JA_STRONG: TokenizerAndRendererExtension = {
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

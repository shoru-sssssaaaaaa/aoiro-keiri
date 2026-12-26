export interface ManualRef { id: string; title: string; chapter: string | null }
export interface WebRef { url: string; title: string }
export interface Answer { text: string; manual: ManualRef[]; web: WebRef[] }

export type ChatEvent =
  | { type: 'status'; text: string }
  | { type: 'delta'; text: string }
  | { type: 'clear' }
  | ({ type: 'done' } & Answer)
  | { type: 'error'; message: string }
  | { type: 'ping' }

/** 1行に1つの JSON で届く途中経過を、届いた順に読む。行や文字の途中で区切られて届いてもよい */
export async function* readEvents(body: ReadableStream<Uint8Array>): AsyncGenerator<ChatEvent> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let rest = ''
  try {
    for (;;) {
      const { done, value } = await reader.read()
      rest += done ? decoder.decode() : decoder.decode(value, { stream: true })
      const lines = rest.split('\n')
      rest = done ? '' : lines.pop()!
      for (const line of lines) if (line.trim()) yield JSON.parse(line) as ChatEvent
      if (done) return
    }
  } finally {
    reader.cancel().catch(() => undefined)
  }
}

export interface Turn {
  id: number
  question: string
  /** 届いている途中の答え */
  partial: string
  status: string
  answer?: Answer
  error?: string
}

/** 答えまで終わったやりとりだけを、次の質問と一緒に送る。出典の番号（※1 など）は AI には要らないので外す */
export const toMessages = (turns: Turn[], question: string) => [
  ...turns.flatMap((t) => (t.answer ? [
    { role: 'user' as const, text: t.question },
    { role: 'assistant' as const, text: t.answer.text.replace(/\[※\d+\]\(<[^>]*>\)/g, '') },
  ] : [])),
  { role: 'user' as const, text: question },
]

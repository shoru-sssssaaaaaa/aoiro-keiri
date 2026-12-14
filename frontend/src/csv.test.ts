import { describe, expect, it } from 'vitest'
import { importKeys, normalizeDate, parseAmount, parseCsv } from './csv'

describe('parseCsv', () => {
  it('クォート・カンマ・改行入りのセルを読む', () => {
    expect(parseCsv('日付,摘要,金額\r\n2026/1/5,"A社, 振込",1000\n2026/1/6,"改行\nあり","1,200"\n')).toEqual([
      ['日付', '摘要', '金額'],
      ['2026/1/5', 'A社, 振込', '1000'],
      ['2026/1/6', '改行\nあり', '1,200'],
    ])
  })
  it('BOM と空行を無視する', () => {
    expect(parseCsv('﻿a,b\n\n,\nc,d')).toEqual([['a', 'b'], ['c', 'd']])
  })
  it('セル途中の " は文字として扱う', () => {
    expect(parseCsv('a"b,c\nd,e')).toEqual([['a"b', 'c'], ['d', 'e']])
  })
  it('"" はダブルクォート1つ', () => {
    expect(parseCsv('"say ""hi"""')).toEqual([['say "hi"']])
  })
})

describe('normalizeDate', () => {
  it.each([
    ['2026/1/5', '2026-01-05'],
    ['2026-01-05', '2026-01-05'],
    ['2026年1月5日', '2026-01-05'],
    ['20260105', '2026-01-05'],
    ['R8.1.5', '2026-01-05'],
  ])('%s → %s', (input, expected) => expect(normalizeDate(input)).toBe(expected))
  it('時刻が続く日付は読む', () => expect(normalizeDate('2026/1/5 12:34')).toBe('2026-01-05'))
  it('存在しない日付・桁あふれは null', () => {
    expect(normalizeDate('2026/1/123')).toBeNull()
    expect(normalizeDate('2026/2/30')).toBeNull()
    expect(normalizeDate('abc')).toBeNull()
  })
})

describe('parseAmount', () => {
  it.each([
    ['1,234', 1234],
    ['¥1,234', 1234],
    ['1234円', 1234],
    ['-1,234', -1234],
    ['(500)', -500],
    ['▲500', -500],
    ['１，２３４', 1234],
    ['－500', -500],
    ['−500', -500],
    ['￥3,000', 3000],
  ])('%s → %d', (input, expected) => expect(parseAmount(input)).toBe(expected))
  it('空欄・小数・文字は null', () => {
    expect(parseAmount('')).toBeNull()
    expect(parseAmount('12.5')).toBeNull()
    expect(parseAmount('abc')).toBeNull()
  })
})

describe('importKeys', () => {
  it('同じ内容の明細は連番で区別する', () => {
    const rows = [
      { date: '2026-01-05', amount: -500, description: 'コンビニ' },
      { date: '2026-01-05', amount: -500, description: 'コンビニ' },
      { date: '2026-01-06', amount: -500, description: 'コンビニ' },
    ]
    expect(importKeys(2, rows)).toEqual([
      '2|2026-01-05|-500|コンビニ|1',
      '2|2026-01-05|-500|コンビニ|2',
      '2|2026-01-06|-500|コンビニ|1',
    ])
  })
})

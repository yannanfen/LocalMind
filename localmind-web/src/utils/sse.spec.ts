import { describe, expect, it } from 'vitest'

import { parseSseChunk, SseParser } from '@/utils/sse'

/**
 * `utils/sse` 的分帧用例（T-LM-WE-16）。
 *
 * 这里只覆盖「字节流 → {event, data}」这一层，不涉及 `api/ai` 的业务归一化；
 * 用例名里的“半包”指一个事件块被网络切分到两次 `push()` 中。
 */
describe('parseSseChunk', () => {
  it('解析单个完整事件块', () => {
    const messages = parseSseChunk('event: delta\ndata: {"type":"delta","content":"你"}\n\n')

    expect(messages).toEqual([{ event: 'delta', data: '{"type":"delta","content":"你"}' }])
  })

  it('一次文本包含多个事件时按出现顺序返回', () => {
    const messages = parseSseChunk('data: first\n\ndata: second\n\n')

    expect(messages).toEqual([
      { event: '', data: 'first' },
      { event: '', data: 'second' }
    ])
  })

  it('把 \\r\\n 归一化成 \\n', () => {
    const messages = parseSseChunk('event: done\r\ndata: {"type":"done"}\r\n\r\n')

    expect(messages).toEqual([{ event: 'done', data: '{"type":"done"}' }])
  })

  it('多行 data 用换行合并', () => {
    const messages = parseSseChunk('data: {"a":1,\ndata: "b":2}\n\n')

    expect(messages).toEqual([{ event: '', data: '{"a":1,\n"b":2}' }])
  })

  it('忽略 : 开头的心跳注释块', () => {
    expect(parseSseChunk(': ping\n\n')).toEqual([])
  })

  it('注释行不会污染同块内的 data', () => {
    const messages = parseSseChunk(': ping\nevent: delta\ndata: hello\n\n')

    expect(messages).toEqual([{ event: 'delta', data: 'hello' }])
  })

  it('没有 data 行的块不产生事件', () => {
    expect(parseSseChunk('event: delta\n\n')).toEqual([])
  })

  it('data 值只去掉一个前导空格', () => {
    const messages = parseSseChunk('data:  two spaces\n\n')

    expect(messages).toEqual([{ event: '', data: ' two spaces' }])
  })

  it('event 值会去掉首尾空白', () => {
    const messages = parseSseChunk('event:  delta  \ndata: x\n\n')

    expect(messages).toEqual([{ event: 'delta', data: 'x' }])
  })

  it('丢弃没有空行收尾的半个事件', () => {
    expect(parseSseChunk('event: delta\ndata: {"type":"del')).toEqual([])
  })
})

describe('SseParser', () => {
  it('半包续传：事件被切成两次 push 也能解析', () => {
    const parser = new SseParser()

    expect(parser.push('event: delta\ndata: {"type":"del')).toEqual([])
    expect(parser.pending).toBe('event: delta\ndata: {"type":"del')

    const messages = parser.push('ta"}\n\n')

    expect(messages).toEqual([{ event: 'delta', data: '{"type":"delta"}' }])
    expect(parser.pending).toBe('')
  })

  it('半包续传：事件分隔符 \\r\\n 被切在两次 push 之间', () => {
    const parser = new SseParser()

    expect(parser.push('data: a\r')).toEqual([])
    expect(parser.push('\n\r\n')).toEqual([{ event: '', data: 'a' }])
  })

  it('一次 push 里可以同时输出多个事件并保留尾部残段', () => {
    const parser = new SseParser()

    const messages = parser.push('data: one\n\ndata: two\n\ndata: thr')

    expect(messages).toEqual([
      { event: '', data: 'one' },
      { event: '', data: 'two' }
    ])
    expect(parser.pending).toBe('data: thr')
  })

  it('flush 输出服务端关闭前未以空行收尾的最后一个事件', () => {
    const parser = new SseParser()
    parser.push('event: done\ndata: {"type":"done"}')

    expect(parser.flush()).toEqual([{ event: 'done', data: '{"type":"done"}' }])
    expect(parser.pending).toBe('')
  })

  it('flush 在缓冲区为空或只有注释时返回空数组', () => {
    const parser = new SseParser()

    expect(parser.flush()).toEqual([])
    parser.push(': ping')
    expect(parser.flush()).toEqual([])
    expect(parser.pending).toBe('')
  })

  it('reset 丢弃未完成的残段', () => {
    const parser = new SseParser()
    parser.push('data: partial')

    parser.reset()

    expect(parser.pending).toBe('')
    expect(parser.flush()).toEqual([])
  })
})

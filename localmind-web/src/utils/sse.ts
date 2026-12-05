/**
 * SSE（`text/event-stream`）分帧解析（T-LM-WE-16）。
 *
 * <p>只负责「字节流 → 事件块 → `{event, data}`」这一层：不关心 `data` 是 JSON 还是纯文本，
 * 也不做业务字段归一化。调用方（如 `@/api/ai`）拿到 `data` 后再自行解析。
 *
 * <p>行为与抽取前 `api/ai.ts` 中的内联实现保持一致：
 * - 事件块分隔符固定为 `\n\n`，`\r\n` 先归一化成 `\n`；
 * - 多行 `data:` 按规范用 `\n` 合并；
 * - 冒号开头的行是注释（心跳 `:ping`），直接忽略；
 * - 没有 `data:` 的块（纯注释、纯 `event:`）不产生事件；
 * - `event:` 的值会 trim，`data:` 的值只去掉一个前导空格。
 */

/** 一个完整的 SSE 事件块。 */
export interface SseMessage {
  /** `event:` 字段；缺省为空字符串，由调用方决定默认事件类型。 */
  event: string
  /** 多行 `data:` 用 `\n` 合并后的内容。 */
  data: string
}

const BLOCK_SEPARATOR = '\n\n'

/**
 * 解析一个不含结尾空行的事件块。
 *
 * @param block 事件块原文（块内可以包含多行 `data:`）
 * @returns 事件；没有 `data:` 行时返回 `null`
 */
function parseBlock(block: string): SseMessage | null {
  const lines = block.split('\n')
  let eventName = ''
  const dataLines: string[] = []
  for (const line of lines) {
    if (line === '' || line.startsWith(':')) {
      continue
    }
    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    let value = colon === -1 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      eventName = value.trim()
    } else if (field === 'data') {
      dataLines.push(value)
    }
  }
  if (dataLines.length === 0) {
    return null
  }
  return { event: eventName, data: dataLines.join('\n') }
}

/**
 * 有状态的 SSE 分帧器：网络分块可能把一个事件切成两半，故用 {@link push} 累积。
 *
 * ```ts
 * const parser = new SseParser()
 * for (const chunk of chunks) {
 *   for (const message of parser.push(chunk)) handle(message)
 * }
 * for (const message of parser.flush()) handle(message)
 * ```
 */
export class SseParser {
  /** 尚未构成完整事件块的残留文本。 */
  private buffer = ''

  /**
   * 追加一段解码后的文本，返回其中已经完整的事件。
   *
   * @param chunk 本次读到的文本，可以只包含半个事件
   * @returns 已由空行结束的完整事件，按出现顺序排列
   */
  push(chunk: string): SseMessage[] {
    this.buffer += chunk
    this.buffer = this.buffer.replace(/\r\n/g, '\n')
    const messages: SseMessage[] = []
    let boundary = this.buffer.indexOf(BLOCK_SEPARATOR)
    while (boundary !== -1) {
      const block = this.buffer.slice(0, boundary)
      this.buffer = this.buffer.slice(boundary + BLOCK_SEPARATOR.length)
      const message = parseBlock(block)
      if (message) {
        messages.push(message)
      }
      boundary = this.buffer.indexOf(BLOCK_SEPARATOR)
    }
    return messages
  }

  /**
   * 流结束时调用：把缓冲区里最后一个未以空行收尾的事件也解析出来
   * （服务端正常关闭连接时常见）。
   */
  flush(): SseMessage[] {
    const message = parseBlock(this.buffer)
    this.buffer = ''
    return message ? [message] : []
  }

  /** 丢弃未完成的残留文本，用于中断/重连换流。 */
  reset(): void {
    this.buffer = ''
  }

  /** 当前尚未构成完整事件的残留文本，便于调试与断言。 */
  get pending(): string {
    return this.buffer
  }
}

/**
 * 解析一个已经完整的字块。
 *
 * <p>只返回由空行结束的事件；末尾未结束的片段会被丢弃。需要跨块续传时请直接用
 * {@link SseParser} 并在结束时调用 {@link SseParser#flush}。
 *
 * @param chunk 例如 `"event: delta\ndata: {\"type\":\"delta\"}\n\n"`
 */
export function parseSseChunk(chunk: string): SseMessage[] {
  return new SseParser().push(chunk)
}

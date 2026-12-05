import { describe, expect, it } from 'vitest'

import { formatDateTime, formatMoney } from '@/utils/format'

/**
 * 展示层格式化用例（T-LM-WE-16）。
 *
 * 这两个函数被订单、券、聊天多个页面复用，改实现时最容易踩的边界都在这里兜住：
 * 空值、非法输入、浮点四舍五入、后端 `LocalDateTime` 的 `T` 分隔符。
 */
describe('formatMoney', () => {
  it('数字按两位小数输出', () => {
    expect(formatMoney(12.5)).toBe('¥12.50')
  })

  it('字符串金额同样两位小数', () => {
    expect(formatMoney('47')).toBe('¥47.00')
  })

  it('两位以上小数四舍五入', () => {
    expect(formatMoney('9.999')).toBe('¥10.00')
    expect(formatMoney(12.345)).toBe('¥12.35')
  })

  it('0 输出 ¥0.00', () => {
    expect(formatMoney(0)).toBe('¥0.00')
  })

  it('null / undefined / 空串按 0 处理', () => {
    expect(formatMoney(null)).toBe('¥0.00')
    expect(formatMoney(undefined)).toBe('¥0.00')
    expect(formatMoney('')).toBe('¥0.00')
  })

  it('非法输入兜底为 ¥0.00，不抛异常', () => {
    expect(formatMoney('abc')).toBe('¥0.00')
    expect(formatMoney(Number.NaN)).toBe('¥0.00')
    expect(formatMoney(Number.POSITIVE_INFINITY)).toBe('¥0.00')
  })

  it('负数保留负号', () => {
    expect(formatMoney(-3)).toBe('¥-3.00')
  })

  it('大额金额不加千分位', () => {
    expect(formatMoney(1234567.891)).toBe('¥1234567.89')
  })
})

describe('formatDateTime', () => {
  it('后端 LocalDateTime 的 T 分隔符替换成空格并截到分钟', () => {
    expect(formatDateTime('2026-12-05T23:39:51')).toBe('2026-12-05 23:39')
  })

  it('带时区偏移的字符串同样截断', () => {
    expect(formatDateTime('2026-12-05T23:39:51+08:00')).toBe('2026-12-05 23:39')
  })

  it('已经是空格分隔的时间原样截断', () => {
    expect(formatDateTime('2026-12-05 23:39:51')).toBe('2026-12-05 23:39')
  })

  it('只有日期时原样返回', () => {
    expect(formatDateTime('2026-12-05')).toBe('2026-12-05')
  })

  it('null / undefined / 空串返回占位符', () => {
    expect(formatDateTime(null)).toBe('-')
    expect(formatDateTime(undefined)).toBe('-')
    expect(formatDateTime('')).toBe('-')
  })
})

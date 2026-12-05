/** 金额格式化：后端 BigDecimal 可能是 number 或数字字符串。 */
export function formatMoney(value: number | string | null | undefined): string {
  const amount = Number(value ?? 0)
  if (!Number.isFinite(amount)) {
    return '¥0.00'
  }
  return `¥${amount.toFixed(2)}`
}

/** 把后端 LocalDateTime（ISO）格式化为 `yyyy-MM-dd HH:mm`。 */
export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return '-'
  }
  return value.replace('T', ' ').slice(0, 16)
}

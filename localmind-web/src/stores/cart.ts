import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

export interface CartItem {
  productId: string
  shopId: string
  shopName: string
  name: string
  price: number
  stock: number
  quantity: number
}

export type CartItemInput = Omit<CartItem, 'quantity'> & {
  quantity?: number
}

const CART_KEY = 'localmind.cart'

function readCart(): CartItem[] {
  try {
    const raw = localStorage.getItem(CART_KEY)
    if (!raw) {
      return []
    }
    const parsed: unknown = JSON.parse(raw)
    if (!Array.isArray(parsed)) {
      return []
    }
    return parsed
      .filter((entry): entry is CartItem => {
        if (typeof entry !== 'object' || entry === null || Array.isArray(entry)) {
          return false
        }
        const item = entry as Record<string, unknown>
        return (
          typeof item.productId === 'string' &&
          typeof item.shopId === 'string' &&
          typeof item.name === 'string' &&
          typeof item.price === 'number' &&
          Number.isFinite(item.price) &&
          typeof item.quantity === 'number' &&
          Number.isFinite(item.quantity)
        )
      })
      .map((item) => ({
        ...item,
        shopName: typeof item.shopName === 'string' ? item.shopName : '',
        stock: typeof item.stock === 'number' && item.stock > 0 ? item.stock : 999,
        quantity: Math.max(1, Math.floor(item.quantity))
      }))
  } catch {
    return []
  }
}

export const useCartStore = defineStore('cart', () => {
  const items = ref<CartItem[]>(readCart())

  const totalQuantity = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
  const totalAmount = computed(() =>
    items.value.reduce((sum, item) => sum + item.price * item.quantity, 0)
  )
  const isEmpty = computed(() => items.value.length === 0)
  const shopId = computed(() => items.value[0]?.shopId ?? '')
  const shopName = computed(() => items.value[0]?.shopName ?? '')

  function persist(): void {
    try {
      localStorage.setItem(CART_KEY, JSON.stringify(items.value))
    } catch {
      // 隐私模式或存储已满时忽略持久化失败，内存中的购物车仍然可用
    }
  }

  function add(input: CartItemInput): void {
    const quantity = Math.max(1, Math.floor(input.quantity ?? 1))
    const stockLimit = Math.max(1, input.stock)
    const existing = items.value.find((item) => item.productId === input.productId)

    if (existing) {
      existing.quantity = Math.min(existing.quantity + quantity, stockLimit)
      existing.name = input.name
      existing.price = input.price
      existing.stock = input.stock
      existing.shopId = input.shopId
      existing.shopName = input.shopName
    } else {
      items.value.push({
        productId: input.productId,
        shopId: input.shopId,
        shopName: input.shopName,
        name: input.name,
        price: input.price,
        stock: input.stock,
        quantity: Math.min(quantity, stockLimit)
      })
    }
    persist()
  }

  function remove(productId: string): void {
    items.value = items.value.filter((item) => item.productId !== productId)
    persist()
  }

  function updateQty(productId: string, quantity: number): void {
    const item = items.value.find((entry) => entry.productId === productId)
    if (!item) {
      return
    }
    if (quantity <= 0) {
      remove(productId)
      return
    }
    item.quantity = Math.min(Math.floor(quantity), Math.max(1, item.stock))
    persist()
  }

  function clear(): void {
    items.value = []
    persist()
  }

  return {
    items,
    totalQuantity,
    totalAmount,
    isEmpty,
    shopId,
    shopName,
    add,
    remove,
    updateQty,
    clear
  }
})

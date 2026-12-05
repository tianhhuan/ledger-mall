import { computed, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import type { CartItemView, CartView } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from './auth'
import { groupCartItemsByMerchant, summarizeCartItems } from '@/utils/cart'

export const useCartStore = defineStore('storefront-cart', () => {
  const api = getStorefrontApi()
  const auth = useMemberAuthStore()

  const cart = shallowRef<CartView | null>(null)
  const loading = ref(false)
  const errorMessage = ref('')

  const items = computed<CartItemView[]>(() => cart.value?.items ?? [])
  const summary = computed(() => summarizeCartItems(items.value))
  const groups = computed(() => groupCartItemsByMerchant(items.value, auth.deploymentPath))
  const badgeCount = computed(() => summary.value.totalCount)

  function clearLocal() {
    cart.value = null
    errorMessage.value = ''
  }

  async function fetchCart(): Promise<CartView | null> {
    if (!auth.isAuthenticated) {
      clearLocal()
      return null
    }
    loading.value = true
    errorMessage.value = ''
    try {
      const res = await api.getCart()
      cart.value = res
      return res
    } catch (error) {
      errorMessage.value = error instanceof Error ? error.message : '加载购物车失败'
      throw error
    } finally {
      loading.value = false
    }
  }

  async function upsertItem(skuId: string, quantity: number, selected = true): Promise<CartView> {
    const res = await api.upsertCartItem({ skuId, quantity, selected })
    cart.value = res
    return res
  }

  async function removeItem(skuId: string): Promise<CartView> {
    const res = await api.removeCartItem(skuId)
    cart.value = res
    return res
  }

  return {
    cart,
    items,
    groups,
    summary,
    badgeCount,
    loading,
    errorMessage,
    clearLocal,
    fetchCart,
    upsertItem,
    removeItem,
  }
})

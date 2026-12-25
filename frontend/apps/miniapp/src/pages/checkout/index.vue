<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-if="placed" class="box">
        订单已提交，请在订单页查看支付状态
        <button @tap="orders">查看订单</button>
      </view>
      <template v-else>
        <view class="box" data-testid="mini-checkout-fulfillment">
          <view class="heading">履约方式</view>
          <view class="row">
            <button size="mini" :class="{ active: fulfillmentType === 'DELIVERY' }" data-testid="mini-fulfillment-delivery" @tap="selectFulfillment('DELIVERY')">快递配送</button>
            <button size="mini" :disabled="!pickupEnabled" :class="{ active: isPickup }" data-testid="mini-fulfillment-pickup" @tap="selectFulfillment('PICKUP')">门店自提{{ pickupEnabled ? '' : '（暂未开放）' }}</button>
          </view>
        </view>
        <view v-if="isPickup" class="box" data-testid="mini-checkout-pickup-stores">
          <view class="heading">选择自提门店</view>
          <view v-if="pickupStores.length === 0" class="note">暂无可提门店，请切换快递配送</view>
          <view v-for="store in pickupStores" :key="store.id" class="pickup-store" :class="{ active: pickupStoreId === store.id }" :data-testid="`mini-pickup-store-${store.id}`" @tap="selectPickupStore(store.id)">
            <text class="pickup-name">{{ store.name }}（{{ store.storeNo }}）</text>
            <text class="meta">{{ store.provinceName }} {{ store.cityName }} {{ store.districtName }} {{ store.detailAddress }}</text>
            <text class="meta">联系人 {{ store.contactName }} · {{ store.contactMobile }}（自提免运费）</text>
            <text class="meta">{{ store.businessHours.map(h => `周${h.dayOfWeek} ${h.closed ? '休息' : h.openTime + '-' + h.closeTime}`).join('；') }}</text>
          </view>
        </view>
        <view v-if="!isPickup" class="box">
          <view class="heading">收货地址</view>
          <view v-if="address" class="note">{{ address.receiverName }} · {{ address.receiverMobile }} · {{ address.provinceName }}{{ address.cityName }}{{ address.districtName }}{{ address.detailAddress }}</view>
          <button class="addresses" :disabled="busy" data-testid="mini-checkout-address-open" @tap="open('addresses')">{{ address ? '更换地址' : '选择或新增地址' }}</button>
        </view>
        <view class="box">
          <view class="heading">优惠券</view>
          <view class="note">{{ coupon?.templateName || '未选择' }}</view>
          <view class="row">
            <button class="coupons" size="mini" :disabled="busy" @tap="open('coupons')">领券或选券</button>
            <button v-if="couponNo" size="mini" :disabled="busy" @tap="clearCoupon">不使用</button>
          </view>
        </view>
        <view v-if="preview" class="box">
          <view v-for="group in preview.groups" :key="group.merchantId">
            <view v-for="line in group.lines" :key="line.skuId">{{ line.spuTitle }} · {{ line.skuName }} × {{ line.quantity }}</view>
          </view>
          <view>商品 {{ formatCents(preview.goodsAmountCents) }}</view>
          <view class="shipping">运费 {{ formatCents(preview.shippingAmountCents) }}</view>
          <view class="discount">优惠 {{ formatCents(preview.totalDiscountCents) }}</view>
          <view class="heading">应付 {{ formatCents(preview.payAmountCents) }}</view>
        </view>
        <button class="primary" :disabled="busy || !preview || (!isPickup && !address) || (isPickup && !pickupStoreId)" data-testid="mini-checkout-submit" @tap="submit">提交订单并微信支付</button>
      </template>
      <view v-if="busy" class="note">处理中…</view>
      <view v-if="error" class="error" @tap="retry">{{ error }} {{ placed ? '' : '· 刷新预览' }}</view>
    </template>
  </view>
</template>
<script setup lang="ts">
import { onLoad, onUnload } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { createIdempotencyKey, formatCents } from '@ledgermall/api'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
import { trackMiniEvent } from '../../utils/analytics'
import { invokeWechatJsapiPay } from '../../utils/wechatAuth'
import { takeSelection } from '../member/selection'

const preview = ref<Awaited<ReturnType<typeof api.previewOrder>>>()
const address = ref<Awaited<ReturnType<typeof api.listAddresses>>['items'][number]>()
const coupon = ref<Awaited<ReturnType<typeof api.coupons>>['items'][number]>()
const couponNo = ref('')
const placed = ref(false)
const fulfillmentType = ref<'DELIVERY' | 'PICKUP'>('DELIVERY')
const pickupEnabled = ref(false)
const pickupStores = ref<Awaited<ReturnType<typeof api.getPickupOptions>>['stores']>([])
const pickupStoreId = ref('')
const isPickup = computed(() => fulfillmentType.value === 'PICKUP' && pickupEnabled.value)
let addressId = ''
let direct: { skuId: string; quantity: number } | undefined
let key = ''
let fingerprint = ''
let submitting = false
onLoad(q => {
  if (q?.skuId) direct = { skuId: q.skuId, quantity: Number(q.quantity ?? 1) }
})
onUnload(() => { takeSelection() })
function reset() {
  address.value = coupon.value = preview.value = undefined
  addressId = couponNo.value = key = fingerprint = ''
  placed.value = false
  fulfillmentType.value = 'DELIVERY'
  pickupStoreId.value = ''
}
function payload() {
  const base = {
    ...(direct ? { items: [direct] } : { fromCart: true }),
    couponNo: couponNo.value || undefined,
  }
  return isPickup.value
    ? { ...base, fulfillmentType: 'PICKUP' as const, pickupStoreId: pickupStoreId.value }
    : { ...base, addressId }
}
function selectFulfillment(next: 'DELIVERY' | 'PICKUP') {
  if (next === 'PICKUP' && !pickupEnabled.value) return
  fulfillmentType.value = next
  if (next === 'PICKUP' && !pickupStoreId.value && pickupStores.value.length > 0) {
    pickupStoreId.value = pickupStores.value[0]!.id
  }
  key = ''
  void reload()
}
function selectPickupStore(id: string) {
  pickupStoreId.value = id
  key = ''
  void reload()
}
async function load(current: () => boolean) {
  if (placed.value || submitting) return
  preview.value = address.value = coupon.value = undefined
  const selection = takeSelection()
  if (selection && 'addressId' in selection) addressId = selection.addressId
  if (selection && 'couponNo' in selection) couponNo.value = selection.couponNo
  if (direct && (!Number.isSafeInteger(direct.quantity) || direct.quantity < 1)) throw new Error('商品数量无效')
  const [book, wallet, pickupOptions] = await Promise.all([
    api.listAddresses(),
    api.coupons(),
    api.getPickupOptions().catch(() => ({ pickupEnabled: false, stores: [] })),
  ])
  if (!current()) return
  pickupEnabled.value = Boolean(pickupOptions?.pickupEnabled)
  pickupStores.value = Array.isArray(pickupOptions?.stores) ? pickupOptions.stores : []
  if (!pickupEnabled.value) {
    fulfillmentType.value = 'DELIVERY'
    pickupStoreId.value = ''
  } else if (!pickupStoreId.value && pickupStores.value.length > 0) {
    pickupStoreId.value = pickupStores.value[0]!.id
  }
  const selected = addressId ? book.items.find(a => a.id === addressId) : book.items.find(a => a.isDefault) ?? book.items[0]
  if (!selected && addressId && !isPickup.value) throw new Error('地址已失效，请重新选择')
  address.value = selected
  coupon.value = wallet.items.find(c => c.couponNo === couponNo.value && c.status === 'AVAILABLE')
  if (couponNo.value && !coupon.value) throw new Error('优惠券不可用，请重新选择或取消')
  if (!selected && !isPickup.value) return
  if (selected && !isPickup.value) addressId = selected.id
  const result = await api.previewOrder(payload())
  if (current()) preview.value = result
}
const { signedIn, busy, error, reload, run } = useMemberPage(load, reset, () => submitting)
function open(page: string) {
  takeSelection()
  uni.navigateTo({ url: `/pages/member/${page}?select=1` })
}
function retry() { if (!placed.value && !busy.value) void reload() }
function clearCoupon() { couponNo.value = ''; void reload() }
function orders() { uni.switchTab({ url: '/pages/orders/index' }) }
function submit() {
  if (busy.value || submitting || placed.value || !preview.value) return
  if (!isPickup.value && !address.value) return
  if (isPickup.value && !pickupStoreId.value) return
  void run(async current => {
    if (!preview.value || (!isPickup.value && !address.value)) return
    submitting = true
    try {
      const bindings = await api.bindings()
      if (!current()) return
      const openId = bindings.items.find(b => b.provider === 'WECHAT_MINIAPP')?.openId
      if (!openId) throw new Error('请先绑定小程序微信账号')
      const request = payload()
      const signature = JSON.stringify(request)
      if (signature !== fingerprint) {
        key = createIdempotencyKey('wxord')
        fingerprint = signature
      }
      const order = await api.createOrder({ ...request, idempotencyKey: key, payChannel: 'WECHAT_PAY', tradeType: 'JSAPI', openId })
      if (!current()) return
      placed.value = true
      trackMiniEvent('CHECKOUT_START')
      const params = order.paymentInitiation?.extraParams ?? (await api.getPayOrder(order.payOrder.payOrderNo)).paymentInitiation?.extraParams
      if (!current()) return
      const { timeStamp, nonceStr, package: pkg, signType, paySign } = params ?? {}
      if (typeof timeStamp !== 'string' || typeof nonceStr !== 'string' || typeof pkg !== 'string' || typeof paySign !== 'string' ||
          (signType !== 'RSA' && signType !== 'MD5' && signType !== 'HMAC-SHA256')) throw new Error('未取得微信支付参数')
      await invokeWechatJsapiPay({ timeStamp, nonceStr, package: pkg, signType, paySign })
      if (current()) orders()
    } catch (e) {
      if (current()) preview.value = undefined
      throw e
    } finally { submitting = false }
  })
}
</script>
<style scoped src="../member/member.css">.pickup-store { border: 1px solid #e2e8f0; border-radius: 12rpx; padding: 16rpx; margin-bottom: 12rpx; }
.pickup-store.active { border-color: #0f766e; background: #f0fdfa; }
.pickup-name { display: block; font-size: 26rpx; font-weight: 600; }
</style>

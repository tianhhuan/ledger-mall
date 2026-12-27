<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { AlertCircle, CheckCircle2, ChevronRight, MapPin, Split, Store, Ticket } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyText,
  Select,
  Skeleton,
  toast,
} from '@ledgermall/ui'
import type {
  MemberAddressView,
  OrderPreviewResponse,
  PaymentChannelView,
  PaymentTradeType,
  PickupStoreView,
  UserCouponView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { usePaySessionStore } from '@/stores/paySession'
import { trackStorefrontEvent } from '@/utils/analytics'
import { formatMerchantLabel } from '@/utils/cart'
import { resolveRecommendedTradeType } from '@/utils/wechat'

const ADDRESS_STORAGE_KEY = 'lm_member_saved_address'

const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const cart = useCartStore()
const paySession = usePaySessionStore()

const loading = ref(true)
const previewLoading = ref(false)
const errorMessage = ref('')
const submitError = ref('')

const availableCoupons = shallowRef<UserCouponView[]>([])
const availableChannels = shallowRef<PaymentChannelView[]>([])
const savedAddressBook = shallowRef<MemberAddressView[]>([])
const selectedAddressId = ref<string>('')
const addressDrawerOpen = ref(false)
const couponDrawerOpen = ref(false)
const selectedCouponNo = ref<string>('')
const selectedPlatformCouponNo = ref<string>('')
const selectedStoreCoupons = reactive<Record<string, string>>({})
const pointsToUseInput = ref('0')
const payChannel = ref<string>('MOCK_GATEWAY')
const tradeType = ref<PaymentTradeType>('NATIVE')
const openId = ref(auth.wechatOpenId || '')
const preview = shallowRef<OrderPreviewResponse | null>(null)
const orderIdempotencyKey = ref(createIdempotencyKey('ord'))
const fulfillmentType = ref<'DELIVERY' | 'PICKUP'>('DELIVERY')
const pickupEnabled = ref(false)
const pickupStores = shallowRef<PickupStoreView[]>([])
const pickupStoreId = ref('')
const isPickup = computed(() => fulfillmentType.value === 'PICKUP' && pickupEnabled.value)
const selectedPickupStore = computed(() =>
  pickupStores.value.find((store) => store.id === pickupStoreId.value) ?? null,
)

const selectedChannelMeta = computed(() =>
  availableChannels.value.find((ch) => ch.channelCode === payChannel.value),
)
const supportedTradeTypes = computed<PaymentTradeType[]>(() => {
  const list = selectedChannelMeta.value?.supportedTradeTypes
  if (list && list.length > 0) return list as PaymentTradeType[]
  if (payChannel.value === 'WECHAT_PAY') return ['NATIVE', 'H5', 'JSAPI']
  if (payChannel.value === 'ALIPAY') return ['QR', 'PC', 'WAP']
  return []
})
const needsTradeType = computed(
  () => payChannel.value === 'WECHAT_PAY' || payChannel.value === 'ALIPAY',
)
const needsOpenId = computed(
  () => payChannel.value === 'WECHAT_PAY' && tradeType.value === 'JSAPI',
)

const addressForm = reactive({
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
  detail: '文三路 99 号创业大厦 808 室',
  receiverName: '张买家',
  receiverMobile: '13800138000',
  receiverRegionCode: 'DEFAULT',
  buyerRemark: '',
})

function loadSavedAddress() {
  try {
    const raw = typeof localStorage !== 'undefined' ? localStorage.getItem(ADDRESS_STORAGE_KEY) : null
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<typeof addressForm>
      Object.assign(addressForm, parsed)
    }
  } catch {
    // Ignore storage read errors
  }
}

function saveAddress() {
  try {
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(ADDRESS_STORAGE_KEY, JSON.stringify(addressForm))
    }
  } catch {
    // Ignore storage write errors
  }
}

function selectAddressBookItem(addr: MemberAddressView) {
  selectedAddressId.value = addr.id
  addressForm.province = addr.provinceName
  addressForm.city = addr.cityName
  addressForm.district = addr.districtName
  addressForm.detail = addr.detailAddress
  addressForm.receiverName = addr.receiverName
  addressForm.receiverMobile = addr.receiverMobile
}

function switchManualAddress() {
  selectedAddressId.value = ''
}

function fillQuickAddress() {
  selectedAddressId.value = ''
  addressForm.province = '浙江省'
  addressForm.city = '杭州市'
  addressForm.district = '滨江区'
  addressForm.detail = '江南大道 388 号'
  addressForm.receiverName = auth.member?.nickname || '测试买家'
  addressForm.receiverMobile = auth.member?.mobile || '13800138000'
  addressForm.receiverRegionCode = 'DEFAULT'
}

const fullReceiverAddress = computed(() =>
  [
    addressForm.province.trim(),
    addressForm.city.trim(),
    addressForm.district.trim(),
    addressForm.detail.trim(),
  ]
    .filter(Boolean)
    .join(' '),
)

const isCrossMerchant = computed(() => (preview.value?.groups.length ?? 0) > 1)
const platformCoupons = computed(() => availableCoupons.value.filter((c) => c.merchantId === '0'))
const activeCouponNos = computed(() => {
  const list: string[] = []
  if (selectedPlatformCouponNo.value) {
    list.push(selectedPlatformCouponNo.value)
  }
  for (const val of Object.values(selectedStoreCoupons)) {
    if (val && !list.includes(val)) {
      list.push(val)
    }
  }
  if (selectedCouponNo.value && !list.includes(selectedCouponNo.value)) {
    list.push(selectedCouponNo.value)
  }
  return list
})
const effectivePointsToUse = computed(() => {
  if (!auth.b2cLoyaltyEnabled) return 0
  const raw = Math.floor(Number(pointsToUseInput.value || 0))
  return Number.isFinite(raw) && raw > 0 ? raw : 0
})

let previewRevision = 0
async function runPreview() {
  const current = ++previewRevision
  previewLoading.value = true
  errorMessage.value = ''
  try {
    const couponNos = activeCouponNos.value
    const result = await api.previewOrder({
      fromCart: true,
      couponNo: couponNos.length === 1 ? couponNos[0] : null,
      couponNos: couponNos.length > 0 ? couponNos : undefined,
      ...(effectivePointsToUse.value > 0 ? { pointsToUse: effectivePointsToUse.value } : {}),
      ...(isPickup.value
        ? { fulfillmentType: 'PICKUP' as const, pickupStoreId: pickupStoreId.value }
        : {}),
      receiverRegionCode: addressForm.receiverRegionCode.trim() || null,
    })
    if (current === previewRevision) preview.value = result
  } catch (error) {
    if (current !== previewRevision) return
    errorMessage.value = error instanceof Error ? error.message : '订单试算失败'
  } finally {
    if (current === previewRevision) previewLoading.value = false
  }
}

async function initCheckout() {
  loading.value = true
  errorMessage.value = ''
  loadSavedAddress()
  try {
    const [coupons, channels, addrBook, cartRes] = await Promise.all([
      api.listMyCoupons('AVAILABLE').catch(() => [] as UserCouponView[]),
      api.listPaymentChannels().catch(() => [] as PaymentChannelView[]),
      api.listAddresses().catch(() => null),
      cart.fetchCart().catch(() => null),
    ])
    availableCoupons.value = coupons
    availableChannels.value = channels.filter((ch) => ch.enabled)
    savedAddressBook.value = addrBook?.items ?? []
    const defaultAddr = savedAddressBook.value.find((a) => a.isDefault) ?? savedAddressBook.value[0]
    if (defaultAddr) {
      selectAddressBookItem(defaultAddr)
    }
    try {
      const spuIds = Array.from(new Set((cartRes?.items ?? [])
        .filter((item) => item.selected)
        .map((item) => item.spuId)))
      const pickupOptions = await api.getPickupOptions(
        spuIds.length > 0 ? { spuIds: spuIds.join(',') } : undefined,
      )
      pickupEnabled.value = Boolean(pickupOptions?.pickupEnabled)
      pickupStores.value = Array.isArray(pickupOptions?.stores) ? pickupOptions.stores : []
      if (pickupEnabled.value && pickupStores.value.length > 0 && !pickupStoreId.value) {
        pickupStoreId.value = pickupStores.value[0].id
      }
    } catch {
      pickupEnabled.value = false
      pickupStores.value = []
      fulfillmentType.value = 'DELIVERY'
    }
    await runPreview()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载结算信息失败'
  } finally {
    loading.value = false
  }
}

function handleChannelChange(nextCode: string | number) {
  const code = String(nextCode)
  payChannel.value = code
  const recommended = resolveRecommendedTradeType(code)
  if (recommended) {
    tradeType.value = recommended
  }
  if (code === 'WECHAT_PAY' && !openId.value && auth.wechatOpenId) {
    openId.value = auth.wechatOpenId
  }
}

function handleCouponChange() {
  const picked = availableCoupons.value.find((c) => c.couponNo === selectedCouponNo.value)
  if (picked) {
    if (picked.merchantId === '0') {
      selectedPlatformCouponNo.value = picked.couponNo
    } else {
      selectedStoreCoupons[picked.merchantId] = picked.couponNo
    }
  } else {
    selectedPlatformCouponNo.value = ''
    for (const key of Object.keys(selectedStoreCoupons)) {
      delete selectedStoreCoupons[key]
    }
  }
  orderIdempotencyKey.value = createIdempotencyKey('ord')
  void runPreview()
}

function handleStackedCouponChange() {
  const nos = activeCouponNos.value
  selectedCouponNo.value = nos[0] ?? ''
  orderIdempotencyKey.value = createIdempotencyKey('ord')
  void runPreview()
}

function handlePointsChange() {
  orderIdempotencyKey.value = createIdempotencyKey('ord')
  void runPreview()
}

function selectFulfillment(next: 'DELIVERY' | 'PICKUP') {
  if (next === 'PICKUP' && !pickupEnabled.value) return
  fulfillmentType.value = next
  orderIdempotencyKey.value = createIdempotencyKey('ord')
  if (next === 'PICKUP' && !pickupStoreId.value && pickupStores.value.length > 0) {
    pickupStoreId.value = pickupStores.value[0].id
  }
  void runPreview()
}

function selectPickupStore(storeId: string) {
  pickupStoreId.value = storeId
  orderIdempotencyKey.value = createIdempotencyKey('ord')
  void runPreview()
}

async function handlePlaceOrder() {
  if (previewLoading.value || errorMessage.value || !preview.value) return
  submitError.value = ''
  if (isPickup.value && !pickupStoreId.value) {
    submitError.value = '请选择自提门店'
    return
  }
  if (!isPickup.value && !selectedAddressId.value) {
    if (
      !addressForm.province.trim() ||
      !addressForm.city.trim() ||
      !addressForm.district.trim() ||
      !addressForm.detail.trim() ||
      !addressForm.receiverName.trim() ||
      !addressForm.receiverMobile.trim()
    ) {
      submitError.value = '请完整填写省、市、区、详细地址、收件人与手机号'
      return
    }
  }

  if (!isPickup.value) saveAddress()

  try {
    const originUrl =
      typeof window !== 'undefined' && window.location?.origin
        ? `${window.location.origin}/pay`
        : null
    const couponNos = activeCouponNos.value
    const placed = await api.placeOrder({
      idempotencyKey: orderIdempotencyKey.value,
      fromCart: true,
      couponNo: couponNos.length === 1 ? couponNos[0] : null,
      ...(couponNos.length > 0 ? { couponNos } : {}),
      ...(effectivePointsToUse.value > 0 ? { pointsToUse: effectivePointsToUse.value } : {}),
      payChannel: payChannel.value,
      ...(needsTradeType.value ? { tradeType: tradeType.value } : {}),
      ...(needsOpenId.value && openId.value.trim() ? { openId: openId.value.trim() } : {}),
      ...(needsTradeType.value && originUrl ? { returnUrl: originUrl } : {}),
      ...(isPickup.value
        ? { fulfillmentType: 'PICKUP' as const, pickupStoreId: pickupStoreId.value }
        : {
            ...(selectedAddressId.value
              ? { addressId: selectedAddressId.value }
              : {
                  receiverName: addressForm.receiverName.trim(),
                  receiverMobile: addressForm.receiverMobile.trim(),
                  receiverAddress: fullReceiverAddress.value,
                }),
            receiverRegionCode: addressForm.receiverRegionCode.trim() || null,
          }),
      buyerRemark: addressForm.buyerRemark.trim() || null,
    })
    paySession.savePlacement(placed)
    trackStorefrontEvent(api, 'CHECKOUT_START')
    void cart.fetchCart().catch(() => {})
    toast.success(`下单成功，支付单号 ${placed.payOrder.payOrderNo}`)
    await router.replace({
      name: 'pay',
      params: { payOrderNo: placed.payOrder.payOrderNo },
    })
  } catch (error) {
    if (error instanceof ApiError) {
      submitError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    submitError.value = error instanceof Error ? error.message : '提交订单失败'
  }
}

onMounted(() => {
  void initCheckout()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">确认订单与结算</h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          实时试算优惠分摊、区域运费与跨店拆单预览。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="router.push('/cart')">
        返回购物车
      </Button>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-48 w-full rounded-2xl" />
      <Skeleton class="h-56 w-full rounded-2xl" />
    </div>

    <ErrorState v-else-if="errorMessage && !preview" :message="errorMessage" @retry="initCheckout" />

    <EmptyState
      v-else-if="preview && preview.groups.length === 0"
      title="没有可结算的商品"
      description="请先在购物车中勾选至少一件有效商品。"
    >
      <template #action>
        <Button type="button" @click="router.push('/cart')">返回购物车</Button>
      </template>
    </EmptyState>

    <div v-else-if="preview" class="grid gap-6 lg:grid-cols-3">
      <!-- Left 2 Columns: Fulfillment, Address, Coupon, Split Preview -->
      <div class="space-y-5 lg:col-span-2">
        <Card data-testid="checkout-fulfillment-card" class="rounded-2xl border border-border shadow-panel">
          <CardHeader class="pb-2">
            <CardTitle class="text-base">履约方式</CardTitle>
            <CardDescription class="text-xs">平台自提能力默认关闭；开启后可选择可提门店，自提订单免运费并保存门店快照。</CardDescription>
          </CardHeader>
          <CardContent class="flex flex-wrap gap-2">
            <Button
              type="button"
              size="sm"
              :variant="fulfillmentType === 'DELIVERY' ? 'default' : 'outline'"
              data-testid="checkout-fulfillment-delivery"
              @click="selectFulfillment('DELIVERY')"
            >快递配送</Button>
            <Button
              type="button"
              size="sm"
              :variant="isPickup ? 'default' : 'outline'"
              :disabled="!pickupEnabled"
              data-testid="checkout-fulfillment-pickup"
              @click="selectFulfillment('PICKUP')"
            >门店自提{{ pickupEnabled ? '' : '（暂未开放）' }}</Button>
          </CardContent>
        </Card>

        <Card v-if="isPickup" data-testid="checkout-pickup-stores-card" class="rounded-2xl border border-border shadow-panel">
          <CardHeader class="pb-2">
            <CardTitle class="text-base">选择自提门店</CardTitle>
            <CardDescription class="text-xs">仅展示当前商品可提且营业中的门店；跨店组合不支持自提。</CardDescription>
          </CardHeader>
          <CardContent class="space-y-2">
            <EmptyState
              v-if="pickupStores.length === 0"
              title="暂无可提门店"
              description="请切换为快递配送，或联系商家维护自提门店与可提商品。"
            />
            <button
              v-for="store in pickupStores"
              :key="store.id"
              type="button"
              :data-testid="`checkout-pickup-store-${store.id}`"
              class="flex w-full flex-col items-start gap-1 rounded-xl border p-3 text-left transition-all"
              :class="pickupStoreId === store.id
                ? 'border-primary bg-primary/5 ring-1 ring-primary'
                : 'border-border bg-card hover:border-primary/40'"
              @click="selectPickupStore(store.id)"
            >
              <div class="flex w-full items-center justify-between gap-2">
                <span class="text-sm font-semibold text-foreground">{{ store.name }}（{{ store.storeNo }}）</span>
                <CheckCircle2 v-if="pickupStoreId === store.id" class="size-3.5 text-primary" />
              </div>
              <span class="text-xs text-muted-foreground">
                {{ store.provinceName }} {{ store.cityName }} {{ store.districtName }} {{ store.detailAddress }}
              </span>
              <span class="text-xs text-muted-foreground">
                联系人 {{ store.contactName }} · {{ store.contactMobile }}
              </span>
              <span class="text-[11px] text-muted-foreground">
                <template v-for="h in store.businessHours" :key="h.dayOfWeek">
                  周{{ h.dayOfWeek }} {{ h.closed ? '休息' : `${h.openTime}-${h.closeTime}` }}；
                </template>
              </span>
            </button>
            <p v-if="selectedPickupStore" class="text-[11px] text-muted-foreground">
              已选门店：{{ selectedPickupStore.name }}，自提订单不产生运费。
            </p>
          </CardContent>
        </Card>

        <!-- Receiver Address -->
        <Card v-if="!isPickup" class="rounded-2xl border border-border shadow-panel">
          <CardHeader class="flex flex-row items-center justify-between gap-2">
            <div>
              <CardTitle class="flex items-center gap-2 text-base">
                <MapPin class="size-4 text-primary" />
                <span>收货地址</span>
              </CardTitle>
              <CardDescription>可选用地址簿默认地址或手填临时地址，快照将锁定写入子订单。</CardDescription>
            </div>
            <div class="flex items-center gap-1.5">
              <Button
                v-if="savedAddressBook.length > 0"
                type="button"
                variant="outline"
                size="sm"
                class="md:hidden"
                data-testid="mobile-open-address-drawer"
                @click="addressDrawerOpen = true"
              >
                切换地址
              </Button>
              <RouterLink to="/addresses">
                <Button type="button" variant="outline" size="sm">管理地址簿</Button>
              </RouterLink>
              <Button type="button" variant="ghost" size="sm" @click="fillQuickAddress">
                快速填充
              </Button>
            </div>
          </CardHeader>
          <CardContent class="space-y-4">
            <div v-if="savedAddressBook.length > 0" class="space-y-2" data-testid="checkout-address-book">
              <div class="flex items-center justify-between text-xs text-muted-foreground">
                <span>从地址簿快速选用</span>
                <button
                  v-if="selectedAddressId"
                  type="button"
                  class="text-primary underline-offset-2 hover:underline"
                  data-testid="checkout-manual-address-btn"
                  @click="switchManualAddress"
                >
                  改为手动输入
                </button>
              </div>
              <div class="grid gap-2 sm:grid-cols-2">
                <button
                  v-for="addr in savedAddressBook"
                  :key="addr.id"
                  type="button"
                  :data-testid="`checkout-address-option-${addr.id}`"
                  class="flex flex-col items-start gap-1 rounded-xl border p-3 text-left transition-all"
                  :class="selectedAddressId === addr.id
                    ? 'border-primary bg-primary/5 ring-1 ring-primary'
                    : 'border-border bg-card hover:border-primary/40'"
                  @click="selectAddressBookItem(addr)"
                >
                  <div class="flex w-full items-center justify-between gap-2">
                    <span class="text-xs font-semibold text-foreground">
                      {{ addr.receiverName }} · {{ addr.receiverMobile }}
                    </span>
                    <CheckCircle2 v-if="selectedAddressId === addr.id" class="size-3.5 text-primary" />
                  </div>
                  <span class="text-xs text-muted-foreground">
                    {{ addr.provinceName }} {{ addr.cityName }} {{ addr.districtName }} {{ addr.detailAddress }}
                  </span>
                </button>
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">省 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.province" placeholder="浙江省" data-testid="addr-province" @input="switchManualAddress" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">市 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.city" placeholder="杭州市" data-testid="addr-city" @input="switchManualAddress" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">区/县 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.district" placeholder="西湖区" data-testid="addr-district" @input="switchManualAddress" />
            </div>
            <div class="space-y-1 sm:col-span-3">
              <label class="text-xs font-medium text-foreground">详细地址 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.detail" placeholder="街道、门牌号" data-testid="addr-detail" @input="switchManualAddress" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">收件人 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.receiverName" placeholder="姓名" data-testid="addr-name" @input="switchManualAddress" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">手机号 <span class="text-danger">*</span></label>
              <Input v-model="addressForm.receiverMobile" placeholder="11 位手机号" data-testid="addr-mobile" @input="switchManualAddress" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">运费区域码</label>
              <Input v-model="addressForm.receiverRegionCode" placeholder="DEFAULT" data-testid="addr-region" />
            </div>
            <div class="space-y-1 sm:col-span-3">
              <label class="text-xs font-medium text-foreground">买家留言（选填）</label>
              <Input v-model="addressForm.buyerRemark" placeholder="如：工作日派送" data-testid="addr-remark" />
            </div>
            </div>
          </CardContent>
        </Card>

        <!-- Cross-Merchant Split Alert -->
        <div
          v-if="isCrossMerchant"
          role="status"
          data-testid="cross-merchant-split-notice"
          class="flex items-start gap-3 rounded-2xl border border-info/30 bg-info/10 p-4 text-sm text-foreground"
        >
          <Split class="mt-0.5 size-5 shrink-0 text-info" />
          <div class="space-y-1">
            <p class="font-semibold">跨店自动拆单提示</p>
            <p class="text-xs text-muted-foreground">
              当前购物车包含 {{ preview.groups.length }} 家不同商户商品，提交后系统将自动拆分为
              {{ preview.groups.length }} 笔独立商户子订单，并生成同一笔支付单合并付款。
            </p>
          </div>
        </div>

        <!-- Preview Groups -->
        <div class="space-y-4">
          <Card
            v-for="group in preview.groups"
            :key="group.merchantId"
            data-testid="preview-group-card"
            class="rounded-2xl border border-border shadow-panel"
          >
            <CardHeader class="flex flex-row items-center justify-between border-b border-border py-3.5">
              <CardTitle class="flex items-center gap-2 text-sm font-semibold">
                <Store class="size-4 text-primary" />
                <span>{{ formatMerchantLabel(group.merchantId, auth.deploymentPath) }}</span>
              </CardTitle>
              <Badge variant="outline">
                {{ isCrossMerchant ? '将独立拆分子订单' : '单笔订单' }}
              </Badge>
            </CardHeader>
            <CardContent class="space-y-3 p-4">
              <div
                v-for="line in group.lines"
                :key="line.skuId"
                class="flex items-center justify-between gap-3 border-b border-border/60 pb-2.5 last:border-b-0 last:pb-0"
              >
                <div class="min-w-0">
                  <div class="truncate text-sm font-medium text-foreground">{{ line.spuTitle }}</div>
                  <div class="text-xs text-muted-foreground">
                    {{ line.skuName }} × <span class="tabular-nums">{{ line.quantity }}</span>
                  </div>
                </div>
                <div class="text-right text-xs tabular-nums">
                  <MoneyText :cents="line.payableAmountCents" class="text-sm font-semibold" />
                  <div v-if="line.totalDiscountCents > 0" class="text-success">
                    已优惠 <MoneyText :cents="line.totalDiscountCents" tone="positive" />
                  </div>
                </div>
              </div>

              <div class="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-muted/50 px-3 py-2 text-xs text-muted-foreground tabular-nums">
                <span>商品 <MoneyText :cents="group.goodsAmountCents" /> · 运费 <MoneyText :cents="group.shippingAmountCents" /></span>
                <span>子单应付：<MoneyText :cents="group.payableAmountCents" class="font-semibold text-foreground" /></span>
              </div>
            </CardContent>
          </Card>
        </div>
      </div>

      <!-- Right Column: Coupon, Pay Channel, Totals & Submit -->
      <div class="space-y-4">
        <Card class="rounded-2xl border border-border shadow-panel">
          <CardHeader>
            <CardTitle class="flex items-center gap-2 text-base">
              <Ticket class="size-4 text-primary" />
              <span>优惠券与支付方式</span>
            </CardTitle>
          </CardHeader>
          <CardContent class="space-y-4">
            <!-- Mobile Coupon Drawer Trigger -->
            <button
              type="button"
              data-testid="mobile-open-coupon-drawer"
              class="flex w-full items-center justify-between rounded-xl border border-border bg-muted/30 px-3.5 py-2.5 text-left text-xs md:hidden"
              @click="couponDrawerOpen = true"
            >
              <div>
                <span class="font-medium text-foreground">多券叠加选择</span>
                <span class="ml-2 text-muted-foreground">
                  {{ activeCouponNos.length > 0 ? `已选 ${activeCouponNos.length} 张` : `${availableCoupons.length} 张可用` }}
                </span>
              </div>
              <ChevronRight class="size-4 text-muted-foreground" />
            </button>

            <div class="space-y-1.5">
              <label for="checkout-coupon-select" class="block text-xs font-medium text-foreground">
                选择可用优惠券 ({{ availableCoupons.length }})
              </label>
              <Select
                id="checkout-coupon-select"
                v-model="selectedCouponNo"
                data-testid="checkout-coupon-select"
                @change="handleCouponChange"
              >
                <option value="">不使用优惠券</option>
                <option
                  v-for="c in availableCoupons"
                  :key="c.couponNo"
                  :value="c.couponNo"
                >
                  {{ c.templateName }} ({{ c.couponNo }})
                </option>
              </Select>
            </div>

            <!-- Multi-Coupon Stacking Controls -->
            <div v-if="platformCoupons.length > 0" class="space-y-1.5">
              <label for="checkout-platform-coupon-select" class="block text-xs font-medium text-foreground">
                叠加平台通用券 ({{ platformCoupons.length }})
              </label>
              <Select
                id="checkout-platform-coupon-select"
                v-model="selectedPlatformCouponNo"
                data-testid="checkout-platform-coupon-select"
                @change="handleStackedCouponChange"
              >
                <option value="">不叠加平台券</option>
                <option v-for="c in platformCoupons" :key="c.couponNo" :value="c.couponNo">
                  {{ c.templateName }} ({{ c.couponNo }})
                </option>
              </Select>
            </div>

            <template v-for="grp in preview.groups" :key="`sc-${grp.merchantId}`">
              <div
                v-if="availableCoupons.some((c) => c.merchantId === grp.merchantId)"
                class="space-y-1.5"
              >
                <label class="block text-xs font-medium text-foreground">
                  {{ formatMerchantLabel(grp.merchantId, auth.deploymentPath) }} 店铺券
                </label>
                <Select
                  v-model="selectedStoreCoupons[grp.merchantId]"
                  :data-testid="`checkout-store-coupon-select-${grp.merchantId}`"
                  @change="handleStackedCouponChange"
                >
                  <option value="">不使用店铺券</option>
                  <option
                    v-for="c in availableCoupons.filter((c) => c.merchantId === grp.merchantId)"
                    :key="c.couponNo"
                    :value="c.couponNo"
                  >
                    {{ c.templateName }} ({{ c.couponNo }})
                  </option>
                </Select>
              </div>
            </template>

            <div v-if="auth.b2cLoyaltyEnabled" class="space-y-1.5">
              <label for="checkout-points-input" class="block text-xs font-medium text-foreground">
                积分抵扣（1 积分 = ¥0.01，后置于券抵扣计算）
              </label>
              <div class="flex items-center gap-2">
                <Input
                  id="checkout-points-input"
                  v-model="pointsToUseInput"
                  type="number"
                  min="0"
                  placeholder="0"
                  data-testid="checkout-points-input"
                />
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-testid="checkout-apply-points-btn"
                  @click="handlePointsChange"
                >
                  应用
                </Button>
              </div>
            </div>

            <div class="space-y-1.5">
              <label for="checkout-pay-channel" class="block text-xs font-medium text-foreground">
                支付通道
              </label>
              <Select
                id="checkout-pay-channel"
                :model-value="payChannel"
                data-testid="checkout-pay-channel"
                @update:model-value="handleChannelChange"
              >
                <template v-if="availableChannels.length > 0">
                  <option
                    v-for="ch in availableChannels"
                    :key="ch.channelCode"
                    :value="ch.channelCode"
                    :disabled="
                      (ch.channelCode === 'WECHAT_PAY' || ch.channelCode === 'ALIPAY') &&
                      !ch.configured
                    "
                  >
                    {{ ch.channelCode }} · {{ ch.displayName
                    }}{{
                      (ch.channelCode === 'WECHAT_PAY' || ch.channelCode === 'ALIPAY') &&
                      !ch.configured
                        ? '（未配置密钥）'
                        : ''
                    }}
                  </option>
                </template>
                <template v-else>
                  <option value="MOCK_GATEWAY">MOCK_GATEWAY · 在线网关支付</option>
                  <option value="LEDGER_BALANCE">LEDGER_BALANCE · 会员账本余额</option>
                </template>
              </Select>
            </div>

            <div v-if="needsTradeType" class="space-y-1.5">
              <label for="checkout-trade-type" class="block text-xs font-medium text-foreground">
                支付方式 ({{ payChannel }})
              </label>
              <Select
                id="checkout-trade-type"
                v-model="tradeType"
                data-testid="checkout-trade-type"
              >
                <option v-for="tt in supportedTradeTypes" :key="tt" :value="tt">
                  {{ tt }}
                </option>
              </Select>
            </div>

            <div v-if="needsOpenId" class="space-y-1.5">
              <label for="checkout-openid" class="block text-xs font-medium text-foreground">
                微信 OpenID (JSAPI 必填)
              </label>
              <Input
                id="checkout-openid"
                v-model="openId"
                placeholder="例如 oBuyerOpenId001"
                data-testid="checkout-openid"
              />
            </div>

            <div class="space-y-2 border-t border-border pt-3 text-xs tabular-nums">
              <div class="flex justify-between">
                <span class="text-muted-foreground">商品总额</span>
                <MoneyText :cents="preview.goodsAmountCents" />
              </div>
              <div class="flex justify-between">
                <span class="text-muted-foreground">总运费</span>
                <MoneyText :cents="preview.shippingAmountCents" />
              </div>
              <div class="flex justify-between">
                <span class="text-muted-foreground">平台分摊优惠</span>
                <MoneyText :cents="preview.platformDiscountCents" tone="positive" />
              </div>
              <div class="flex justify-between">
                <span class="text-muted-foreground">商户分摊优惠</span>
                <MoneyText :cents="preview.merchantDiscountCents" tone="positive" />
              </div>
              <div v-if="(preview.pointsDiscountCents ?? 0) > 0" class="flex justify-between" data-testid="checkout-points-discount">
                <span class="text-muted-foreground">积分抵扣 ({{ preview.pointsUsed }} 分)</span>
                <MoneyText :cents="preview.pointsDiscountCents ?? 0" tone="positive" />
              </div>
              <div class="flex items-baseline justify-between border-t border-border pt-2 text-sm font-semibold">
                <span>合共应付</span>
                <MoneyText :cents="preview.payAmountCents" data-testid="checkout-pay-amount" class="text-xl font-bold text-primary" />
              </div>
            </div>

            <p
              v-if="errorMessage"
              role="alert"
              class="flex items-center gap-1.5 rounded-xl border border-warning/30 bg-warning/10 px-3 py-2 text-xs text-warning"
            >
              <AlertCircle class="size-3.5 shrink-0" />
              <span>{{ errorMessage }}</span>
            </p>

            <p
              v-if="submitError"
              role="alert"
              data-testid="checkout-submit-error"
              class="rounded-xl border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
            >
              {{ submitError }}
            </p>

            <IdempotentButton
              class="hidden h-11 w-full md:inline-flex"
              :disabled="previewLoading || !!errorMessage"
              data-testid="place-order-btn"
              :action="handlePlaceOrder"
            >
              提交订单（{{ preview.groups.length }} 笔子单）
            </IdempotentButton>
          </CardContent>
        </Card>
      </div>
    </div>

    <!-- Mobile Sticky Bottom Checkout Bar -->
    <div
      v-if="preview && preview.groups.length > 0"
      class="glass pb-safe fixed inset-x-0 bottom-0 z-30 border-t border-border px-4 py-2.5 md:hidden"
      data-testid="mobile-checkout-bar"
    >
      <div class="flex items-center justify-between gap-3">
        <div>
          <div class="text-[11px] text-muted-foreground">合共应付（{{ preview.groups.length }} 笔子单）</div>
          <MoneyText :cents="preview.payAmountCents" class="text-lg font-bold text-primary" />
        </div>
        <IdempotentButton
          class="h-10 px-5"
          :disabled="previewLoading || !!errorMessage"
          data-testid="mobile-place-order-btn"
          :action="handlePlaceOrder"
        >
          提交订单
        </IdempotentButton>
      </div>
    </div>

    <!-- Mobile Bottom Address Picker Drawer -->
    <Dialog v-model:open="addressDrawerOpen">
      <DialogContent side="bottom" data-testid="mobile-address-drawer">
        <div class="flex max-h-[80dvh] flex-col">
          <DialogHeader class="border-b border-border px-5 py-4 text-left">
            <DialogTitle class="text-base font-semibold">选择收货地址</DialogTitle>
          </DialogHeader>
          <div class="flex-1 space-y-2.5 overflow-y-auto px-5 py-4">
            <button
              v-for="addr in savedAddressBook"
              :key="addr.id"
              type="button"
              class="flex w-full flex-col items-start gap-1 rounded-xl border p-3 text-left transition-all"
              :class="selectedAddressId === addr.id
                ? 'border-primary bg-primary/5 ring-1 ring-primary'
                : 'border-border bg-card'"
              @click="selectAddressBookItem(addr); addressDrawerOpen = false"
            >
              <div class="flex w-full items-center justify-between gap-2">
                <span class="text-xs font-semibold text-foreground">
                  {{ addr.receiverName }} · {{ addr.receiverMobile }}
                </span>
                <CheckCircle2 v-if="selectedAddressId === addr.id" class="size-3.5 text-primary" />
              </div>
              <span class="text-xs text-muted-foreground">
                {{ addr.provinceName }} {{ addr.cityName }} {{ addr.districtName }} {{ addr.detailAddress }}
              </span>
            </button>
            <Button
              type="button"
              variant="outline"
              class="w-full"
              @click="switchManualAddress(); addressDrawerOpen = false"
            >
              改为手动输入临时地址
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>

    <!-- Mobile Bottom Multi-Coupon Stacking Drawer -->
    <Dialog v-model:open="couponDrawerOpen">
      <DialogContent side="bottom" data-testid="mobile-coupon-drawer">
        <div v-if="preview" class="flex max-h-[80dvh] flex-col">
          <DialogHeader class="border-b border-border px-5 py-4 text-left">
            <DialogTitle class="text-base font-semibold">多券叠加选择</DialogTitle>
          </DialogHeader>
          <div class="flex-1 space-y-4 overflow-y-auto px-5 py-4">
            <div v-if="platformCoupons.length > 0" class="space-y-1.5">
              <label class="block text-xs font-medium text-foreground">
                平台通用券 ({{ platformCoupons.length }})
              </label>
              <Select v-model="selectedPlatformCouponNo" @change="handleStackedCouponChange">
                <option value="">不叠加平台券</option>
                <option v-for="c in platformCoupons" :key="c.couponNo" :value="c.couponNo">
                  {{ c.templateName }} ({{ c.couponNo }})
                </option>
              </Select>
            </div>

            <template v-for="grp in preview.groups" :key="`msc-${grp.merchantId}`">
              <div
                v-if="availableCoupons.some((c) => c.merchantId === grp.merchantId)"
                class="space-y-1.5"
              >
                <label class="block text-xs font-medium text-foreground">
                  {{ formatMerchantLabel(grp.merchantId, auth.deploymentPath) }} 店铺券
                </label>
                <Select
                  v-model="selectedStoreCoupons[grp.merchantId]"
                  @change="handleStackedCouponChange"
                >
                  <option value="">不使用店铺券</option>
                  <option
                    v-for="c in availableCoupons.filter((c) => c.merchantId === grp.merchantId)"
                    :key="c.couponNo"
                    :value="c.couponNo"
                  >
                    {{ c.templateName }} ({{ c.couponNo }})
                  </option>
                </Select>
              </div>
            </template>

            <div v-if="availableCoupons.length === 0" class="text-xs text-muted-foreground">
              暂无可用优惠券
            </div>
          </div>
          <div class="border-t border-border px-5 py-3">
            <Button type="button" class="w-full" @click="couponDrawerOpen = false">
              完成（已优惠 <MoneyText :cents="preview.platformDiscountCents + preview.merchantDiscountCents" />）
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { Flame, RefreshCw, ShieldAlert } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyText,
  Select,
  Skeleton,
  StatusBadge,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  MemberAddressView,
  PaymentChannelView,
  SeckillActivityDetailView,
  SeckillItemView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { usePaySessionStore } from '@/stores/paySession'
import CaptchaModal from '@/components/CaptchaModal.vue'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const paySession = usePaySessionStore()

const loading = ref(true)
const errorMessage = ref('')
const activities = shallowRef<SeckillActivityDetailView[]>([])
const addresses = shallowRef<MemberAddressView[]>([])
const channels = shallowRef<PaymentChannelView[]>([])
const selectedSkuId = ref('')
const selectedActivityId = ref('')
const orderQuantity = ref('1')
const payChannel = ref('MOCK_GATEWAY')
const submitError = ref('')
const idempotencyKey = ref(createIdempotencyKey('sec'))
const seckillCaptchaEnabled = ref(false)
const captchaOpen = ref(false)
const captchaHint = ref('')
const pendingSeckill = ref<{ activityId: string; item: SeckillItemView } | null>(null)

const addressForm = reactive({
  addressId: '',
  receiverName: '秒杀买家',
  receiverMobile: '13800138000',
  receiverAddress: '浙江省杭州市西湖区文三路99号',
  receiverRegionCode: 'DEFAULT',
})

const currentDetail = computed(() => {
  const paramId = typeof route.params.activityId === 'string' ? route.params.activityId : ''
  const targetId = paramId || selectedActivityId.value
  return activities.value.find((d) => d.activity.id === targetId) ?? activities.value[0] ?? null
})

async function fetchData() {
  loading.value = true
  errorMessage.value = ''
  try {
    const paramId = typeof route.params.activityId === 'string' ? route.params.activityId : ''
    const [listRes, chList, addrRes] = await Promise.all([
      paramId
        ? api.getStoreSeckillActivity(paramId).then((d) => ({ items: [d] }))
        : api.listStoreSeckillActivities(),
      api.listPaymentChannels().catch(() => [] as PaymentChannelView[]),
      auth.isAuthenticated ? api.listAddresses().catch(() => null) : Promise.resolve(null),
    ])
    activities.value = listRes.items
    channels.value = chList.filter((c) => c.enabled)
    addresses.value = addrRes?.items ?? []
    const defAddr = addresses.value.find((a) => a.isDefault) ?? addresses.value[0]
    if (defAddr) {
      addressForm.addressId = defAddr.id
      addressForm.receiverName = defAddr.receiverName
      addressForm.receiverMobile = defAddr.receiverMobile
      addressForm.receiverAddress = `${defAddr.provinceName}${defAddr.cityName}${defAddr.districtName}${defAddr.detailAddress}`
    }
    if (listRes.items.length > 0) {
      selectedActivityId.value = listRes.items[0].activity.id
      if (listRes.items[0].items.length > 0 && !selectedSkuId.value) {
        selectedSkuId.value = listRes.items[0].items[0].skuId
      }
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载秒杀活动失败'
  } finally {
    loading.value = false
  }
}

function selectItem(activityId: string, item: SeckillItemView) {
  selectedActivityId.value = activityId
  selectedSkuId.value = item.skuId
  submitError.value = ''
  idempotencyKey.value = createIdempotencyKey('sec')
}

const submitting = ref(false)

async function handlePlaceSeckillOrder(
  activityId: string,
  item: SeckillItemView,
  captcha?: { captchaId: string; captchaCode: string },
) {
  if (!auth.isAuthenticated) {
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  if (submitting.value) return
  if (seckillCaptchaEnabled.value && !captcha) {
    pendingSeckill.value = { activityId, item }
    captchaHint.value = ''
    captchaOpen.value = true
    return
  }
  submitting.value = true
  submitError.value = ''
  captchaHint.value = ''
  const qty = Math.max(1, Number(orderQuantity.value || 1))
  try {
    const placed = await api.placeSeckillOrder({
      idempotencyKey: idempotencyKey.value,
      activityId,
      skuId: item.skuId,
      quantity: qty,
      payChannel: payChannel.value,
      ...(addressForm.addressId
        ? { addressId: addressForm.addressId }
        : {
            receiverName: addressForm.receiverName,
            receiverMobile: addressForm.receiverMobile,
            receiverAddress: addressForm.receiverAddress,
          }),
      receiverRegionCode: addressForm.receiverRegionCode || 'DEFAULT',
      ...(captcha ?? {}),
    })
    idempotencyKey.value = createIdempotencyKey('sec')
    captchaOpen.value = false
    pendingSeckill.value = null
    paySession.savePlacement(placed)
    toast.success(`秒杀抢购成功，请完成支付 ${placed.payOrder.payOrderNo}`)
    await router.replace({ name: 'pay', params: { payOrderNo: placed.payOrder.payOrderNo } })
  } catch (error) {
    if (error instanceof ApiError && error.status >= 400 && error.status < 500) {
      idempotencyKey.value = createIdempotencyKey('sec')
    }
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_CAPTCHA_REQUIRED' || error.errorCode === 'MALL_CAPTCHA_INVALID') {
        pendingSeckill.value = { activityId, item }
        captchaHint.value = error.errorCode === 'MALL_CAPTCHA_INVALID' ? '验证码错误或已过期，请重试' : ''
        captchaOpen.value = true
      }
      submitError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    submitError.value = error instanceof Error ? error.message : '秒杀下单失败'
  } finally {
    submitting.value = false
  }
}

function handleCaptchaConfirm(captcha: { captchaId: string; captchaCode: string }) {
  if (!pendingSeckill.value || submitting.value) return
  void handlePlaceSeckillOrder(pendingSeckill.value.activityId, pendingSeckill.value.item, captcha)
}

onMounted(() => {
  void fetchData()
  void api
    .getCaptchaPolicy()
    .then((policy) => {
      seckillCaptchaEnabled.value = policy.seckillCaptchaEnabled
    })
    .catch(() => {})
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Flame class="size-5 text-danger" />
          <span>限时秒杀专场</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          Redis Lua 原子防超卖校验单笔/累计限购与实时余量，下单未付款取消将自动退回库存与限购配额。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <RouterLink to="/"><Button type="button" variant="outline" size="sm">返回首页</Button></RouterLink>
        <Button type="button" variant="ghost" size="sm" @click="fetchData">
          <RefreshCw class="mr-1.5 size-3.5" /> 刷新
        </Button>
      </div>
    </div>

    <div
      role="status"
      data-testid="seckill-non-stackable-notice"
      class="flex items-center gap-2 rounded-xl border border-warning/30 bg-warning/10 px-4 py-2.5 text-xs text-foreground"
    >
      <ShieldAlert class="size-4 shrink-0 text-warning" />
      <span>营销互斥说明：秒杀专享价订单不可叠加平台/店铺优惠券或积分抵扣，且不参与二级分销返佣。</span>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-48 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchData" />
    <EmptyState
      v-else-if="activities.length === 0 || !currentDetail"
      title="当前暂无进行中的秒杀活动"
      description="敬请期待下一场限时秒杀。"
    />
    <template v-else>
      <div v-if="activities.length > 1" class="flex flex-wrap gap-2">
        <Button
          v-for="actDetail in activities"
          :key="actDetail.activity.id"
          type="button"
          size="sm"
          :variant="currentDetail.activity.id === actDetail.activity.id ? 'default' : 'outline'"
          @click="selectedActivityId = actDetail.activity.id"
        >
          {{ actDetail.activity.title }}
        </Button>
      </div>

      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader class="flex flex-row items-center justify-between gap-2">
          <div>
            <CardTitle class="text-lg">{{ currentDetail.activity.title }}</CardTitle>
            <CardDescription class="text-xs">
              时段：<UtcDateTime :value="currentDetail.activity.startAt" /> ~ <UtcDateTime :value="currentDetail.activity.endAt" />
            </CardDescription>
          </div>
          <StatusBadge :status="currentDetail.activity.status" />
        </CardHeader>
        <CardContent class="space-y-4">
          <EmptyState v-if="currentDetail.items.length === 0" title="活动暂无秒杀商品" description="管理员配置秒杀 SKU 后将在此展示。" />
          <div v-else class="grid gap-4 md:grid-cols-2">
            <Card
              v-for="item in currentDetail.items"
              :key="item.id"
              :data-testid="`seckill-item-${item.skuId}`"
              class="rounded-xl border border-border"
            >
              <CardContent class="space-y-3 p-4">
                <div class="flex items-start justify-between gap-2">
                  <div>
                    <div class="text-sm font-semibold">{{ item.spuTitle || `商品 #${item.spuId}` }}</div>
                    <div class="text-xs text-muted-foreground">{{ item.skuName || `SKU #${item.skuId}` }}</div>
                  </div>
                  <Badge variant="outline">限购 {{ item.onceLimit }}件/单 · {{ item.userTotalLimit }}件/人</Badge>
                </div>

                <div class="flex items-baseline justify-between">
                  <div class="flex items-baseline gap-2">
                    <MoneyText :cents="item.seckillPriceCents" class="text-xl font-bold text-danger" />
                    <MoneyText v-if="item.salePriceCents" :cents="item.salePriceCents" class="text-xs text-muted-foreground line-through" />
                  </div>
                  <span class="text-xs text-muted-foreground tabular-nums">剩余 {{ item.remainingStock }} / {{ item.totalStock }}</span>
                </div>

                <div class="grid gap-2 sm:grid-cols-3">
                  <Input v-model="orderQuantity" type="number" min="1" :max="item.onceLimit" placeholder="购买数量" data-testid="seckill-qty-input" />
                  <Select v-model="payChannel" data-testid="seckill-channel-select">
                    <option v-for="ch in channels" :key="ch.channelCode" :value="ch.channelCode">{{ ch.displayName }}</option>
                    <option v-if="channels.length === 0" value="MOCK_GATEWAY">MOCK_GATEWAY</option>
                  </Select>
                  <IdempotentButton
                    :disabled="item.remainingStock <= 0"
                    :data-testid="`seckill-buy-btn-${item.skuId}`"
                    :action="() => { selectItem(currentDetail!.activity.id, item); return handlePlaceSeckillOrder(currentDetail!.activity.id, item) }"
                  >
                    {{ item.remainingStock > 0 ? '立即秒杀' : '已抢光' }}
                  </IdempotentButton>
                </div>
              </CardContent>
            </Card>
          </div>

          <p v-if="submitError" role="alert" data-testid="seckill-error" class="rounded-xl border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger">
            {{ submitError }}
          </p>
        </CardContent>
      </Card>
    </template>

    <CaptchaModal
      v-model:open="captchaOpen"
      title="秒杀防刷验证"
      description="请输入图形验证码后提交秒杀抢购订单。"
      :error-hint="captchaHint"
      @confirm="handleCaptchaConfirm"
    />
  </div>
</template>

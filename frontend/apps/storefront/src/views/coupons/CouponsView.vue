<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
import { RefreshCw, Ticket } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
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
  MoneyText,
  Pagination,
  Skeleton,
  StatusBadge,
  Tabs,
  TabsContent,
  TabsList,
  TabsTrigger,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  CouponTemplateView,
  UserCouponStatus,
  UserCouponView,
} from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const api = getStorefrontApi()

const activeTab = ref<string>('claim')
const claimError = ref('')
const claimingId = ref<string | null>(null)
const recentlyClaimed = shallowRef<UserCouponView | null>(null)

const tplLoading = ref(true)
const tplError = ref('')
const templates = shallowRef<CouponTemplateView[]>([])
const tplTotal = ref(0)
const tplPage = ref(1)
const tplPageSize = 20

const loading = ref(true)
const errorMessage = ref('')
const statusFilter = ref<'' | UserCouponStatus>('')
const coupons = shallowRef<UserCouponView[]>([])

function fundingLabel(party: UserCouponView['fundingParty']): string {
  switch (party) {
    case 'PLATFORM':
      return '平台出资'
    case 'MERCHANT':
      return '商户出资'
    case 'SHARED':
      return '平台商户联名'
    default:
      return party
  }
}

async function fetchClaimableTemplates() {
  tplLoading.value = true
  tplError.value = ''
  try {
    const res = await api.listCouponTemplates({
      page: tplPage.value,
      pageSize: tplPageSize,
    })
    templates.value = res.items
    tplTotal.value = res.total
  } catch (error) {
    tplError.value = error instanceof Error ? error.message : '加载可领优惠券失败'
  } finally {
    tplLoading.value = false
  }
}

async function fetchMyCoupons() {
  loading.value = true
  errorMessage.value = ''
  try {
    coupons.value = await api.listMyCoupons(statusFilter.value || undefined)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载我的优惠券失败'
  } finally {
    loading.value = false
  }
}

async function handleClaimTemplate(tpl: CouponTemplateView) {
  if (claimingId.value) return
  claimError.value = ''
  claimingId.value = tpl.id
  try {
    const claimed = await api.claimCoupon(tpl.id)
    recentlyClaimed.value = claimed
    toast.success(`成功领取优惠券：${claimed.templateName}`)
    await Promise.all([fetchClaimableTemplates(), fetchMyCoupons()])
  } catch (error) {
    if (error instanceof ApiError) {
      claimError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    claimError.value = error instanceof Error ? error.message : '领取优惠券失败'
  } finally {
    claimingId.value = null
  }
}

function setStatusFilter(next: '' | UserCouponStatus) {
  statusFilter.value = next
  void fetchMyCoupons()
}

onMounted(() => {
  void Promise.all([fetchClaimableTemplates(), fetchMyCoupons()])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">领券中心与我的优惠券</h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          浏览当前可领取的平台通用券与店铺活动券，一键领取并在结算时自动匹配最优分摊。
        </p>
      </div>
      <Button
        type="button"
        variant="outline"
        size="sm"
        @click="() => { void fetchClaimableTemplates(); void fetchMyCoupons() }"
      >
        <RefreshCw class="size-3.5" />
        刷新券包
      </Button>
    </div>

    <Tabs v-model="activeTab" class="space-y-4">
      <TabsList>
        <TabsTrigger value="claim" data-testid="tab-claim-coupon">领券中心</TabsTrigger>
        <TabsTrigger value="mine" data-testid="tab-my-coupons">
          我的优惠券 ({{ coupons.length }})
        </TabsTrigger>
      </TabsList>

      <TabsContent value="claim" class="space-y-4">
        <Card class="rounded-2xl border border-border shadow-panel">
          <CardHeader>
            <CardTitle class="text-base">公开可领优惠券</CardTitle>
            <CardDescription>
              领取后可在「我的优惠券」查看有效期及出资方，并在结算确认页勾选抵扣。
            </CardDescription>
          </CardHeader>
          <CardContent class="space-y-4">
            <div v-if="tplLoading" class="space-y-2">
              <Skeleton class="h-20 w-full rounded-xl" />
              <Skeleton class="h-20 w-full rounded-xl" />
            </div>
            <ErrorState
              v-else-if="tplError"
              :message="tplError"
              @retry="fetchClaimableTemplates"
            />
            <EmptyState
              v-else-if="templates.length === 0"
              title="暂无可领取优惠券"
              description="当前没有正在生效且有剩余配额的公开优惠券活动。"
            />
            <div v-else class="grid gap-3 md:grid-cols-2">
              <div
                v-for="tpl in templates"
                :key="tpl.id"
                :data-testid="`claimable-template-card-${tpl.id}`"
                class="flex flex-col justify-between gap-3 rounded-xl border border-border bg-card p-4"
              >
                <div class="flex items-start justify-between gap-3">
                  <div class="space-y-1">
                    <div class="flex flex-wrap items-center gap-1.5">
                      <span class="text-sm font-semibold text-foreground">{{ tpl.name }}</span>
                      <Badge variant="outline">{{ fundingLabel(tpl.fundingParty) }}</Badge>
                      <Badge variant="neutral">
                        {{ tpl.merchantId && tpl.merchantId !== '0' ? `店铺 #${tpl.merchantId}` : '全平台券' }}
                      </Badge>
                    </div>
                    <p class="font-mono text-[11px] text-muted-foreground">
                      {{ tpl.templateCode }} · 剩余 {{ Math.max(0, tpl.totalQuota - tpl.issuedQty) }} / {{ tpl.totalQuota }} (限领 {{ tpl.perMemberLimit }}/人)
                    </p>
                    <p class="text-[11px] text-muted-foreground">
                      有效期至：<UtcDateTime :value="tpl.validTo" />
                    </p>
                  </div>
                  <div class="text-right shrink-0">
                    <div class="text-lg font-bold text-primary tabular-nums">
                      <template v-if="tpl.discountType === 'FIXED_AMOUNT'">
                        -<MoneyText :cents="tpl.discountValue" class="text-primary" />
                      </template>
                      <template v-else>
                        {{ (tpl.discountValue / 1000).toFixed(1).replace(/\.0$/, '') }}折
                      </template>
                    </div>
                    <div class="text-[11px] text-muted-foreground">
                      满 <MoneyText :cents="tpl.thresholdCents" tone="muted" /> 可用
                    </div>
                  </div>
                </div>
                <div class="flex justify-end">
                  <IdempotentButton
                    type="button"
                    size="sm"
                    :loading="claimingId === tpl.id"
                    :data-testid="`claim-template-btn-${tpl.id}`"
                    :action="() => handleClaimTemplate(tpl)"
                  >
                    <Ticket class="size-4" />
                    立即领取
                  </IdempotentButton>
                </div>
              </div>
            </div>

            <Pagination
              v-if="tplTotal > tplPageSize"
              :page="tplPage"
              :page-size="tplPageSize"
              :total="tplTotal"
              @update:page="(p) => { tplPage = p; void fetchClaimableTemplates() }"
            />

            <p
              v-if="claimError"
              role="alert"
              data-testid="claim-coupon-error"
              class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
            >
              {{ claimError }}
            </p>

            <div
              v-if="recentlyClaimed"
              data-testid="recently-claimed-card"
              class="rounded-xl border border-success/30 bg-success/8 p-4"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div class="space-y-1">
                  <div class="flex items-center gap-2">
                    <span class="text-sm font-semibold text-foreground">{{ recentlyClaimed.templateName }}</span>
                    <Badge variant="success">已领取</Badge>
                    <Badge variant="outline">{{ fundingLabel(recentlyClaimed.fundingParty) }}</Badge>
                  </div>
                  <div class="font-mono text-xs text-muted-foreground">
                    券码：{{ recentlyClaimed.couponNo }}
                  </div>
                </div>
                <div class="text-right">
                  <div class="text-lg font-bold text-primary tabular-nums">
                    <template v-if="recentlyClaimed.discountType === 'FIXED_AMOUNT'">
                      <MoneyText :cents="recentlyClaimed.discountValue" class="text-primary" />
                    </template>
                    <template v-else>
                      减 {{ (recentlyClaimed.discountValue / 100).toFixed(2).replace(/\.00$/, '') }}%
                    </template>
                  </div>
                  <div class="text-[11px] text-muted-foreground">
                    满 <MoneyText :cents="recentlyClaimed.thresholdCents" tone="muted" /> 可用
                  </div>
                </div>
              </div>
              <div class="mt-2 flex flex-wrap gap-2 text-[11px] text-muted-foreground">
                <span>有效期：<UtcDateTime :value="recentlyClaimed.validFrom" /> 至 <UtcDateTime :value="recentlyClaimed.validTo" /></span>
              </div>
            </div>
          </CardContent>
        </Card>
      </TabsContent>

      <TabsContent value="mine" class="space-y-4">
        <div class="flex flex-wrap items-center gap-2">
          <Button
            v-for="opt in [
              { key: '' as const, label: '全部' },
              { key: 'AVAILABLE' as const, label: '可用' },
              { key: 'LOCKED' as const, label: '支付锁定中' },
              { key: 'USED' as const, label: '已使用' },
              { key: 'EXPIRED' as const, label: '已过期' },
            ]"
            :key="opt.key || 'ALL'"
            type="button"
            size="sm"
            :variant="statusFilter === opt.key ? 'default' : 'outline'"
            @click="setStatusFilter(opt.key)"
          >
            {{ opt.label }}
          </Button>
        </div>

        <div v-if="loading" class="grid gap-3 sm:grid-cols-2">
          <Skeleton v-for="n in 4" :key="n" class="h-32 w-full rounded-2xl" />
        </div>

        <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchMyCoupons" />

        <EmptyState
          v-else-if="coupons.length === 0"
          title="暂无优惠券"
          description="前往「领券中心」输入券模板 ID 领取，或到 B2C 积分中心兑换自营券。"
        />

        <div v-else class="grid gap-3 sm:grid-cols-2">
          <Card
            v-for="c in coupons"
            :key="c.id"
            :data-testid="`my-coupon-${c.couponNo}`"
            class="rounded-2xl border border-border shadow-panel"
          >
            <CardContent class="flex items-center justify-between gap-4 p-4">
              <div class="min-w-0 space-y-1.5">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="truncate text-sm font-semibold text-foreground">{{ c.templateName }}</span>
                  <StatusBadge :status="c.status" />
                </div>
                <div class="flex flex-wrap items-center gap-1.5 text-[11px]">
                  <Badge variant="outline">{{ fundingLabel(c.fundingParty) }}</Badge>
                  <Badge variant="neutral">
                    {{ c.merchantId === '0' ? '全平台通用' : c.merchantId === '1' ? '自营可用' : `商户 #${c.merchantId}` }}
                  </Badge>
                </div>
                <div class="font-mono text-[11px] text-muted-foreground">券码：{{ c.couponNo }}</div>
                <div class="text-[11px] text-muted-foreground">
                  <UtcDateTime :value="c.validFrom" :include-seconds="false" /> ~ <UtcDateTime :value="c.validTo" :include-seconds="false" />
                </div>
              </div>
              <div class="shrink-0 text-right">
                <div class="text-xl font-bold text-primary tabular-nums">
                  <template v-if="c.discountType === 'FIXED_AMOUNT'">
                    <MoneyText :cents="c.discountValue" class="text-primary" />
                  </template>
                  <template v-else>
                    -{{ (c.discountValue / 100).toFixed(2).replace(/\.00$/, '') }}%
                  </template>
                </div>
                <div class="text-[11px] text-muted-foreground">
                  满 <MoneyText :cents="c.thresholdCents" tone="muted" />
                </div>
              </div>
            </CardContent>
          </Card>
        </div>
      </TabsContent>
    </Tabs>
  </div>
</template>

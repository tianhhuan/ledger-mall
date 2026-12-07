<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { Copy, Link2, RefreshCw, Share2 } from '@lucide/vue'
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
  Input,
  MoneyText,
  Pagination,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { DistributionOrderView, DistributorView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const api = getStorefrontApi()

const loading = ref(true)
const errorMessage = ref('')
const profile = shallowRef<DistributorView | null>(null)
const orders = shallowRef<DistributionOrderView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 10

const inviteCodeInput = ref('')
const bindError = ref('')

async function fetchAll() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [prof, ordPage] = await Promise.all([
      api.getMyDistributionProfile(),
      api.listMyDistributionOrders({ page: page.value, pageSize }),
    ])
    profile.value = prof
    orders.value = ordPage.items
    total.value = ordPage.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载分销中心失败'
  } finally {
    loading.value = false
  }
}

async function handleBindReferrer() {
  bindError.value = ''
  if (!inviteCodeInput.value.trim()) {
    bindError.value = '请输入推荐人的邀请码'
    return
  }
  try {
    profile.value = await api.bindDistributorReferrer({
      inviteCode: inviteCodeInput.value.trim(),
    })
    inviteCodeInput.value = ''
    toast.success('推荐关系绑定成功')
  } catch (error) {
    if (error instanceof ApiError) {
      bindError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    bindError.value = error instanceof Error ? error.message : '绑定失败'
  }
}

const inviteShareUrl = computed(() => {
  if (!profile.value?.inviteCode) return ''
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  return `${origin}/?inviteCode=${encodeURIComponent(profile.value.inviteCode)}`
})

function copyInviteCode() {
  if (!profile.value?.inviteCode) return
  if (typeof navigator !== 'undefined' && navigator.clipboard) {
    void navigator.clipboard.writeText(profile.value.inviteCode)
  }
  toast.success(`已复制邀请码 ${profile.value.inviteCode}`)
}

function copyInviteLink() {
  if (!inviteShareUrl.value) return
  if (typeof navigator !== 'undefined' && navigator.clipboard) {
    void navigator.clipboard.writeText(inviteShareUrl.value)
  }
  toast.success('已复制分销推广链接')
}

onMounted(() => {
  void fetchAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Share2 class="size-5 text-primary" />
          <span>推广与二级分销中心</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          查看专属邀请码、绑定上级推荐人，追踪二级分销冻结期与解冻可用佣金账本。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="fetchAll">
        <RefreshCw class="mr-1.5 size-3.5" /> 刷新
      </Button>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-36 w-full rounded-2xl" />
      <Skeleton class="h-56 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchAll" />
    <template v-else-if="profile">
      <!-- KPI Grid -->
      <div class="grid gap-4 sm:grid-cols-4">
        <Card class="rounded-2xl border border-border">
          <CardHeader class="pb-1">
            <CardDescription>我的专属邀请码</CardDescription>
            <CardTitle class="flex items-center justify-between font-mono text-lg" data-testid="my-invite-code">
              <span>{{ profile.inviteCode }}</span>
              <Button type="button" variant="ghost" size="icon" @click="copyInviteCode">
                <Copy class="size-4" />
              </Button>
            </CardTitle>
          </CardHeader>
        </Card>
        <Card class="rounded-2xl border border-border">
          <CardHeader class="pb-1">
            <CardDescription>累计返佣</CardDescription>
            <CardTitle><MoneyText :cents="profile.totalCommissionCents" class="text-xl" /></CardTitle>
          </CardHeader>
        </Card>
        <Card class="rounded-2xl border border-border">
          <CardHeader class="pb-1">
            <CardDescription>冻结中（T+N Hold）</CardDescription>
            <CardTitle><MoneyText :cents="profile.frozenCommissionCents" class="text-xl text-warning" /></CardTitle>
          </CardHeader>
        </Card>
        <Card class="rounded-2xl border border-border">
          <CardHeader class="pb-1">
            <CardDescription>已解冻可用佣金</CardDescription>
            <CardTitle>
              <MoneyText
                :cents="profile.ledgerAvailableCents ?? profile.availableCommissionCents"
                data-testid="my-available-commission"
                class="text-xl text-primary"
              />
            </CardTitle>
          </CardHeader>
        </Card>
      </div>

      <!-- Mobile-friendly Distribution Share Poster Card -->
      <Card class="rounded-2xl border border-primary/25 bg-gradient-to-br from-primary/5 via-card to-accent/20 shadow-panel" data-testid="distribution-share-card">
        <CardContent class="flex flex-col gap-4 p-5 sm:flex-row sm:items-center sm:justify-between">
          <div class="space-y-1.5 min-w-0">
            <div class="flex items-center gap-2">
              <Badge variant="default" class="text-[10px]">专属推广海报卡片</Badge>
              <span class="font-mono text-xs font-semibold text-primary">{{ profile.inviteCode }}</span>
            </div>
            <p class="text-sm font-semibold text-foreground">
              分享专属链接邀请好友下单，自动绑定上下级分销关系
            </p>
            <div
              class="rounded-lg border border-border bg-card/80 px-3 py-1.5 font-mono text-[11px] break-all text-muted-foreground"
              data-testid="distribution-share-url"
            >
              {{ inviteShareUrl }}
            </div>
          </div>
          <Button
            type="button"
            class="shrink-0"
            data-testid="copy-invite-link-btn"
            @click="copyInviteLink"
          >
            <Copy class="size-4" />
            复制推广链接
          </Button>
        </CardContent>
      </Card>

      <!-- Bind Referrer Card -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <Link2 class="size-4 text-primary" />
            <span>推荐关系信息</span>
          </CardTitle>
        </CardHeader>
        <CardContent>
          <div v-if="profile.parentMemberId" class="flex flex-wrap items-center gap-3 text-xs">
            <Badge variant="outline">已绑定一级推荐人 #{{ profile.parentMemberId }}</Badge>
            <Badge v-if="profile.grandparentMemberId" variant="outline">
              二级推荐人 #{{ profile.grandparentMemberId }}
            </Badge>
            <span class="text-muted-foreground">推荐关系不可篡改或自推成环。</span>
          </div>
          <div v-else class="flex flex-wrap items-center gap-2">
            <Input
              v-model="inviteCodeInput"
              placeholder="输入推荐人邀请码，例如 INV..."
              class="max-w-xs"
              data-testid="bind-invite-code-input"
            />
            <IdempotentButton data-testid="bind-invite-code-btn" :action="handleBindReferrer">
              绑定推荐人
            </IdempotentButton>
            <span v-if="bindError" class="text-xs text-danger" data-testid="bind-invite-error">{{ bindError }}</span>
          </div>
        </CardContent>
      </Card>

      <!-- Distribution Commission Orders -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">我的返佣明细 ({{ total }})</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <EmptyState v-if="orders.length === 0" title="暂无佣金收益记录" description="邀请好友下单并确认收货后，佣金将进入 T+N 账本冻结期。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>订单号</TableHead>
                <TableHead>层级</TableHead>
                <TableHead>计佣基数 / 比例</TableHead>
                <TableHead>佣金金额</TableHead>
                <TableHead>状态 / 预计解冻</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="o in orders" :key="o.id">
                <TableCell class="font-mono text-xs">{{ o.orderNo }}</TableCell>
                <TableCell><Badge variant="outline">L{{ o.level }}</Badge></TableCell>
                <TableCell class="text-xs tabular-nums">
                  <MoneyText :cents="o.commissionBaseCents" /> · {{ o.commissionBps }} bps
                </TableCell>
                <TableCell><MoneyText :cents="o.commissionCents" class="font-semibold text-primary" /></TableCell>
                <TableCell class="space-x-2 text-xs">
                  <StatusBadge :status="o.status" />
                  <UtcDateTime :value="o.freezeUntil" class="text-muted-foreground" />
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <div class="p-4">
            <Pagination v-model:page="page" :total="total" :page-size="pageSize" @update:page="fetchAll" />
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>

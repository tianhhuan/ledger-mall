<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { RefreshCw, Share2 } from '@lucide/vue'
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
  Select,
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
import type {
  DistributionOrderStatus,
  DistributionOrderView,
  DistributorView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:distribution:write'))
const loading = ref(true)
const errorMessage = ref('')

const configForm = reactive({
  enabled: true,
  level1Bps: '500',
  level2Bps: '200',
  freezeDays: '7',
})

const distributors = shallowRef<DistributorView[]>([])
const distTotal = ref(0)
const distPage = ref(1)

const orders = shallowRef<DistributionOrderView[]>([])
const orderTotal = ref(0)
const orderPage = ref(1)
const orderStatusFilter = ref('')

const orderStatusOptions = [
  { label: '全部状态', value: '' },
  { label: '冻结中 FROZEN', value: 'FROZEN' },
  { label: '已解冻入账 SETTLED', value: 'SETTLED' },
  { label: '售后回退 RELEASED', value: 'RELEASED' },
]

async function fetchAll() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [cfg, distRes, orderRes] = await Promise.all([
      api.getDistributionConfig(),
      api.listDistributors({ page: distPage.value, pageSize: 10 }),
      api.listDistributionOrders({
        status: (orderStatusFilter.value || undefined) as DistributionOrderStatus | undefined,
        page: orderPage.value,
        pageSize: 10,
      }),
    ])
    configForm.enabled = cfg.enabled
    configForm.level1Bps = String(cfg.level1Bps)
    configForm.level2Bps = String(cfg.level2Bps)
    configForm.freezeDays = String(cfg.freezeDays)
    distributors.value = distRes.items
    distTotal.value = distRes.total
    orders.value = orderRes.items
    orderTotal.value = orderRes.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载分销数据失败'
  } finally {
    loading.value = false
  }
}

async function handleSaveConfig() {
  try {
    await api.updateDistributionConfig({
      enabled: configForm.enabled,
      level1Bps: Number(configForm.level1Bps),
      level2Bps: Number(configForm.level2Bps),
      freezeDays: Number(configForm.freezeDays),
    })
    toast.success('二级分销配置已更新')
    await fetchAll()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存分销配置失败')
  }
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
          <span>二级分销佣金与冻结解冻台</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          复用 ledger_hold 进行 T+N 佣金冻结：冻结期内售后全额退款直接释放 hold；解冻后退货由平台兜底不逆向追回分销员收益。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="fetchAll">
        <RefreshCw class="mr-1.5 size-3.5" /> 刷新
      </Button>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-40 w-full rounded-2xl" />
      <Skeleton class="h-56 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchAll" />
    <template v-else>
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">全局分销规则配置</CardTitle>
          <CardDescription>严格限制仅最多 2 级推广返佣（bps，100 bps = 1%），秒杀订单不计佣。</CardDescription>
        </CardHeader>
        <CardContent class="grid gap-4 sm:grid-cols-5">
          <div class="flex items-center gap-2 pt-5">
            <input
              id="dist-enabled"
              v-model="configForm.enabled"
              type="checkbox"
              :disabled="!canWrite"
              class="size-4 rounded border-border"
              data-testid="dist-enabled-checkbox"
            />
            <label for="dist-enabled" class="text-xs font-medium">启用二级分销</label>
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">一级直推佣金 (bps)</label>
            <Input v-model="configForm.level1Bps" type="number" min="0" max="5000" :disabled="!canWrite" data-testid="dist-l1-bps" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">二级间推佣金 (bps)</label>
            <Input v-model="configForm.level2Bps" type="number" min="0" max="5000" :disabled="!canWrite" data-testid="dist-l2-bps" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">账本冻结天数 (T+N)</label>
            <Input v-model="configForm.freezeDays" type="number" min="0" max="90" :disabled="!canWrite" data-testid="dist-freeze-days" />
          </div>
          <div class="flex items-end">
            <IdempotentButton v-if="canWrite" class="w-full" data-testid="dist-save-btn" :action="handleSaveConfig">
              保存规则
            </IdempotentButton>
          </div>
        </CardContent>
      </Card>

      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">分销员关系与可提现账本概览 ({{ distTotal }})</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <EmptyState v-if="distributors.length === 0" title="暂无分销员记录" description="会员绑定推荐人后将自动生成邀请码并展示在此。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>会员 ID</TableHead>
                <TableHead>邀请码</TableHead>
                <TableHead>上级 / 上上级</TableHead>
                <TableHead>累计 / 冻结 / 可用佣金</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="d in distributors" :key="d.id">
                <TableCell class="font-mono text-xs">#{{ d.memberId }}</TableCell>
                <TableCell class="font-mono text-xs font-semibold">{{ d.inviteCode }}</TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  L1: {{ d.parentMemberId || '-' }} · L2: {{ d.grandparentMemberId || '-' }}
                </TableCell>
                <TableCell class="text-xs tabular-nums">
                  累计 <MoneyText :cents="d.totalCommissionCents" /> ·
                  冻结 <MoneyText :cents="d.frozenCommissionCents" /> ·
                  可用 <MoneyText :cents="d.availableCommissionCents" class="font-semibold text-primary" />
                </TableCell>
                <TableCell><StatusBadge :status="d.status" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader class="flex flex-row items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">分销佣金流水 ({{ orderTotal }})</CardTitle>
          </div>
          <Select v-model="orderStatusFilter" :options="orderStatusOptions" class="w-44" @change="orderPage = 1; fetchAll()" />
        </CardHeader>
        <CardContent class="p-0">
          <EmptyState v-if="orders.length === 0" title="暂无佣金订单" description="非秒杀订单确认收货后将生成冻结佣金单与 Hold。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>订单号</TableHead>
                <TableHead>层级 / 受益会员</TableHead>
                <TableHead>计算基数 / 比例</TableHead>
                <TableHead>佣金金额</TableHead>
                <TableHead>Hold ID / 解冻时间</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="o in orders" :key="o.id">
                <TableCell class="font-mono text-xs">{{ o.orderNo }}</TableCell>
                <TableCell class="text-xs">
                  <Badge variant="outline">L{{ o.level }}</Badge> #{{ o.beneficiaryMemberId }}
                </TableCell>
                <TableCell class="text-xs tabular-nums">
                  <MoneyText :cents="o.commissionBaseCents" /> × {{ o.commissionBps }} bps
                </TableCell>
                <TableCell><MoneyText :cents="o.commissionCents" class="font-semibold text-primary" /></TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  Hold #{{ o.ledgerHoldId }} · <UtcDateTime :value="o.freezeUntil" />
                </TableCell>
                <TableCell><StatusBadge :status="o.status" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <div class="p-4">
            <Pagination v-model:page="orderPage" :total="orderTotal" :page-size="10" @update:page="fetchAll" />
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>

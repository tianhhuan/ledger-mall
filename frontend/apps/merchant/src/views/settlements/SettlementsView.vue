<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { CheckCircle2, Download, Eye, ReceiptText, RefreshCw } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  ConfirmDialog,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
  ErrorState,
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
import type { SettlementDetailView, SettlementStatus } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const settlements = shallowRef<SettlementDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | SettlementStatus,
})

const drawerOpen = ref(false)
const selected = shallowRef<SettlementDetailView | null>(null)

const confirmOpen = ref(false)
const confirmTarget = shallowRef<SettlementDetailView | null>(null)

async function fetchSettlements() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listSettlements({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
    })
    settlements.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载结算对账单失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchSettlements()
}

function openDetail(item: SettlementDetailView) {
  selected.value = item
  drawerOpen.value = true
}

function triggerConfirm(item: SettlementDetailView) {
  confirmTarget.value = item
  confirmOpen.value = true
}

async function executeConfirm() {
  if (!confirmTarget.value) return
  const no = confirmTarget.value.settlement.settlementNo
  try {
    const updated = await api.confirmSettlement(no)
    if (selected.value?.settlement.settlementNo === no) {
      selected.value = updated
    }
    toast.success(`结算单 ${no} 已确认（CONFIRMED），可前往提现台绑定发起提现`)
    await fetchSettlements()
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}

const exportingCsv = ref(false)

async function handleExportSettlementsCsv() {
  if (exportingCsv.value) return
  exportingCsv.value = true
  try {
    const res = await api.exportSettlementsCsv({
      status: filters.status || undefined,
    })
    toast.success(`已导出 ${res.filename}`)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '导出结算单 CSV 失败')
  } finally {
    exportingCsv.value = false
  }
}

onMounted(() => {
  void fetchSettlements()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">结算对账单</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          查看平台按账期生成的结算单与明细分摊；对 GENERATED 状态确认对账后即可绑定发起提现。
        </p>
      </div>

      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="exportingCsv"
          data-testid="merchant-export-settlements-csv-btn"
          @click="handleExportSettlementsCsv"
        >
          <Download class="size-4" />
          {{ exportingCsv ? '导出中...' : '导出结算单 CSV' }}
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchSettlements">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新对账单
        </Button>
      </div>
    </div>

    <Card>
      <CardContent class="flex flex-wrap items-center gap-3 p-4">
        <Select
          v-model="filters.status"
          class="w-56"
          data-testid="filter-settlement-status"
          :options="[
            { label: '全部结算状态', value: '' },
            { label: '已生成待确认 (GENERATED)', value: 'GENERATED' },
            { label: '商户已确认 (CONFIRMED)', value: 'CONFIRMED' },
            { label: '提现打款中 (PAYOUT_PENDING)', value: 'PAYOUT_PENDING' },
            { label: '已打款完成 (PAID)', value: 'PAID' },
            { label: '已取消 (CANCELLED)', value: 'CANCELLED' },
          ]"
        />
        <Button type="button" @click="applyFilters">筛选</Button>
      </CardContent>
    </Card>

    <Card>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-3 p-6">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <div v-else-if="errorMessage" class="p-6">
          <ErrorState :message="errorMessage" @retry="fetchSettlements" />
        </div>
        <div v-else-if="settlements.length === 0" class="p-6">
          <EmptyState title="暂无结算对账单" description="平台生成商户账期结算单后将在此展示" :icon="ReceiptText" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>结算单号</TableHead>
              <TableHead>账期范围（UTC）</TableHead>
              <TableHead>单据数</TableHead>
              <TableHead>订单毛基数</TableHead>
              <TableHead>平台佣金</TableHead>
              <TableHead>售后扣回</TableHead>
              <TableHead>结算净额</TableHead>
              <TableHead>账本快照</TableHead>
              <TableHead>状态</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="row in settlements"
              :key="row.settlement.id"
              :data-testid="`settlement-row-${row.settlement.settlementNo}`"
            >
              <TableCell class="font-mono text-xs font-semibold">
                {{ row.settlement.settlementNo }}
              </TableCell>
              <TableCell class="text-xs">
                <div><UtcDateTime :value="row.settlement.periodStart" /></div>
                <div class="text-muted-foreground">~ <UtcDateTime :value="row.settlement.periodEnd" /></div>
              </TableCell>
              <TableCell class="text-xs tabular-nums">
                订单 {{ row.settlement.orderCount }} / 售后 {{ row.settlement.afterSaleCount }}
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="row.settlement.grossOrderAmountCents" />
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="row.settlement.commissionCents" tone="muted" />
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="row.settlement.refundClawbackCents" tone="negative" />
              </TableCell>
              <TableCell class="text-xs font-semibold">
                <MoneyText :cents="row.settlement.netSettlementCents" tone="positive" />
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="row.settlement.ledgerBalanceSnapshotCents" />
              </TableCell>
              <TableCell>
                <StatusBadge
                  :status="row.settlement.status"
                  :data-testid="`settlement-status-${row.settlement.settlementNo}`"
                />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-2">
                  <Button
                    v-if="row.settlement.status === 'GENERATED'"
                    type="button"
                    size="sm"
                    :data-testid="`confirm-settlement-${row.settlement.settlementNo}`"
                    @click="triggerConfirm(row)"
                  >
                    <CheckCircle2 class="size-3.5" />
                    确认结算单
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`detail-settlement-${row.settlement.settlementNo}`"
                    @click="openDetail(row)"
                  >
                    <Eye class="size-3.5" />
                    明细 ({{ row.items.length }})
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Pagination
      v-if="total > pageSize"
      v-model:page="page"
      :total="total"
      :page-size="pageSize"
      @update:page="fetchSettlements"
    />

    <!-- Detail Drawer -->
    <Drawer v-model:open="drawerOpen">
      <DrawerContent class="max-w-2xl">
        <DrawerHeader>
          <DrawerTitle>结算单明细 · {{ selected?.settlement.settlementNo }}</DrawerTitle>
          <DrawerDescription>
            账期单据核对与净额构成
          </DrawerDescription>
        </DrawerHeader>
        <DrawerBody v-if="selected" class="space-y-4">
          <div class="grid grid-cols-2 gap-3 rounded-xl border border-border p-4 text-xs sm:grid-cols-3">
            <div>
              <p class="text-muted-foreground">结算状态</p>
              <div class="mt-1"><StatusBadge :status="selected.settlement.status" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">结算净额</p>
              <p class="mt-1 text-sm font-semibold">
                <MoneyText :cents="selected.settlement.netSettlementCents" tone="positive" />
              </p>
            </div>
            <div>
              <p class="text-muted-foreground">关联提现单</p>
              <p class="mt-1 font-mono">{{ selected.settlement.withdrawalNo || '未绑定' }}</p>
            </div>
          </div>

          <div v-if="selected.settlement.status === 'GENERATED'" class="flex justify-end">
            <Button type="button" @click="triggerConfirm(selected)">
              <CheckCircle2 class="size-4" />
              确认结算单
            </Button>
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold text-foreground">结算明细项（{{ selected.items.length }}）</h3>
            <div class="space-y-2">
              <div
                v-for="item in selected.items"
                :key="item.id"
                class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border p-3 text-xs"
              >
                <div>
                  <div class="flex items-center gap-2">
                    <Badge :variant="item.itemType === 'ORDER' ? 'info' : 'warning'">
                      {{ item.itemType }}
                    </Badge>
                    <span class="font-mono font-semibold">{{ item.bizNo }}</span>
                  </div>
                  <p class="mt-1 text-muted-foreground">
                    订单 {{ item.orderNo }} · <UtcDateTime :value="item.bizSettledAt" />
                  </p>
                </div>
                <div class="text-right">
                  <p class="font-semibold">
                    净影响：<MoneyText :cents="item.netImpactCents" tone="auto" show-plus />
                  </p>
                  <p class="text-muted-foreground">
                    毛额 <MoneyText :cents="item.grossAmountCents" /> · 佣金 <MoneyText :cents="item.commissionCents" />
                  </p>
                </div>
              </div>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <ConfirmDialog
      v-model:open="confirmOpen"
      title="确认商户结算对账单"
      :description="`确认结算单 ${confirmTarget?.settlement.settlementNo ?? ''} 的订单毛基数、佣金与售后扣回明细无误？确认后状态将推进至 CONFIRMED，方可绑定发起提现。`"
      confirm-text="确认结算单"
      :on-confirm="executeConfirm"
    />
  </div>
</template>

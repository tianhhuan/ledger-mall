<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { AlertTriangle, CheckCircle2, RefreshCw, RotateCcw, Wallet, XCircle } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
  ErrorState,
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
import {
  createB2b2cAdminApi,
  type WithdrawalDetailView,
  type WithdrawalStatus,
} from '@/api/b2b2cApi'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const b2b2cApi = createB2b2cAdminApi()

const loading = ref(true)
const errorMessage = ref('')
const list = shallowRef<WithdrawalDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | WithdrawalStatus,
  merchantId: '',
})

const canPayout = computed(() => auth.hasPermission('mall:settlement:payout'))

const drawerOpen = ref(false)
const selected = shallowRef<WithdrawalDetailView | null>(null)

const syncLoading = ref(false)
const confirmOpen = ref(false)
const confirmMode = ref<'approve' | 'retry' | 'reject' | 'close-failed'>('approve')

const confirmMeta = computed(() => {
  switch (confirmMode.value) {
    case 'approve':
      return {
        title: '审核通过并执行打款',
        description: '将进入两阶段非阻塞打款流程；若外部打款通道失败，账本 Hold 将继续保持锁定以防双提。',
        tone: 'default' as const,
        reasonRequired: false,
        confirmText: '确认通过并打款',
      }
    case 'retry':
      return {
        title: '重试外部打款通道',
        description: '对处于 PAYOUT_FAILED 状态的提现单重新发起打款执行，成功将释放 Hold 并扣除账本余额。',
        tone: 'warning' as const,
        reasonRequired: false,
        confirmText: '确认重试打款',
      }
    case 'reject':
      return {
        title: '驳回提现申请并释放冻结',
        description: '驳回后将立即释放对应的账本 Hold 金额，余额返回商户可提现账户。',
        tone: 'danger' as const,
        reasonRequired: true,
        confirmText: '确认驳回并解冻',
      }
    case 'close-failed':
      return {
        title: '人工关单并释放冻结 Hold',
        description: '请确认已在外部通道核实该笔未出款，关单后将标记为 FAILED 并释放账本 Hold。',
        tone: 'danger' as const,
        reasonRequired: true,
        confirmText: '确认人工关单并解冻',
      }
  }
})

async function fetchWithdrawals() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await b2b2cApi.listWithdrawals({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      merchantId: filters.merchantId.trim() || undefined,
    })
    list.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载提现单列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchWithdrawals()
}

function resetFilters() {
  filters.status = ''
  filters.merchantId = ''
  page.value = 1
  void fetchWithdrawals()
}

function openDrawer(item: WithdrawalDetailView) {
  selected.value = item
  drawerOpen.value = true
}

async function handleSyncPayout() {
  if (!selected.value) return
  const no = selected.value.withdrawal.withdrawalNo
  syncLoading.value = true
  try {
    const updated = await b2b2cApi.syncWithdrawalPayout(no)
    selected.value = updated
    if (updated.withdrawal.status === 'PAID') {
      toast.success(`提现单 ${no} 查单同步成功：已打款（PAID）`)
    } else if (updated.withdrawal.status === 'PAYOUT_FAILED') {
      toast.warning(`提现单 ${no} 查单返回通道失败（PAYOUT_FAILED），Hold 继续锁定`)
    } else {
      toast.info(`提现单 ${no} 同步完成，当前状态：${updated.withdrawal.status} (${updated.withdrawal.payoutOutcomeStatus ?? 'PENDING'})`)
    }
    await fetchWithdrawals()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '主动查单同步失败')
  } finally {
    syncLoading.value = false
  }
}

function triggerConfirm(mode: 'approve' | 'retry' | 'reject' | 'close-failed') {
  confirmMode.value = mode
  confirmOpen.value = true
}

async function executeAction(reason: string) {
  if (!selected.value) return
  const no = selected.value.withdrawal.withdrawalNo
  try {
    let updated: WithdrawalDetailView
    if (confirmMode.value === 'approve' || confirmMode.value === 'retry') {
      updated = await b2b2cApi.approveWithdrawalPayout(no, { remark: reason || null })
      selected.value = updated
      if (updated.withdrawal.status === 'PAID') {
        toast.success(`提现单 ${no} 打款成功（PAID）`)
      } else if (updated.withdrawal.status === 'PAYOUT_FAILED') {
        toast.warning(`提现单 ${no} 外部打款失败（PAYOUT_FAILED），账本 Hold 已保留锁定`)
      } else {
        toast.info(`提现单 ${no} 当前状态：${updated.withdrawal.status}`)
      }
    } else {
      updated = await b2b2cApi.rejectWithdrawal(no, { remark: reason || null })
      selected.value = updated
      toast.success(`提现单 ${no} 已关闭并释放账本冻结（${updated.withdrawal.status}）`)
    }
    await fetchWithdrawals()
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}

onMounted(() => {
  void fetchWithdrawals()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">两阶段提现审核与打款台</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          审核商户提现申请并执行两阶段非阻塞打款；通道失败时严格保持账本 Hold 锁定以防止双提。
        </p>
      </div>

      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchWithdrawals">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新列表
      </Button>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-3">
        <Select
          v-model="filters.status"
          :options="[
            { label: '全部提现状态', value: '' },
            { label: '待审核 (PENDING_APPROVAL)', value: 'PENDING_APPROVAL' },
            { label: '打款处理中 (PAYING)', value: 'PAYING' },
            { label: '待收款方确认 (WAIT_USER_CONFIRM)', value: 'WAIT_USER_CONFIRM' },
            { label: '已打款 (PAID)', value: 'PAID' },
            { label: '打款通道失败 (PAYOUT_FAILED)', value: 'PAYOUT_FAILED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
            { label: '已取消 (CANCELLED)', value: 'CANCELLED' },
            { label: '人工关单失败 (FAILED)', value: 'FAILED' },
          ]"
        />
        <Input v-model="filters.merchantId" placeholder="商户 ID (可选)" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchWithdrawals" />

    <Card v-else>
      <CardHeader>
        <CardTitle>商户提现单列表</CardTitle>
        <CardDescription>共 {{ total }} 笔提现记录</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="list.length === 0" class="p-5">
          <EmptyState
            title="暂无商户提现单"
            description="当商户发起结算提现申请后，提现记录与审批打款动作将显示在此处。"
          >
            <template #icon>
              <Wallet class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>提现单号 / 商户</TableHead>
                <TableHead class="text-right">提现金额</TableHead>
                <TableHead>收款银行与脱敏卡号</TableHead>
                <TableHead>关联结算单</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>申请时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow
                v-for="item in list"
                :key="item.withdrawal.id"
                :data-testid="`withdrawal-row-${item.withdrawal.withdrawalNo}`"
              >
                <TableCell>
                  <p class="font-mono text-xs font-medium text-foreground">{{ item.withdrawal.withdrawalNo }}</p>
                  <p class="font-mono text-[11px] text-muted-foreground">商户 {{ item.withdrawal.merchantId }}</p>
                </TableCell>
                <TableCell class="text-right font-semibold">
                  <MoneyText :cents="item.withdrawal.amountCents" />
                </TableCell>
                <TableCell>
                  <p class="text-xs text-foreground">{{ item.withdrawal.bankName }}</p>
                  <p class="font-mono text-[11px] text-muted-foreground">{{ item.withdrawal.bankAccountMasked }}</p>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">
                  {{ item.withdrawal.settlementNo || '余额提现' }}
                </TableCell>
                <TableCell>
                  <StatusBadge :status="item.withdrawal.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="item.withdrawal.createdAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    class="h-8 px-2.5 text-xs"
                    :data-testid="`inspect-withdrawal-${item.withdrawal.withdrawalNo}`"
                    @click="openDrawer(item)"
                  >
                    审核与详情
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <Pagination
          v-model:page="page"
          :page-size="pageSize"
          :total="total"
          :disabled="loading"
          @change="fetchWithdrawals"
        />
      </CardContent>
    </Card>

    <!-- Withdrawal Detail & Action Drawer -->
    <Drawer v-model:open="drawerOpen">
      <DrawerContent size="xl">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            提现单详情 · {{ selected?.withdrawal.withdrawalNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            脱敏收款账户、账本 Hold 锁信息与状态审计日志（mall_merchant_withdrawal_log）
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody v-if="selected" class="space-y-5">
          <!-- PAYING UNKNOWN / WAIT_USER_CONFIRM banners -->
          <div
            v-if="
              selected.withdrawal.status === 'PAYING' &&
              selected.withdrawal.payoutOutcomeStatus === 'UNKNOWN'
            "
            role="alert"
            data-testid="payout-unknown-banner"
            class="flex items-start gap-3 rounded-xl border border-warning/40 bg-warning/10 p-4 text-sm text-warning"
          >
            <AlertTriangle class="mt-0.5 size-5 shrink-0" />
            <div class="space-y-1">
              <p class="font-semibold">
                打款结果未知 (UNKNOWN)，保持 PAYING 锁单状态，严禁重新生成新 payoutRequestNo
              </p>
              <p class="text-xs opacity-90">
                请点击右侧「使用原单号查单同步」或等待巡检补偿器基于原 payoutRequestNo (
                {{ selected.withdrawal.payoutRequestNo }}
                ) 主动查询收敛。
              </p>
            </div>
          </div>

          <div
            v-else-if="selected.withdrawal.status === 'WAIT_USER_CONFIRM'"
            role="status"
            data-testid="payout-wait-confirm-banner"
            class="flex items-start gap-3 rounded-xl border border-info/40 bg-info/10 p-4 text-sm text-foreground"
          >
            <AlertTriangle class="mt-0.5 size-5 shrink-0 text-info" />
            <div class="space-y-1">
              <p class="font-semibold">等待微信收款方确认收款（WAIT_USER_CONFIRM）</p>
              <p class="text-xs text-muted-foreground">
                账本 Hold 继续保持锁定，待收款方确认后由异步 Webhook 或查单同步自动完成结算（PAID）。
              </p>
            </div>
          </div>

          <!-- PAYOUT_FAILED prominent warning banner -->
          <div
            v-if="selected.withdrawal.status === 'PAYOUT_FAILED'"
            role="alert"
            data-testid="payout-failed-banner"
            class="flex items-start gap-3 rounded-xl border border-danger/40 bg-danger/10 p-4 text-sm text-danger"
          >
            <AlertTriangle class="mt-0.5 size-5 shrink-0" />
            <div class="space-y-1">
              <p class="font-semibold">外部打款通道失败，账本 Hold 仍保持锁定以防双提</p>
              <p class="text-xs opacity-90">
                失败原因：{{ selected.withdrawal.failedReason || '外部网关返回异常' }}。仅允许通过「重试打款」再次尝试出款，或核实后「人工关单并释放冻结」。
              </p>
            </div>
          </div>

          <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-4">
            <div class="flex items-center gap-2.5">
              <StatusBadge :status="selected.withdrawal.status" />
              <span class="text-lg font-semibold">
                <MoneyText :cents="selected.withdrawal.amountCents" />
              </span>
            </div>

            <!-- Strict State-Driven Actions -->
            <div v-if="canPayout" class="flex flex-wrap items-center gap-2">
              <template v-if="selected.withdrawal.status === 'PENDING_APPROVAL'">
                <Button
                  type="button"
                  size="sm"
                  data-testid="withdrawal-approve-btn"
                  @click="triggerConfirm('approve')"
                >
                  <CheckCircle2 class="size-3.5" />
                  审核通过并打款
                </Button>
                <Button
                  type="button"
                  variant="destructive"
                  size="sm"
                  data-testid="withdrawal-reject-btn"
                  @click="triggerConfirm('reject')"
                >
                  <XCircle class="size-3.5" />
                  驳回并释放冻结
                </Button>
              </template>

              <template v-else-if="selected.withdrawal.status === 'PAYING' || selected.withdrawal.status === 'WAIT_USER_CONFIRM'">
                <Button
                  type="button"
                  size="sm"
                  :disabled="syncLoading"
                  data-testid="withdrawal-sync-payout-btn"
                  @click="handleSyncPayout"
                >
                  <RefreshCw class="size-3.5" :class="{ 'animate-spin': syncLoading }" />
                  使用原单号查单同步
                </Button>
              </template>

              <template v-else-if="selected.withdrawal.status === 'PAYOUT_FAILED'">
                <Button
                  type="button"
                  size="sm"
                  data-testid="withdrawal-retry-btn"
                  @click="triggerConfirm('retry')"
                >
                  <RotateCcw class="size-3.5" />
                  重试打款
                </Button>
                <Button
                  type="button"
                  variant="destructive"
                  size="sm"
                  data-testid="withdrawal-close-failed-btn"
                  @click="triggerConfirm('close-failed')"
                >
                  <XCircle class="size-3.5" />
                  人工关单并释放冻结
                </Button>
              </template>
            </div>
          </div>

          <div class="grid gap-3 rounded-xl border border-border p-4 text-xs sm:grid-cols-2">
            <div>
              <span class="text-muted-foreground">商户 ID</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">{{ selected.withdrawal.merchantId }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">关联结算单</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">
                {{ selected.withdrawal.settlementNo || '余额直接提现' }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">收款银行 / 户名</span>
              <p class="mt-0.5 font-medium text-foreground">
                {{ selected.withdrawal.bankName }} · {{ selected.withdrawal.bankAccountHolder }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">脱敏收款卡号</span>
              <p class="mt-0.5 font-mono font-semibold text-foreground">
                {{ selected.withdrawal.bankAccountMasked }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">账本 Hold ID</span>
              <p class="mt-0.5 font-mono text-foreground">{{ selected.withdrawal.ledgerHoldId || '—' }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">通道流水 / 账本 TX</span>
              <p class="mt-0.5 font-mono text-foreground">
                {{ selected.withdrawal.gatewayPayoutNo || '—' }} / {{ selected.withdrawal.payoutLedgerTxId || '—' }}
              </p>
            </div>
          </div>

          <!-- Audit Logs -->
          <div class="space-y-2">
            <h3 class="text-sm font-semibold text-foreground">
              提现操作审计日志（mall_merchant_withdrawal_log）
            </h3>
            <div class="overflow-x-auto rounded-xl border border-border">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>动作</TableHead>
                    <TableHead>状态流转</TableHead>
                    <TableHead>操作角色</TableHead>
                    <TableHead>备注</TableHead>
                    <TableHead>时间</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow v-if="selected.logs.length === 0">
                    <TableCell colspan="5" class="py-4 text-center text-xs text-muted-foreground">
                      暂无审计日志
                    </TableCell>
                  </TableRow>
                  <TableRow v-for="log in selected.logs" :key="log.id">
                    <TableCell class="font-mono text-xs">{{ log.action }}</TableCell>
                    <TableCell class="text-xs">{{ log.fromStatus || '—' }} → {{ log.toStatus }}</TableCell>
                    <TableCell>
                      <Badge variant="outline">{{ log.actorType }}</Badge>
                    </TableCell>
                    <TableCell class="text-xs text-muted-foreground">{{ log.remark || '—' }}</TableCell>
                    <TableCell>
                      <UtcDateTime :value="log.createdAt" />
                    </TableCell>
                  </TableRow>
                </TableBody>
              </Table>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <ConfirmDialog
      v-model:open="confirmOpen"
      :title="confirmMeta.title"
      :description="confirmMeta.description"
      :tone="confirmMeta.tone"
      :show-reason="true"
      :reason-required="confirmMeta.reasonRequired"
      :confirm-text="confirmMeta.confirmText"
      :on-confirm="executeAction"
    />
  </div>
</template>

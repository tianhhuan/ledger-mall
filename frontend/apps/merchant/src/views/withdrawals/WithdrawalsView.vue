<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import {
  AlertTriangle,
  Eye,
  KeyRound,
  Landmark,
  Plus,
  RefreshCw,
  RotateCcw,
  Wallet,
} from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  MoneyInput,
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
  MerchantDebtLogView,
  PayoutAccountView,
  SettlementDetailView,
  WithdrawalDetailView,
  WithdrawalStatus,
} from '@/api/merchantClient'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const api = getMerchantApi()
const auth = useMerchantAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const list = shallowRef<WithdrawalDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const confirmedSettlements = shallowRef<SettlementDetailView[]>([])
const activePayoutAccounts = shallowRef<PayoutAccountView[]>([])
const debtBalanceCents = ref(0)
const debtLogs = shallowRef<MerchantDebtLogView[]>([])
const canReadDebt = computed(
  () => auth.operator?.roleCode === 'OWNER' || auth.operator?.roleCode === 'FINANCE',
)

const filters = reactive({
  status: '' as '' | WithdrawalStatus,
})

const balance = computed(() => auth.merchant?.settlementBalance)
const hasAnyPayoutFailed = computed(() =>
  list.value.some((entry) => entry.withdrawal.status === 'PAYOUT_FAILED'),
)

const applyOpen = ref(false)
const applyError = ref('')
const applyReplayNotice = ref('')
const applyAmountValid = ref(true)
const applyForm = reactive({
  settlementNo: '',
  payoutAccountNo: '',
  amountCents: null as number | null,
  idempotencyKey: createIdempotencyKey('wd'),
})

const drawerOpen = ref(false)
const selected = shallowRef<WithdrawalDetailView | null>(null)

const cancelOpen = ref(false)
const cancelTarget = shallowRef<WithdrawalDetailView | null>(null)

const selectedSettlement = computed(() =>
  confirmedSettlements.value.find(
    (item) => item.settlement.settlementNo === applyForm.settlementNo,
  ),
)

async function fetchAll() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [wdPage, settlePage, , debtSummary, payoutAccounts] = await Promise.all([
      api.listWithdrawals({
        page: page.value,
        pageSize,
        status: filters.status || undefined,
      }),
      api.listSettlements({ page: 1, pageSize: 50, status: 'CONFIRMED' }),
      auth.refreshMe(),
      canReadDebt.value ? api.getDebt({ page: 1, pageSize: 10 }) : Promise.resolve(null),
      typeof api.listPayoutAccounts === 'function'
        ? api.listPayoutAccounts().catch(() => [] as PayoutAccountView[])
        : Promise.resolve([] as PayoutAccountView[]),
    ])
    list.value = wdPage.items
    total.value = wdPage.total
    confirmedSettlements.value = settlePage.items.filter(
      (item) => !item.settlement.withdrawalNo && item.settlement.netSettlementCents > 0,
    )
    activePayoutAccounts.value = payoutAccounts.filter((acc) => acc.status === 'ACTIVE')
    if (debtSummary) {
      debtBalanceCents.value = debtSummary.debtBalanceCents
      debtLogs.value = debtSummary.logs.items
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载提现与账本余额失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchAll()
}

function openApplyModal() {
  applyError.value = ''
  applyReplayNotice.value = ''
  applyForm.settlementNo = ''
  const defaultAcc =
    activePayoutAccounts.value.find((acc) => acc.isDefault) ?? activePayoutAccounts.value[0]
  applyForm.payoutAccountNo = defaultAcc ? defaultAcc.accountNo : ''
  applyForm.amountCents = null
  applyForm.idempotencyKey = createIdempotencyKey('wd')
  applyOpen.value = true
}

function onSettlementChange(rawValue: string | number) {
  const settlementNo = String(rawValue)
  applyForm.settlementNo = settlementNo
  const found = confirmedSettlements.value.find(
    (item) => item.settlement.settlementNo === settlementNo,
  )
  if (found) {
    applyForm.amountCents = found.settlement.netSettlementCents
  }
}

function refreshIdempotencyKey() {
  applyForm.idempotencyKey = createIdempotencyKey('wd')
  applyReplayNotice.value = ''
}

async function handleApplyWithdrawal() {
  applyError.value = ''
  applyReplayNotice.value = ''

  const settleNo = applyForm.settlementNo.trim()
  if (!settleNo) {
    if (!applyAmountValid.value || applyForm.amountCents === null || applyForm.amountCents <= 0) {
      applyError.value = '请输入有效提现金额（大于 0）或选择已确认结算单'
      return
    }
  }

  try {
    const created = await api.applyWithdrawal({
      idempotencyKey: applyForm.idempotencyKey,
      ...(applyForm.payoutAccountNo.trim()
        ? { payoutAccountNo: applyForm.payoutAccountNo.trim() }
        : {}),
      ...(settleNo
        ? { settlementNo: settleNo }
        : { amountCents: applyForm.amountCents }),
    })
    if (created.idempotentReplay) {
      applyReplayNotice.value = `幂等重放命中：返回既有提现单 ${created.withdrawal.withdrawalNo}`
      toast.info(applyReplayNotice.value)
    } else {
      toast.success(`提现申请 ${created.withdrawal.withdrawalNo} 已提交，账本余额已冻结锁定`)
      applyOpen.value = false
    }
    await fetchAll()
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_MERCHANT_DEBT_OUTSTANDING') {
        applyError.value = `提现已拦截（${error.status} ${error.errorCode}）：当前存在待抵扣仲裁垫付欠款，后续新订单结算将自动抵扣，清零前暂停提现。${error.message}`
        return
      }
      if (error.status === 409 || error.errorCode === 'MALL_INSUFFICIENT_BALANCE') {
        applyError.value = `提现失败（${error.status} ${error.errorCode ?? 'CONFLICT'}）：${error.message}`
        return
      }
      applyError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    applyError.value = error instanceof Error ? error.message : '提交提现申请失败'
  }
}

function openDetail(item: WithdrawalDetailView) {
  selected.value = item
  drawerOpen.value = true
}

function triggerCancel(item: WithdrawalDetailView) {
  cancelTarget.value = item
  cancelOpen.value = true
}

async function executeCancel(remark: string) {
  if (!cancelTarget.value) return
  const no = cancelTarget.value.withdrawal.withdrawalNo
  try {
    const updated = await api.cancelWithdrawal(no, { remark: remark || null })
    if (selected.value?.withdrawal.withdrawalNo === no) {
      selected.value = updated
    }
    toast.success(`提现单 ${no} 已撤回，账本冻结余额已立即释放`)
    await fetchAll()
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}

onMounted(() => {
  void fetchAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">提现与打款追踪</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          实时联动 MERCHANT_SETTLEMENT_PAYABLE 账本余额；支持自由金额或绑定已确认结算单申请提现。
        </p>
      </div>

      <div class="flex items-center gap-2">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchAll">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新资金与列表
        </Button>
        <Button type="button" data-testid="open-apply-withdrawal-btn" @click="openApplyModal">
          <Plus />
          申请提现
        </Button>
      </div>
    </div>

    <!-- Real-time Ledger Summary Card -->
    <Card data-testid="withdrawal-ledger-summary">
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <Landmark class="size-4 text-primary" />
            <CardTitle class="text-base">MERCHANT_SETTLEMENT_PAYABLE 资金汇总</CardTitle>
          </div>
          <Badge variant="neutral">
            最低提现：<MoneyText :cents="auth.merchant?.minWithdrawCents ?? 0" />
          </Badge>
        </div>
        <CardDescription>
          提交提现申请即刻锁定账本 Hold；撤回或平台驳回立即释放；打款失败期间保持 Hold 锁定。
        </CardDescription>
      </CardHeader>
      <CardContent :class="canReadDebt ? 'grid gap-4 sm:grid-cols-2 lg:grid-cols-4' : 'grid gap-4 sm:grid-cols-3'">
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">可提现余额（Available）</p>
          <p class="mt-1.5 text-2xl font-semibold" data-testid="wd-available-balance">
            <MoneyText :cents="balance?.availableBalanceCents ?? 0" tone="positive" />
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">冻结中 Hold 金额（Frozen）</p>
          <p class="mt-1.5 text-2xl font-semibold" data-testid="wd-frozen-balance">
            <MoneyText :cents="balance?.frozenBalanceCents ?? 0" tone="muted" />
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">账本总余额（Total）</p>
          <p class="mt-1.5 text-2xl font-semibold" data-testid="wd-total-balance">
            <MoneyText :cents="balance?.totalBalanceCents ?? 0" />
          </p>
        </div>
        <div
          v-if="canReadDebt"
          data-testid="wd-debt-card"
          class="rounded-xl border p-4"
          :class="debtBalanceCents > 0 ? 'border-warning/50 bg-warning/10' : 'border-border bg-muted/30'"
        >
          <p class="text-xs text-muted-foreground">待抵扣欠款（MERCHANT_CLAWBACK_RECEIVABLE）</p>
          <p class="mt-1.5 text-2xl font-semibold" data-testid="wd-debt-balance">
            <MoneyText :cents="debtBalanceCents" :tone="debtBalanceCents > 0 ? 'negative' : 'muted'" />
          </p>
        </div>
      </CardContent>
    </Card>

    <!-- Prominent Debt Blocking Banner if debtBalanceCents > 0 -->
    <div
      v-if="canReadDebt && debtBalanceCents > 0"
      data-testid="merchant-debt-warning-banner"
      class="flex items-start gap-2.5 rounded-xl border border-warning/40 bg-warning/10 px-4 py-3 text-xs text-warning"
    >
      <AlertTriangle class="mt-0.5 size-4 shrink-0" />
      <span class="font-medium">
        当前存在平台仲裁垫付欠款（<MoneyText :cents="debtBalanceCents" tone="negative" />），后续新订单结算将自动抵扣，清零前暂停提现
      </span>
    </div>

    <!-- Recent Merchant Debt / Auto-Offset Logs -->
    <Card v-if="canReadDebt && debtLogs.length > 0" data-testid="merchant-debt-logs-card">
      <CardHeader class="pb-3">
        <CardTitle class="text-sm">近期欠款与自动抵扣流水</CardTitle>
        <CardDescription>平台仲裁先行垫付、新订单结算自动抵扣及线下现金还款明细</CardDescription>
      </CardHeader>
      <CardContent class="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>变动类型</TableHead>
              <TableHead>关联单据</TableHead>
              <TableHead class="text-right">变动金额</TableHead>
              <TableHead class="text-right">变动后欠款余额</TableHead>
              <TableHead>备注</TableHead>
              <TableHead>发生时间</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="log in debtLogs" :key="log.id" :data-testid="`merchant-debt-log-${log.id}`">
              <TableCell><StatusBadge :status="log.changeType" /></TableCell>
              <TableCell class="font-mono text-xs">{{ log.refType }} · {{ log.refNo }}</TableCell>
              <TableCell class="text-right font-semibold">
                <MoneyText :cents="log.deltaCents" show-plus tone="auto" />
              </TableCell>
              <TableCell class="text-right">
                <MoneyText :cents="log.balanceAfterCents" />
              </TableCell>
              <TableCell class="text-xs text-muted-foreground">{{ log.remark || '—' }}</TableCell>
              <TableCell class="text-xs"><UtcDateTime :value="log.createdAt" /></TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <!-- Prominent PAYOUT_FAILED Banner if present in list -->
    <div
      v-if="hasAnyPayoutFailed"
      data-testid="payout-failed-global-banner"
      class="flex items-start gap-2.5 rounded-xl border border-danger/35 bg-danger/10 px-4 py-3 text-xs text-danger"
    >
      <AlertTriangle class="mt-0.5 size-4 shrink-0" />
      <span class="font-medium">
        打款通道异常，对应资金仍安全锁定在账本 Hold 中以防重复扣款，请联系平台财务重试打款或人工驳回解冻
      </span>
    </div>

    <!-- Filter -->
    <Card>
      <CardContent class="flex flex-wrap items-center gap-3 p-4">
        <Select
          v-model="filters.status"
          class="w-56"
          data-testid="filter-withdrawal-status"
          :options="[
            { label: '全部提现状态', value: '' },
            { label: '待审核 (PENDING_APPROVAL)', value: 'PENDING_APPROVAL' },
            { label: '打款处理中 (PAYING)', value: 'PAYING' },
            { label: '待收款确认 (WAIT_USER_CONFIRM)', value: 'WAIT_USER_CONFIRM' },
            { label: '已打款完成 (PAID)', value: 'PAID' },
            { label: '打款通道失败 (PAYOUT_FAILED)', value: 'PAYOUT_FAILED' },
            { label: '已撤回 (CANCELLED)', value: 'CANCELLED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
            { label: '人工关单失败 (FAILED)', value: 'FAILED' },
          ]"
        />
        <Button type="button" @click="applyFilters">筛选</Button>
      </CardContent>
    </Card>

    <!-- List -->
    <Card>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-3 p-6">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <div v-else-if="errorMessage" class="p-6">
          <ErrorState :message="errorMessage" @retry="fetchAll" />
        </div>
        <div v-else-if="list.length === 0" class="p-6">
          <EmptyState title="暂无提现记录" description="点击右上角「申请提现」向绑定结算银行账户发起提现" :icon="Wallet" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>提现单号</TableHead>
              <TableHead>绑定结算单</TableHead>
              <TableHead>提现金额</TableHead>
              <TableHead>脱敏收款卡号</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>申请时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="entry in list"
              :key="entry.withdrawal.id"
              :data-testid="`withdrawal-row-${entry.withdrawal.withdrawalNo}`"
            >
              <TableCell class="font-mono text-xs font-semibold">
                {{ entry.withdrawal.withdrawalNo }}
              </TableCell>
              <TableCell class="font-mono text-xs">
                {{ entry.withdrawal.settlementNo || '自由余额提现' }}
              </TableCell>
              <TableCell class="text-xs font-semibold">
                <MoneyText :cents="entry.withdrawal.amountCents" />
              </TableCell>
              <TableCell class="font-mono text-xs">
                <div>{{ entry.withdrawal.bankAccountMasked }}</div>
                <div class="text-muted-foreground">{{ entry.withdrawal.bankName }}</div>
              </TableCell>
              <TableCell>
                <StatusBadge
                  :status="entry.withdrawal.status"
                  :data-testid="`withdrawal-status-${entry.withdrawal.withdrawalNo}`"
                />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="entry.withdrawal.createdAt" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-2">
                  <Button
                    v-if="entry.withdrawal.status === 'PENDING_APPROVAL'"
                    type="button"
                    variant="destructive"
                    size="sm"
                    :data-testid="`cancel-withdrawal-${entry.withdrawal.withdrawalNo}`"
                    @click="triggerCancel(entry)"
                  >
                    <RotateCcw class="size-3.5" />
                    撤回申请
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`detail-withdrawal-${entry.withdrawal.withdrawalNo}`"
                    @click="openDetail(entry)"
                  >
                    <Eye class="size-3.5" />
                    详情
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
      @update:page="fetchAll"
    />

    <!-- Apply Withdrawal Modal -->
    <Dialog v-model:open="applyOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>申请商户余额提现</DialogTitle>
          <DialogDescription>
            可直接输入提现金额，或选择已确认（CONFIRMED）结算单按结算净额绑定提现。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4 py-1">
          <div class="rounded-lg border border-border bg-muted/30 p-3 text-xs">
            当前可提现余额：
            <MoneyText :cents="balance?.availableBalanceCents ?? 0" tone="positive" class="font-semibold" />
            · 收款账户：
            <span class="font-mono">{{ auth.merchant?.settlementBankAccountMasked || '—' }}</span>
          </div>

          <div v-if="activePayoutAccounts.length > 0" class="space-y-1.5">
            <label for="wd-payout-account-select" class="text-xs font-medium text-foreground">
              打款收款账户（多渠道）
            </label>
            <Select
              id="wd-payout-account-select"
              v-model="applyForm.payoutAccountNo"
              data-testid="wd-payout-account-select"
              :options="[
                { label: '使用默认入驻银行卡', value: '' },
                ...activePayoutAccounts.map((acc) => ({
                  label: `${acc.channelType} · ${acc.accountName} (${acc.accountIdentifierMasked})${acc.isDefault ? ' [默认]' : ''}`,
                  value: acc.accountNo,
                })),
              ]"
            />
          </div>

          <div class="space-y-1.5">
            <label for="wd-settlement-select" class="text-xs font-medium text-foreground">
              绑定已确认结算单（可选）
            </label>
            <Select
              id="wd-settlement-select"
              :model-value="applyForm.settlementNo"
              data-testid="wd-settlement-select"
              :options="[
                { label: '不绑定结算单（自由输入金额）', value: '' },
                ...confirmedSettlements.map((s) => ({
                  label: `${s.settlement.settlementNo}（净额 ${(s.settlement.netSettlementCents / 100).toFixed(2)} 元）`,
                  value: s.settlement.settlementNo,
                })),
              ]"
              @update:model-value="onSettlementChange($event)"
            />
          </div>

          <div class="space-y-1.5">
            <label for="wd-amount-input" class="text-xs font-medium text-foreground">
              提现金额（元，自动转换整数分）
            </label>
            <MoneyInput
              id="wd-amount-input"
              v-model="applyForm.amountCents"
              :disabled="Boolean(selectedSettlement)"
              :min-cents="1"
              data-testid="wd-amount-input"
              @update:valid="applyAmountValid = $event"
            />
            <p v-if="selectedSettlement" class="text-[11px] text-muted-foreground">
              已绑定结算单 {{ selectedSettlement.settlement.settlementNo }}，提现金额固定为结算净额
              <MoneyText :cents="selectedSettlement.settlement.netSettlementCents" />。
            </p>
          </div>

          <div class="flex items-center justify-between gap-2 rounded-lg border border-border bg-muted/40 px-3 py-2 text-xs">
            <div class="flex items-center gap-2 min-w-0">
              <KeyRound class="size-3.5 shrink-0 text-muted-foreground" />
              <code class="truncate font-mono text-foreground">{{ applyForm.idempotencyKey }}</code>
            </div>
            <Button type="button" variant="ghost" size="sm" class="h-6 px-2 text-xs" @click="refreshIdempotencyKey">
              换新键
            </Button>
          </div>

          <p
            v-if="applyReplayNotice"
            data-testid="wd-replay-notice"
            class="rounded-md bg-info/10 px-3 py-2 text-xs text-info"
          >
            {{ applyReplayNotice }}
          </p>

          <p
            v-if="applyError"
            role="alert"
            data-testid="wd-error-alert"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ applyError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="applyOpen = false">取消</Button>
          <IdempotentButton data-testid="wd-submit-btn" :action="handleApplyWithdrawal">
            提交提现申请
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Withdrawal Detail Drawer -->
    <Drawer v-model:open="drawerOpen">
      <DrawerContent class="max-w-xl">
        <DrawerHeader>
          <DrawerTitle>提现单详情 · {{ selected?.withdrawal.withdrawalNo }}</DrawerTitle>
          <DrawerDescription>
            脱敏收款账户与两阶段打款状态流水
          </DrawerDescription>
        </DrawerHeader>
        <DrawerBody v-if="selected" class="space-y-4">
          <div
            v-if="selected.withdrawal.status === 'PAYOUT_FAILED'"
            data-testid="payout-failed-drawer-banner"
            class="flex items-start gap-2.5 rounded-xl border border-danger/35 bg-danger/10 px-4 py-3 text-xs text-danger"
          >
            <AlertTriangle class="mt-0.5 size-4 shrink-0" />
            <div>
              <p class="font-semibold">
                打款通道异常，对应资金仍安全锁定在账本 Hold 中以防重复扣款，请联系平台财务重试打款或人工驳回解冻
              </p>
              <p v-if="selected.withdrawal.failedReason" class="mt-1">
                失败原因：{{ selected.withdrawal.failedReason }}
              </p>
            </div>
          </div>

          <div class="grid grid-cols-2 gap-3 rounded-xl border border-border p-4 text-xs">
            <div>
              <p class="text-muted-foreground">当前状态</p>
              <div class="mt-1"><StatusBadge :status="selected.withdrawal.status" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">提现金额</p>
              <p class="mt-1 text-sm font-semibold">
                <MoneyText :cents="selected.withdrawal.amountCents" />
              </p>
            </div>
            <div>
              <p class="text-muted-foreground">收款银行</p>
              <p class="mt-1 font-medium">{{ selected.withdrawal.bankName }}</p>
            </div>
            <div>
              <p class="text-muted-foreground">脱敏收款卡号</p>
              <p class="mt-1 font-mono" data-testid="drawer-masked-bank">
                {{ selected.withdrawal.bankAccountMasked }}
              </p>
            </div>
            <div>
              <p class="text-muted-foreground">账本 Hold ID</p>
              <p class="mt-1 font-mono">{{ selected.withdrawal.ledgerHoldId || '—' }}</p>
            </div>
            <div>
              <p class="text-muted-foreground">网关打款流水号</p>
              <p class="mt-1 font-mono">{{ selected.withdrawal.gatewayPayoutNo || '—' }}</p>
            </div>
          </div>

          <div v-if="selected.withdrawal.status === 'PENDING_APPROVAL'" class="flex justify-end">
            <Button type="button" variant="destructive" @click="triggerCancel(selected)">
              <RotateCcw class="size-4" />
              撤回申请
            </Button>
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold text-foreground">状态流水日志（{{ selected.logs.length }}）</h3>
            <div class="space-y-2">
              <div
                v-for="log in selected.logs"
                :key="log.id"
                class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border p-3 text-xs"
              >
                <div class="flex items-center gap-2">
                  <StatusBadge :status="log.toStatus" />
                  <span class="font-medium">{{ log.action }}</span>
                  <span v-if="log.remark" class="text-muted-foreground">· {{ log.remark }}</span>
                </div>
                <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
              </div>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Cancel ConfirmDialog -->
    <ConfirmDialog
      v-model:open="cancelOpen"
      title="确认撤回提现申请？"
      :description="`撤回提现单 ${cancelTarget?.withdrawal.withdrawalNo ?? ''} 后将立即释放账本冻结余额（Hold），资金即时退回可用余额。`"
      tone="danger"
      :show-reason="true"
      reason-label="撤回说明（可选）"
      reason-placeholder="可填写撤回原因"
      confirm-text="确认撤回申请"
      :on-confirm="executeCancel"
    />
  </div>
</template>

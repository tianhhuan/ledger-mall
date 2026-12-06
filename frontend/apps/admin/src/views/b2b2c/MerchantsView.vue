<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { CheckCircle2, KeyRound, Lock, RefreshCw, ShieldAlert, Store, Unlock, XCircle } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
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
  Input,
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
  Tabs,
  TabsContent,
  TabsList,
  TabsTrigger,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type ApplicationStatus,
  type ApplicationView,
  type DepositChangeType,
  type MerchantDebtSummaryView,
  type MerchantDepositSummaryView,
  type MerchantView,
} from '@/api/b2b2cApi'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const b2b2cApi = createB2b2cAdminApi()

const activeTab = ref('applications')

// Applications state
const appsLoading = ref(true)
const appsError = ref('')
const apps = shallowRef<ApplicationView[]>([])
const appsTotal = ref(0)
const appsPage = ref(1)
const appsStatus = ref<'' | ApplicationStatus>('')

// Merchants state
const merchantsLoading = ref(true)
const merchantsError = ref('')
const merchants = shallowRef<MerchantView[]>([])
const merchantsTotal = ref(0)
const merchantsPage = ref(1)
const merchantsStatus = ref<'' | 'ACTIVE' | 'FROZEN' | 'CLOSED'>('')
const pageSize = 20

const canAudit = computed(() => auth.hasPermission('mall:merchant:audit'))
const canWrite = computed(() => auth.hasPermission('mall:merchant:write'))
const canReadSettlement = computed(() => auth.hasPermission('mall:settlement:read'))
const canPayout = computed(() => auth.hasPermission('mall:settlement:payout'))

// Application Detail Drawer
const appDrawerOpen = ref(false)
const selectedApp = shallowRef<ApplicationView | null>(null)
const approveCommissionBps = ref<number | null>(500)
const approveRemark = ref('')
const appActionError = ref('')
const rejectAppOpen = ref(false)

// Merchant Detail Drawer
const merchantDrawerOpen = ref(false)
const merchantDetailLoading = ref(false)
const selectedMerchant = shallowRef<MerchantView | null>(null)
const commissionBpsInput = ref<number | null>(500)
const minWithdrawCentsInput = ref<number | null>(10000)
const merchantActionError = ref('')
const statusConfirmOpen = ref(false)
const targetStatus = ref<'FROZEN' | 'ACTIVE' | 'CLOSED'>('FROZEN')

// Governance (audit exempt & T+N settlement delay)
const auditExemptInput = ref(false)
const settlementDelayInput = ref('')
const governanceError = ref('')

// Merchant Deposit
const merchantDeposit = shallowRef<MerchantDepositSummaryView | null>(null)
const depositOpen = ref(false)
const depositAction = ref<DepositChangeType>('PAY')
const depositAmountCents = ref<number | null>(null)
const depositAmountValid = ref(true)
const depositRemark = ref('')
const depositIdempotencyKey = ref(createIdempotencyKey('dep'))
const depositError = ref('')

// Merchant Clawback Debt & Offline Repay
const merchantDebt = shallowRef<MerchantDebtSummaryView | null>(null)
const repayOpen = ref(false)
const repayAmountCents = ref<number | null>(null)
const repayAmountValid = ref(true)
const repayRemark = ref('')
const repayIdempotencyKey = ref(createIdempotencyKey('repay'))
const repayError = ref('')
const repayReplayNotice = ref('')

function formatBpsPercent(bps: number | null | undefined): string {
  if (bps === null || bps === undefined) return '—'
  const whole = Math.floor(bps / 100)
  const frac = String(bps % 100).padStart(2, '0')
  return `${bps} bps (${whole}.${frac}%)`
}

async function fetchApplications() {
  appsLoading.value = true
  appsError.value = ''
  try {
    const res = await b2b2cApi.listApplications({
      page: appsPage.value,
      pageSize,
      status: appsStatus.value || undefined,
    })
    apps.value = res.items
    appsTotal.value = res.total
  } catch (error) {
    appsError.value = error instanceof Error ? error.message : '加载入驻申请列表失败'
  } finally {
    appsLoading.value = false
  }
}

async function fetchMerchants() {
  merchantsLoading.value = true
  merchantsError.value = ''
  try {
    const res = await b2b2cApi.listMerchants({
      page: merchantsPage.value,
      pageSize,
      status: merchantsStatus.value || undefined,
    })
    merchants.value = res.items
    merchantsTotal.value = res.total
  } catch (error) {
    merchantsError.value = error instanceof Error ? error.message : '加载商户列表失败'
  } finally {
    merchantsLoading.value = false
  }
}

function openAppDrawer(app: ApplicationView) {
  selectedApp.value = app
  approveCommissionBps.value = app.requestedCommissionBps ?? 500
  approveRemark.value = ''
  appActionError.value = ''
  appDrawerOpen.value = true
}

async function handleApproveApp() {
  if (!selectedApp.value) return
  appActionError.value = ''
  if (approveCommissionBps.value === null || approveCommissionBps.value < 0 || approveCommissionBps.value > 5000) {
    appActionError.value = '请核定合法的默认抽佣基点（0 ~ 5000）'
    return
  }
  try {
    const updated = await b2b2cApi.reviewApplication(selectedApp.value.applicationNo, {
      decision: 'APPROVE',
      overrideCommissionBps: approveCommissionBps.value,
      reviewRemark: approveRemark.value.trim() || null,
    })
    selectedApp.value = updated
    toast.success(`入驻申请 ${updated.applicationNo} 已通过并完成建档`)
    await Promise.all([fetchApplications(), fetchMerchants()])
  } catch (error) {
    if (error instanceof ApiError) {
      appActionError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    appActionError.value = error instanceof Error ? error.message : '审核通过失败'
  }
}

async function handleRejectApp(reason: string) {
  if (!selectedApp.value) return
  const updated = await b2b2cApi.reviewApplication(selectedApp.value.applicationNo, {
    decision: 'REJECT',
    reviewRemark: reason,
  })
  selectedApp.value = updated
  toast.success(`入驻申请 ${updated.applicationNo} 已驳回`)
  await fetchApplications()
}

async function openMerchantDrawer(merchant: MerchantView) {
  merchantDrawerOpen.value = true
  merchantDetailLoading.value = true
  merchantActionError.value = ''
  merchantDebt.value = null
  merchantDeposit.value = null
  governanceError.value = ''
  try {
    const [fresh, debtSummary, depositSummary] = await Promise.all([
      b2b2cApi.getMerchant(merchant.merchantId),
      canReadSettlement.value
        ? b2b2cApi.getMerchantDebt(merchant.merchantId, { page: 1, pageSize: 10 })
        : Promise.resolve(null),
      b2b2cApi.getMerchantDeposit(merchant.merchantId, { page: 1, pageSize: 10 }).catch(() => null),
    ])
    selectedMerchant.value = fresh
    merchantDebt.value = debtSummary
    merchantDeposit.value = depositSummary
    commissionBpsInput.value = fresh.defaultCommissionBps ?? 500
    minWithdrawCentsInput.value = fresh.minWithdrawCents ?? 10000
    auditExemptInput.value = Boolean(fresh.productAuditExempt)
    settlementDelayInput.value =
      fresh.settlementDelayDays !== null && fresh.settlementDelayDays !== undefined
        ? String(fresh.settlementDelayDays)
        : ''
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载商户详情失败')
  } finally {
    merchantDetailLoading.value = false
  }
}

function openRepayModal() {
  repayAmountCents.value = merchantDebt.value?.debtBalanceCents || null
  repayRemark.value = ''
  repayIdempotencyKey.value = createIdempotencyKey('repay')
  repayError.value = ''
  repayReplayNotice.value = ''
  repayOpen.value = true
}

function refreshRepayIdempotencyKey() {
  repayIdempotencyKey.value = createIdempotencyKey('repay')
  repayReplayNotice.value = ''
}

async function handleRepayDebt() {
  if (!selectedMerchant.value) return
  repayError.value = ''
  repayReplayNotice.value = ''
  if (!repayAmountValid.value || repayAmountCents.value === null || repayAmountCents.value <= 0) {
    repayError.value = '请输入有效的还款金额（大于 0）'
    return
  }
  try {
    const res = await b2b2cApi.repayMerchantDebt(selectedMerchant.value.merchantId, {
      idempotencyKey: repayIdempotencyKey.value,
      amountCents: repayAmountCents.value,
      remark: repayRemark.value.trim() || null,
    })
    if (res.idempotentReplay) {
      repayReplayNotice.value = `幂等重放命中：还款流水 ${res.log.refNo}`
      toast.info(repayReplayNotice.value)
    } else {
      toast.success(`线下还款登记成功，剩余欠款 ${(res.debtBalanceCents / 100).toFixed(2)} 元`)
      repayOpen.value = false
    }
    const [fresh, debtSummary] = await Promise.all([
      b2b2cApi.getMerchant(selectedMerchant.value.merchantId),
      b2b2cApi.getMerchantDebt(selectedMerchant.value.merchantId, { page: 1, pageSize: 10 }),
    ])
    selectedMerchant.value = fresh
    merchantDebt.value = debtSummary
  } catch (error) {
    if (error instanceof ApiError) {
      repayError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    repayError.value = error instanceof Error ? error.message : '登记线下还款失败'
  }
}

async function handleUpdateCommission() {
  if (!selectedMerchant.value) return
  merchantActionError.value = ''
  if (commissionBpsInput.value === null || commissionBpsInput.value < 0 || commissionBpsInput.value > 5000) {
    merchantActionError.value = '默认抽佣费率需在 0 ~ 5000 bps 之间'
    return
  }
  if (minWithdrawCentsInput.value === null || minWithdrawCentsInput.value < 1) {
    merchantActionError.value = '最低提现门槛必须大于 0'
    return
  }
  try {
    const updated = await b2b2cApi.updateMerchantCommission(selectedMerchant.value.merchantId, {
      defaultCommissionBps: commissionBpsInput.value,
      minWithdrawCents: minWithdrawCentsInput.value,
      version: selectedMerchant.value.profileVersion ?? selectedMerchant.value.version,
    })
    selectedMerchant.value = updated
    toast.success('商户默认抽佣配置已更新')
    await fetchMerchants()
  } catch (error) {
    if (error instanceof ApiError) {
      merchantActionError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    merchantActionError.value = error instanceof Error ? error.message : '更新抽佣配置失败'
  }
}

function openDepositModal(action: DepositChangeType) {
  depositAction.value = action
  depositAmountCents.value = null
  depositRemark.value = ''
  depositIdempotencyKey.value = createIdempotencyKey('dep')
  depositError.value = ''
  depositOpen.value = true
}

async function handleOperateDeposit() {
  if (!selectedMerchant.value) return
  depositError.value = ''
  if (!depositAmountValid.value || depositAmountCents.value === null || depositAmountCents.value <= 0) {
    depositError.value = '请输入有效的保证金金额（大于 0）'
    return
  }
  try {
    const res = await b2b2cApi.operateMerchantDeposit(selectedMerchant.value.merchantId, {
      idempotencyKey: depositIdempotencyKey.value,
      action: depositAction.value,
      amountCents: depositAmountCents.value,
      remark: depositRemark.value.trim() || null,
    })
    toast.success(
      res.idempotentReplay
        ? `保证金操作幂等重放（余额 ${(res.depositBalanceAfterCents / 100).toFixed(2)} 元）`
        : `保证金${depositAction.value === 'PAY' ? '缴纳' : depositAction.value === 'REFUND' ? '退还' : '扣罚'}成功`,
    )
    depositOpen.value = false
    const [fresh, dep] = await Promise.all([
      b2b2cApi.getMerchant(selectedMerchant.value.merchantId),
      b2b2cApi.getMerchantDeposit(selectedMerchant.value.merchantId, { page: 1, pageSize: 10 }),
    ])
    selectedMerchant.value = fresh
    merchantDeposit.value = dep
    await fetchMerchants()
  } catch (error) {
    if (error instanceof ApiError) {
      depositError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    depositError.value = error instanceof Error ? error.message : '操作保证金失败'
  }
}

async function handleUpdateGovernance() {
  if (!selectedMerchant.value) return
  governanceError.value = ''
  const rawDelay = settlementDelayInput.value.trim()
  let parsedDelay: number | null = null
  if (rawDelay !== '') {
    const n = Number.parseInt(rawDelay, 10)
    if (!Number.isFinite(n) || n < 0 || n > 90) {
      governanceError.value = 'T+N 结算延迟天数需在 0 ~ 90 之间（留空则使用平台默认）'
      return
    }
    parsedDelay = n
  }
  try {
    const updated = await b2b2cApi.updateMerchantGovernance(selectedMerchant.value.merchantId, {
      productAuditExempt: auditExemptInput.value,
      settlementDelayDays: parsedDelay,
      version: selectedMerchant.value.profileVersion ?? selectedMerchant.value.version,
    })
    selectedMerchant.value = updated
    toast.success('商户治理配置已更新')
    await fetchMerchants()
  } catch (error) {
    if (error instanceof ApiError) {
      governanceError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    governanceError.value = error instanceof Error ? error.message : '更新治理配置失败'
  }
}

function promptMerchantStatus(next: 'FROZEN' | 'ACTIVE' | 'CLOSED') {
  targetStatus.value = next
  statusConfirmOpen.value = true
}

async function executeMerchantStatus() {
  if (!selectedMerchant.value) return
  try {
    const updated = await b2b2cApi.updateMerchantStatus(selectedMerchant.value.merchantId, {
      status: targetStatus.value,
    })
    selectedMerchant.value = updated
    toast.success(
      targetStatus.value === 'FROZEN'
        ? `商户「${updated.merchantName}」已冻结，在线令牌已即时失效`
        : targetStatus.value === 'CLOSED'
          ? `商户「${updated.merchantName}」已完成清退闭店`
          : `商户「${updated.merchantName}」已解冻恢复营业`,
    )
    await fetchMerchants()
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}

onMounted(() => {
  void Promise.all([fetchApplications(), fetchMerchants()])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商户入驻审核与商户治理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          审核入驻资质与脱敏结算账户，核定默认抽佣费率并执行实时商户冻结/解冻治理。
        </p>
      </div>

      <Button
        type="button"
        variant="outline"
        size="sm"
        @click="activeTab === 'applications' ? fetchApplications() : fetchMerchants()"
      >
        <RefreshCw :class="{ 'animate-spin': appsLoading || merchantsLoading }" />
        刷新列表
      </Button>
    </div>

    <Tabs v-model="activeTab">
      <TabsList>
        <TabsTrigger value="applications" data-testid="tab-applications">入驻申请队列</TabsTrigger>
        <TabsTrigger value="merchants" data-testid="tab-merchants">已入驻商户列表</TabsTrigger>
      </TabsList>

      <!-- Tab 1: Applications -->
      <TabsContent value="applications" class="space-y-4">
        <Card>
          <CardContent class="flex flex-wrap items-center gap-3 p-4">
            <Select
              v-model="appsStatus"
              class="w-56"
              :options="[
                { label: '全部申请状态', value: '' },
                { label: '待审核 (SUBMITTED)', value: 'SUBMITTED' },
                { label: '已通过 (APPROVED)', value: 'APPROVED' },
                { label: '已驳回 (REJECTED)', value: 'REJECTED' },
              ]"
              @change="() => { appsPage = 1; fetchApplications() }"
            />
          </CardContent>
        </Card>

        <ErrorState v-if="appsError && !appsLoading" :message="appsError" @retry="fetchApplications" />

        <Card v-else>
          <CardHeader>
            <CardTitle>入驻申请列表</CardTitle>
            <CardDescription>共 {{ appsTotal }} 条入驻申请（银行账号严格脱敏展示）</CardDescription>
          </CardHeader>

          <CardContent class="p-0">
            <div v-if="appsLoading" class="space-y-2 p-5">
              <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
            </div>

            <div v-else-if="apps.length === 0" class="p-5">
              <EmptyState title="暂无入驻申请" description="公开入驻申请提交后将出现在此队列中。">
                <template #icon>
                  <Store class="size-5" />
                </template>
              </EmptyState>
            </div>

            <div v-else class="overflow-x-auto">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>申请单号 / 编码</TableHead>
                    <TableHead>商户名称</TableHead>
                    <TableHead>脱敏结算卡号</TableHead>
                    <TableHead>申请费率</TableHead>
                    <TableHead>状态</TableHead>
                    <TableHead>提交时间</TableHead>
                    <TableHead class="text-right">操作</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow v-for="app in apps" :key="app.id">
                    <TableCell>
                      <p class="font-mono text-xs font-medium text-foreground">{{ app.applicationNo }}</p>
                      <p class="font-mono text-[11px] text-muted-foreground">{{ app.merchantCode }}</p>
                    </TableCell>
                    <TableCell class="font-medium text-foreground">{{ app.merchantName }}</TableCell>
                    <TableCell class="font-mono text-xs text-muted-foreground" data-testid="masked-bank-cell">
                      {{ app.settlementBankAccountMasked }}
                    </TableCell>
                    <TableCell class="text-xs tabular-nums">{{ formatBpsPercent(app.requestedCommissionBps) }}</TableCell>
                    <TableCell>
                      <StatusBadge :status="app.status" />
                    </TableCell>
                    <TableCell>
                      <UtcDateTime :value="app.createdAt" />
                    </TableCell>
                    <TableCell class="text-right">
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        class="h-8 px-2.5 text-xs"
                        :data-testid="`inspect-app-${app.applicationNo}`"
                        @click="openAppDrawer(app)"
                      >
                        详情与审核
                      </Button>
                    </TableCell>
                  </TableRow>
                </TableBody>
              </Table>
            </div>

            <Pagination
              v-model:page="appsPage"
              :page-size="pageSize"
              :total="appsTotal"
              :disabled="appsLoading"
              @change="fetchApplications"
            />
          </CardContent>
        </Card>
      </TabsContent>

      <!-- Tab 2: Active Merchants -->
      <TabsContent value="merchants" class="space-y-4">
        <Card>
          <CardContent class="flex flex-wrap items-center gap-3 p-4">
            <Select
              v-model="merchantsStatus"
              class="w-56"
              :options="[
                { label: '全部商户状态', value: '' },
                { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
                { label: '已冻结 (FROZEN)', value: 'FROZEN' },
                { label: '已关闭 (CLOSED)', value: 'CLOSED' },
              ]"
              @change="() => { merchantsPage = 1; fetchMerchants() }"
            />
          </CardContent>
        </Card>

        <ErrorState v-if="merchantsError && !merchantsLoading" :message="merchantsError" @retry="fetchMerchants" />

        <Card v-else>
          <CardHeader>
            <CardTitle>已入驻商户列表</CardTitle>
            <CardDescription>共 {{ merchantsTotal }} 家商户</CardDescription>
          </CardHeader>

          <CardContent class="p-0">
            <div v-if="merchantsLoading" class="space-y-2 p-5">
              <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
            </div>

            <div v-else-if="merchants.length === 0" class="p-5">
              <EmptyState title="暂无已入驻商户" description="入驻申请审核通过后将自动生成商户档案。">
                <template #icon>
                  <Store class="size-5" />
                </template>
              </EmptyState>
            </div>

            <div v-else class="overflow-x-auto">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>商户 ID / 编码</TableHead>
                    <TableHead>商户名称</TableHead>
                    <TableHead>默认抽佣</TableHead>
                    <TableHead>脱敏结算账号</TableHead>
                    <TableHead>状态</TableHead>
                    <TableHead>更新时间</TableHead>
                    <TableHead class="text-right">治理</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow v-for="m in merchants" :key="m.merchantId">
                    <TableCell>
                      <p class="font-mono text-xs font-medium text-foreground">ID {{ m.merchantId }}</p>
                      <p class="font-mono text-[11px] text-muted-foreground">{{ m.merchantCode }}</p>
                    </TableCell>
                    <TableCell class="font-medium text-foreground">{{ m.merchantName }}</TableCell>
                    <TableCell class="text-xs tabular-nums">{{ formatBpsPercent(m.defaultCommissionBps) }}</TableCell>
                    <TableCell class="font-mono text-xs text-muted-foreground">
                      {{ m.settlementBankAccountMasked || '—' }}
                    </TableCell>
                    <TableCell>
                      <StatusBadge :status="m.status" />
                    </TableCell>
                    <TableCell>
                      <UtcDateTime :value="m.updatedAt" />
                    </TableCell>
                    <TableCell class="text-right">
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        class="h-8 px-2.5 text-xs"
                        :data-testid="`manage-merchant-${m.merchantId}`"
                        @click="openMerchantDrawer(m)"
                      >
                        详情与治理
                      </Button>
                    </TableCell>
                  </TableRow>
                </TableBody>
              </Table>
            </div>

            <Pagination
              v-model:page="merchantsPage"
              :page-size="pageSize"
              :total="merchantsTotal"
              :disabled="merchantsLoading"
              @change="fetchMerchants"
            />
          </CardContent>
        </Card>
      </TabsContent>
    </Tabs>

    <!-- Application Detail & Review Drawer -->
    <Drawer v-model:open="appDrawerOpen">
      <DrawerContent size="lg">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            入驻申请详情 · {{ selectedApp?.applicationNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            资质核验与默认抽佣核定（银行账户仅展示脱敏密文掩码）
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody v-if="selectedApp" class="space-y-5">
          <div class="flex items-center justify-between rounded-xl border border-border bg-muted/40 p-3.5">
            <div>
              <p class="text-sm font-semibold text-foreground">{{ selectedApp.merchantName }}</p>
              <p class="font-mono text-xs text-muted-foreground">{{ selectedApp.merchantCode }}</p>
            </div>
            <StatusBadge :status="selectedApp.status" />
          </div>

          <div class="grid gap-3 rounded-xl border border-border p-4 text-xs sm:grid-cols-2">
            <div>
              <span class="text-muted-foreground">营业执照号</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">{{ selectedApp.businessLicenseNo }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">主账号用户名</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">{{ selectedApp.ownerUsername }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">联系人 / 电话</span>
              <p class="mt-0.5 font-medium text-foreground">
                {{ selectedApp.contactName }} ({{ selectedApp.contactMobile }})
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">申请抽佣费率</span>
              <p class="mt-0.5 font-medium tabular-nums text-foreground">
                {{ formatBpsPercent(selectedApp.requestedCommissionBps) }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">开户行 / 户名</span>
              <p class="mt-0.5 font-medium text-foreground">
                {{ selectedApp.settlementBankName }} · {{ selectedApp.settlementBankAccountHolder }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">脱敏结算卡号</span>
              <p class="mt-0.5 font-mono font-semibold text-foreground" data-testid="drawer-masked-bank">
                {{ selectedApp.settlementBankAccountMasked }}
              </p>
            </div>
          </div>

          <div v-if="selectedApp.reviewRemark" class="rounded-xl border border-border bg-muted/30 p-3 text-xs">
            <span class="font-medium text-foreground">审核备注：</span>
            <span class="text-muted-foreground">{{ selectedApp.reviewRemark }}</span>
          </div>

          <!-- Audit Actions -->
          <div
            v-if="selectedApp.status === 'SUBMITTED' && canAudit"
            class="space-y-4 rounded-xl border border-border bg-card p-4"
          >
            <p class="text-xs font-semibold text-foreground">入驻审核操作</p>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">核定默认抽佣费率 (bps, 默认 500)</label>
              <BpsInput v-model="approveCommissionBps" :min="0" :max="5000" data-testid="approve-commission-input" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">审核意见（通过时可选）</label>
              <Textarea v-model="approveRemark" placeholder="资质核验通过，按核定费率建档" />
            </div>

            <p
              v-if="appActionError"
              role="alert"
              class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
            >
              {{ appActionError }}
            </p>

            <div class="flex flex-wrap items-center justify-end gap-2">
              <Button
                type="button"
                variant="destructive"
                size="sm"
                data-testid="reject-app-btn"
                @click="rejectAppOpen = true"
              >
                <XCircle class="size-3.5" />
                驳回并填原因
              </Button>
              <IdempotentButton
                size="sm"
                data-testid="approve-app-btn"
                :action="handleApproveApp"
              >
                <CheckCircle2 class="size-3.5" />
                审核通过并建档
              </IdempotentButton>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Merchant Governance Drawer -->
    <Drawer v-model:open="merchantDrawerOpen">
      <DrawerContent size="lg">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            商户治理 · {{ selectedMerchant?.merchantName }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            商户 ID {{ selectedMerchant?.merchantId }} · 实时账本余额、默认抽佣与熔断冻结控制
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-5">
          <div v-if="merchantDetailLoading" class="space-y-3">
            <Skeleton class="h-24 w-full" />
            <Skeleton class="h-32 w-full" />
          </div>

          <template v-else-if="selectedMerchant">
            <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-4">
              <div class="flex items-center gap-2">
                <StatusBadge :status="selectedMerchant.status" />
                <Badge variant="outline">{{ selectedMerchant.merchantCode }}</Badge>
              </div>
              <div v-if="canWrite" class="flex items-center gap-2">
                <Button
                  v-if="selectedMerchant.status === 'ACTIVE'"
                  type="button"
                  variant="destructive"
                  size="sm"
                  data-testid="freeze-merchant-btn"
                  @click="promptMerchantStatus('FROZEN')"
                >
                  <Lock class="size-3.5" />
                  冻结商户
                </Button>
                <Button
                  v-else-if="selectedMerchant.status === 'FROZEN'"
                  type="button"
                  size="sm"
                  data-testid="unfreeze-merchant-btn"
                  @click="promptMerchantStatus('ACTIVE')"
                >
                  <Unlock class="size-3.5" />
                  解冻商户
                </Button>
                <Button
                  v-if="selectedMerchant.status !== 'CLOSED'"
                  type="button"
                  variant="outline"
                  size="sm"
                  data-testid="close-merchant-btn"
                  @click="promptMerchantStatus('CLOSED')"
                >
                  闭店清退
                </Button>
              </div>
            </div>

            <div v-if="selectedMerchant.settlementBalance" class="grid gap-3 sm:grid-cols-3">
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">账本总余额</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="selectedMerchant.settlementBalance.totalBalanceCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">提现冻结 Hold</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="selectedMerchant.settlementBalance.frozenBalanceCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">可提现余额</p>
                <p class="mt-1 text-base font-semibold text-success">
                  <MoneyText :cents="selectedMerchant.settlementBalance.availableBalanceCents" />
                </p>
              </div>
            </div>

            <div class="rounded-xl border border-border p-4 text-xs space-y-1.5">
              <p><span class="text-muted-foreground">结算银行：</span>{{ selectedMerchant.settlementBankName || '—' }}</p>
              <p><span class="text-muted-foreground">开户人：</span>{{ selectedMerchant.settlementBankAccountHolder || '—' }}</p>
              <p>
                <span class="text-muted-foreground">脱敏卡号：</span>
                <span class="font-mono font-semibold">{{ selectedMerchant.settlementBankAccountMasked || '—' }}</span>
              </p>
            </div>

            <!-- Clawback Debt & Offline Repayment Section -->
            <div v-if="canReadSettlement && merchantDebt" data-testid="merchant-debt-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <p class="text-xs font-semibold text-foreground">追偿欠款（MERCHANT_CLAWBACK_RECEIVABLE）</p>
                  <p class="mt-0.5 text-[11px] text-muted-foreground">
                    平台仲裁先行垫付形成应收追偿欠款；新订单结算将自动抵扣，亦支持平台财务登记线下现金还款。
                  </p>
                </div>
                <Button
                  v-if="canPayout"
                  type="button"
                  size="sm"
                  variant="outline"
                  :disabled="merchantDebt.debtBalanceCents <= 0"
                  data-testid="open-repay-debt-btn"
                  @click="openRepayModal"
                >
                  登记线下还款
                </Button>
              </div>
              <div class="flex items-center justify-between rounded-lg border border-border bg-muted/30 px-3.5 py-2.5 text-xs">
                <span class="text-muted-foreground">当前待抵扣追偿欠款</span>
                <span class="text-base font-semibold" data-testid="admin-merchant-debt-balance">
                  <MoneyText
                    :cents="merchantDebt.debtBalanceCents"
                    :tone="merchantDebt.debtBalanceCents > 0 ? 'negative' : 'positive'"
                  />
                </span>
              </div>
              <div v-if="(merchantDebt.logs?.items?.length ?? 0) > 0" data-testid="admin-merchant-debt-logs" class="space-y-1.5">
                <p class="text-[11px] font-medium text-muted-foreground">近期欠款/抵扣流水（{{ merchantDebt.logs.total }} 笔）</p>
                <div
                  v-for="log in merchantDebt.logs.items"
                  :key="log.id"
                  class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
                >
                  <div class="flex items-center gap-2">
                    <StatusBadge :status="log.changeType" />
                    <span class="font-mono">{{ log.refNo }}</span>
                  </div>
                  <div class="flex items-center gap-3">
                    <MoneyText :cents="log.deltaCents" show-plus tone="auto" />
                    <span class="text-muted-foreground">余额 <MoneyText :cents="log.balanceAfterCents" /></span>
                    <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
                  </div>
                </div>
              </div>
            </div>

            <div v-if="canWrite" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <div class="flex items-center gap-2 text-xs font-semibold text-foreground">
                <ShieldAlert class="size-4 text-primary" />
                调整默认抽佣与最低提现额
              </div>
              <div class="grid gap-3 sm:grid-cols-2">
                <div class="space-y-1">
                  <label class="text-xs font-medium text-foreground">默认抽佣费率 (bps)</label>
                  <BpsInput v-model="commissionBpsInput" :min="0" :max="5000" />
                </div>
                <div class="space-y-1">
                  <label class="text-xs font-medium text-foreground">最低提现门槛 (元)</label>
                  <MoneyInput v-model="minWithdrawCentsInput" :min-cents="1" />
                </div>
              </div>
              <p
                v-if="merchantActionError"
                role="alert"
                class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
              >
                {{ merchantActionError }}
              </p>
              <div class="flex justify-end">
                <IdempotentButton size="sm" :action="handleUpdateCommission">
                  保存抽佣配置
                </IdempotentButton>
              </div>
            </div>

            <!-- S2 Governance Config: Audit Exempt & T+N Settlement Delay -->
            <div v-if="canWrite" data-testid="merchant-governance-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <div class="flex items-center justify-between gap-2">
                <span class="text-xs font-semibold text-foreground">单店治理开关与 T+N 延迟结转</span>
                <Badge v-if="selectedMerchant.productAuditExempt" variant="info">商品免审已开启</Badge>
              </div>
              <label class="flex items-center gap-2 text-xs text-foreground cursor-pointer">
                <input
                  v-model="auditExemptInput"
                  type="checkbox"
                  class="size-4 rounded border-border"
                  data-testid="merchant-audit-exempt-checkbox"
                />
                <span>开启单店商品免审（product_audit_exempt：发布即自动上架）</span>
              </label>
              <div class="space-y-1">
                <label class="text-xs font-medium text-foreground">结算延迟天数 T+N (0~90天，留空使用平台默认)</label>
                <Input
                  v-model="settlementDelayInput"
                  type="number"
                  min="0"
                  max="90"
                  placeholder="例如 7"
                  data-testid="merchant-settlement-delay-input"
                />
              </div>
              <p
                v-if="governanceError"
                role="alert"
                class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
              >
                {{ governanceError }}
              </p>
              <div class="flex justify-end">
                <IdempotentButton size="sm" data-testid="save-merchant-governance-btn" :action="handleUpdateGovernance">
                  保存治理配置
                </IdempotentButton>
              </div>
            </div>

            <!-- S2 Merchant Security Deposit (MERCHANT_DEPOSIT) -->
            <div v-if="merchantDeposit" data-testid="merchant-deposit-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <p class="text-xs font-semibold text-foreground">商户保证金（MERCHANT_DEPOSIT）</p>
                  <p class="mt-0.5 text-[11px] text-muted-foreground">
                    独立负债科目复式记账闭环，支持缴纳、退还与违约扣罚。
                  </p>
                </div>
                <div v-if="canWrite" class="flex flex-wrap items-center gap-1.5">
                  <Button type="button" size="sm" variant="outline" data-testid="deposit-pay-btn" @click="openDepositModal('PAY')">
                    缴纳
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    :disabled="merchantDeposit.depositBalanceCents <= 0"
                    data-testid="deposit-refund-btn"
                    @click="openDepositModal('REFUND')"
                  >
                    退还
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="destructive"
                    :disabled="merchantDeposit.depositBalanceCents <= 0"
                    data-testid="deposit-forfeit-btn"
                    @click="openDepositModal('FORFEIT')"
                  >
                    扣罚
                  </Button>
                </div>
              </div>
              <div class="flex items-center justify-between rounded-lg border border-border bg-muted/30 px-3.5 py-2.5 text-xs">
                <span class="text-muted-foreground">当前保证金余额</span>
                <span class="text-base font-semibold" data-testid="admin-merchant-deposit-balance">
                  <MoneyText :cents="merchantDeposit.depositBalanceCents" tone="positive" />
                </span>
              </div>
              <div v-if="(merchantDeposit.logs?.items?.length ?? 0) > 0" class="space-y-1.5">
                <div
                  v-for="log in merchantDeposit.logs.items"
                  :key="log.id"
                  class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
                >
                  <div class="flex items-center gap-2">
                    <StatusBadge :status="log.changeType" />
                    <span class="text-muted-foreground">{{ log.remark || log.idempotencyKey }}</span>
                  </div>
                  <div class="flex items-center gap-3">
                    <MoneyText :cents="log.deltaCents" show-plus tone="auto" />
                    <span class="text-muted-foreground">余额 <MoneyText :cents="log.balanceAfterCents" /></span>
                    <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
                  </div>
                </div>
              </div>
            </div>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <ConfirmDialog
      v-model:open="rejectAppOpen"
      title="驳回商户入驻申请"
      description="驳回后申请人可重新修改资料再次提交，请填写明确的驳回原因。"
      tone="danger"
      :show-reason="true"
      :reason-required="true"
      reason-label="驳回原因"
      confirm-text="确认驳回"
      :on-confirm="handleRejectApp"
    />

    <ConfirmDialog
      v-model:open="statusConfirmOpen"
      :title="targetStatus === 'FROZEN' ? '确认冻结该商户？' : targetStatus === 'CLOSED' ? '确认闭店清退该商户？' : '确认解冻该商户？'"
      :description="
        targetStatus === 'FROZEN'
          ? '警告：冻结商户将立即踢出该商户全部在线操作员（Redis 会话瞬时失效），并拦截所有新下单与提现申请！'
          : targetStatus === 'CLOSED'
            ? '清退前置校验：必须无在途订单、无未结售后、且追偿欠款（MERCHANT_CLAWBACK_RECEIVABLE）为 0。'
            : '解冻后商户操作员可重新登录，恢复正常接单与提现。'
      "
      :tone="targetStatus === 'ACTIVE' ? 'default' : 'danger'"
      :confirm-text="targetStatus === 'FROZEN' ? '确认立即冻结' : targetStatus === 'CLOSED' ? '确认闭店清退' : '确认解冻'"
      :on-confirm="executeMerchantStatus"
    />

    <!-- Deposit Operation Modal -->
    <Dialog v-model:open="depositOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>
            {{ depositAction === 'PAY' ? '缴纳商户保证金' : depositAction === 'REFUND' ? '退还商户保证金' : '扣罚商户保证金' }}
          </DialogTitle>
          <DialogDescription>
            执行复式记账操作（MERCHANT_DEPOSIT），相同幂等键可安全重试。
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-4 py-1">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">金额（元）</label>
            <MoneyInput
              v-model="depositAmountCents"
              :min-cents="1"
              data-testid="deposit-amount-input"
              @update:valid="depositAmountValid = $event"
            />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">备注（可选）</label>
            <Textarea v-model="depositRemark" placeholder="输入保证金业务说明" data-testid="deposit-remark-input" />
          </div>
          <p v-if="depositError" role="alert" class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger">
            {{ depositError }}
          </p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="depositOpen = false">取消</Button>
          <IdempotentButton data-testid="deposit-submit-btn" :action="handleOperateDeposit">
            确认提交
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Offline Debt Repayment Modal -->
    <Dialog v-model:open="repayOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>登记商户线下还款</DialogTitle>
          <DialogDescription>
            核销商户线下现金还款（Dr PLATFORM_CASH_CLEARING:1 / Cr MERCHANT_CLAWBACK_RECEIVABLE）。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4 py-1">
          <div class="rounded-lg border border-border bg-muted/30 p-3 text-xs">
            当前待抵扣欠款：
            <MoneyText :cents="merchantDebt?.debtBalanceCents ?? 0" tone="negative" class="font-semibold" />
          </div>

          <div class="space-y-1.5">
            <label for="repay-amount-input" class="text-xs font-medium text-foreground">还款金额（元）</label>
            <MoneyInput
              id="repay-amount-input"
              v-model="repayAmountCents"
              :min-cents="1"
              data-testid="repay-amount-input"
              @update:valid="repayAmountValid = $event"
            />
          </div>

          <div class="space-y-1.5">
            <label for="repay-remark-input" class="text-xs font-medium text-foreground">备注（可选）</label>
            <Textarea
              id="repay-remark-input"
              v-model="repayRemark"
              placeholder="如：对公转账回执号 TX-2026-001"
              data-testid="repay-remark-input"
            />
          </div>

          <div class="flex items-center justify-between gap-2 rounded-lg border border-border bg-muted/40 px-3 py-2 text-xs">
            <div class="flex items-center gap-2 min-w-0">
              <KeyRound class="size-3.5 shrink-0 text-muted-foreground" />
              <code class="truncate font-mono text-foreground">{{ repayIdempotencyKey }}</code>
            </div>
            <Button type="button" variant="ghost" size="sm" class="h-6 px-2 text-xs" @click="refreshRepayIdempotencyKey">
              换新键
            </Button>
          </div>

          <p
            v-if="repayReplayNotice"
            data-testid="repay-debt-replay-notice"
            class="rounded-md bg-info/10 px-3 py-2 text-xs text-info"
          >
            {{ repayReplayNotice }}
          </p>

          <p
            v-if="repayError"
            role="alert"
            data-testid="repay-debt-error"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ repayError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="repayOpen = false">取消</Button>
          <IdempotentButton data-testid="repay-debt-submit-btn" :action="handleRepayDebt">
            确认登记还款
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { Lock, RefreshCw, Store, Unlock } from '@lucide/vue'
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
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type MerchantDebtSummaryView,
  type MerchantDepositSummaryView,
  type MerchantView,
} from '@/api/b2b2cApi'
import { useAuthStore } from '@/stores/auth'
import MerchantApplicationsTab from './MerchantApplicationsTab.vue'
import MerchantGovernanceDialog from './MerchantGovernanceDialog.vue'
import MerchantDepositDrawer from './MerchantDepositDrawer.vue'

const auth = useAuthStore()
const b2b2cApi = createB2b2cAdminApi()

const activeTab = ref('applications')
const appsTabRef = ref<InstanceType<typeof MerchantApplicationsTab> | null>(null)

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

const merchantDrawerOpen = ref(false)
const merchantDetailLoading = ref(false)
const selectedMerchant = shallowRef<MerchantView | null>(null)
const merchantDeposit = shallowRef<MerchantDepositSummaryView | null>(null)
const merchantDebt = shallowRef<MerchantDebtSummaryView | null>(null)
const statusConfirmOpen = ref(false)
const targetStatus = ref<'FROZEN' | 'ACTIVE' | 'CLOSED'>('FROZEN')

function formatBpsPercent(bps: number | null | undefined): string {
  if (bps === null || bps === undefined) return '—'
  const whole = Math.floor(bps / 100)
  const frac = String(bps % 100).padStart(2, '0')
  return `${bps} bps (${whole}.${frac}%)`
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

async function openMerchantDrawer(merchant: MerchantView) {
  merchantDrawerOpen.value = true
  merchantDetailLoading.value = true
  merchantDebt.value = null
  merchantDeposit.value = null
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
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载商户详情失败')
  } finally {
    merchantDetailLoading.value = false
  }
}

function handleMerchantUpdated(fresh: MerchantView) {
  selectedMerchant.value = fresh
  void fetchMerchants()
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
  void fetchMerchants()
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
        @click="activeTab === 'applications' ? appsTabRef?.refresh() : fetchMerchants()"
      >
        <RefreshCw :class="{ 'animate-spin': appsTabRef?.loading || merchantsLoading }" />
        刷新列表
      </Button>
    </div>

    <Tabs v-model="activeTab">
      <TabsList>
        <TabsTrigger value="applications" data-testid="tab-applications">入驻申请队列</TabsTrigger>
        <TabsTrigger value="merchants" data-testid="tab-merchants">已入驻商户列表</TabsTrigger>
      </TabsList>

      <TabsContent value="applications">
        <MerchantApplicationsTab ref="appsTabRef" :can-audit="canAudit" @approved="fetchMerchants" />
      </TabsContent>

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

            <MerchantGovernanceDialog
              :merchant="selectedMerchant"
              :can-write="canWrite"
              :can-read-settlement="canReadSettlement"
              :can-payout="canPayout"
              :initial-debt="merchantDebt"
              @updated="handleMerchantUpdated"
            />

            <MerchantDepositDrawer
              :merchant="selectedMerchant"
              :can-write="canWrite"
              :initial-deposit="merchantDeposit"
              @updated="handleMerchantUpdated"
            />
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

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
  </div>
</template>

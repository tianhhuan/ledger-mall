<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { ChevronDown, ChevronRight, Download, Play, Plus, ReceiptText, RefreshCw, XCircle } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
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
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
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
  Tabs,
  TabsContent,
  TabsList,
  TabsTrigger,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type MerchantView,
  type SettlementDetailView,
  type SettlementJobRunView,
  type SettlementStatus,
} from '@/api/b2b2cApi'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const b2b2cApi = createB2b2cAdminApi()

const activeTab = ref('statements')
const canWrite = computed(() => auth.hasPermission('mall:settlement:write'))

const merchants = shallowRef<MerchantView[]>([])

// Settlements list
const loading = ref(true)
const errorMessage = ref('')
const settlements = shallowRef<SettlementDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const expandedIds = ref<Set<string>>(new Set())

const filters = reactive({
  merchantId: '',
  status: '' as '' | SettlementStatus,
})

// Generate manual settlement modal
const genOpen = ref(false)
const genError = ref('')
const genForm = reactive({
  merchantId: '',
  periodStartLocal: '',
  periodEndLocal: '',
})

// Batch Jobs tab
const jobsLoading = ref(true)
const jobsError = ref('')
const jobs = shallowRef<SettlementJobRunView[]>([])
const jobsTotal = ref(0)
const jobsPage = ref(1)
const jobConflictNotice = ref('')

function toLocalDateTimeInput(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

function toggleExpand(id: string) {
  const next = new Set(expandedIds.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expandedIds.value = next
}

async function fetchMerchants() {
  try {
    const res = await b2b2cApi.listMerchants({ page: 1, pageSize: 100 })
    merchants.value = res.items
  } catch {
    // Non-fatal
  }
}

async function fetchSettlements() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await b2b2cApi.listSettlements({
      page: page.value,
      pageSize,
      merchantId: filters.merchantId.trim() || undefined,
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

async function fetchJobs() {
  jobsLoading.value = true
  jobsError.value = ''
  try {
    const res = await b2b2cApi.listSettlementJobs({ page: jobsPage.value, pageSize })
    jobs.value = res.items
    jobsTotal.value = res.total
  } catch (error) {
    jobsError.value = error instanceof Error ? error.message : '加载批量结算任务日志失败'
  } finally {
    jobsLoading.value = false
  }
}

function openGenerateModal() {
  genError.value = ''
  const now = new Date()
  const dayAgo = new Date(now.getTime() - 24 * 60 * 60 * 1000)
  genForm.merchantId = merchants.value[0]?.merchantId ?? ''
  genForm.periodStartLocal = toLocalDateTimeInput(dayAgo)
  genForm.periodEndLocal = toLocalDateTimeInput(now)
  genOpen.value = true
}

async function handleGenerateSettlement() {
  genError.value = ''
  const merchantId = genForm.merchantId.trim()
  if (!merchantId) {
    genError.value = '请选择或输入商户 ID'
    return
  }
  const startTs = Date.parse(genForm.periodStartLocal)
  const endTs = Date.parse(genForm.periodEndLocal)
  if (Number.isNaN(startTs) || Number.isNaN(endTs) || endTs <= startTs) {
    genError.value = '请选择合法的账期时间范围（结束时间晚于开始时间）'
    return
  }

  try {
    const created = await b2b2cApi.generateSettlement({
      merchantId,
      periodStart: new Date(startTs).toISOString(),
      periodEnd: new Date(endTs).toISOString(),
    })
    toast.success(`结算单 ${created.settlement.settlementNo} 生成成功`)
    genOpen.value = false
    await fetchSettlements()
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_SETTLEMENT_EMPTY_PERIOD') {
        genError.value = `该账期内无待结算订单或售后单（409 MALL_SETTLEMENT_EMPTY_PERIOD）：${error.message}`
        return
      }
      genError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    genError.value = error instanceof Error ? error.message : '生成结算单失败'
  }
}

async function handleRunBatchJob() {
  jobConflictNotice.value = ''
  try {
    const run = await b2b2cApi.runSettlementJob()
    toast.success(
      `批量结算完成（${run.runNo}）：总商户 ${run.totalMerchants}，生成 ${run.generatedCount}，空账期跳过 ${run.skippedEmptyCount}`,
    )
    jobsPage.value = 1
    await Promise.all([fetchJobs(), fetchSettlements()])
  } catch (error) {
    if (error instanceof ApiError && (error.status === 409 || error.errorCode === 'MALL_SETTLEMENT_JOB_RUNNING')) {
      const msg = '已有批量结算任务正在执行（409 MALL_SETTLEMENT_JOB_RUNNING），请稍后刷新查看。'
      jobConflictNotice.value = msg
      toast.warning(msg)
      return
    }
    toast.error(error instanceof Error ? error.message : '触发批量结算任务失败')
  }
}

const exportingCsv = ref(false)

async function handleExportSettlementsCsv() {
  if (exportingCsv.value) return
  exportingCsv.value = true
  try {
    const res = await b2b2cApi.exportSettlementsCsv({
      merchantId: filters.merchantId.trim() || undefined,
      status: filters.status || undefined,
    })
    toast.success(`已导出 ${res.filename}`)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '导出结算单 CSV 失败')
  } finally {
    exportingCsv.value = false
  }
}

async function handleCancelSettlement(settlementNo: string) {
  try {
    await b2b2cApi.cancelSettlement(settlementNo)
    toast.success(`结算单 ${settlementNo} 已取消并释放关联明细`)
    await fetchSettlements()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '取消结算单失败')
  }
}

onMounted(() => {
  void Promise.all([fetchMerchants(), fetchSettlements(), fetchJobs()])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">结算对账单与批量任务</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          查看商户周期结算单明细、手工生成指定账期对账单，并巡检全平台自动批量结算记录。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Button
          type="button"
          variant="outline"
          size="sm"
          @click="activeTab === 'statements' ? fetchSettlements() : fetchJobs()"
        >
          <RefreshCw :class="{ 'animate-spin': loading || jobsLoading }" />
          刷新
        </Button>
        <Button
          v-if="activeTab === 'statements'"
          type="button"
          variant="outline"
          size="sm"
          :disabled="exportingCsv"
          data-testid="admin-export-settlements-csv-btn"
          @click="handleExportSettlementsCsv"
        >
          <Download class="size-4" />
          {{ exportingCsv ? '导出中...' : '导出结算单 CSV' }}
        </Button>
        <Button
          v-if="canWrite && activeTab === 'statements'"
          type="button"
          size="sm"
          data-testid="open-generate-settlement-btn"
          @click="openGenerateModal"
        >
          <Plus class="size-4" />
          手工生成结算单
        </Button>
        <IdempotentButton
          v-if="canWrite && activeTab === 'jobs'"
          size="sm"
          data-testid="run-batch-settlement-btn"
          :action="handleRunBatchJob"
        >
          <Play class="size-3.5" />
          立即执行批量结算
        </IdempotentButton>
      </div>
    </div>

    <Tabs v-model="activeTab">
      <TabsList>
        <TabsTrigger value="statements" data-testid="tab-settlements">商户结算对账单</TabsTrigger>
        <TabsTrigger value="jobs" data-testid="tab-settlement-jobs">自动批量任务运行记录</TabsTrigger>
      </TabsList>

      <!-- Tab 1: Statements -->
      <TabsContent value="statements" class="space-y-4">
        <Card>
          <CardContent class="grid gap-3 p-4 sm:grid-cols-3">
            <Select v-model="filters.merchantId" @change="() => { page = 1; fetchSettlements() }">
              <option value="">全部商户</option>
              <option v-for="m in merchants" :key="m.merchantId" :value="m.merchantId">
                {{ m.merchantId }} · {{ m.merchantName }}
              </option>
            </Select>
            <Select
              v-model="filters.status"
              :options="[
                { label: '全部结算状态', value: '' },
                { label: '已生成 (GENERATED)', value: 'GENERATED' },
                { label: '商户已确认 (CONFIRMED)', value: 'CONFIRMED' },
                { label: '待打款 (PAYOUT_PENDING)', value: 'PAYOUT_PENDING' },
                { label: '已打款 (PAID)', value: 'PAID' },
                { label: '已取消 (CANCELLED)', value: 'CANCELLED' },
              ]"
              @change="() => { page = 1; fetchSettlements() }"
            />
            <div class="flex items-center gap-2">
              <Button type="button" size="sm" class="flex-1" @click="() => { page = 1; fetchSettlements() }">
                筛选
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                @click="() => { filters.merchantId = ''; filters.status = ''; page = 1; fetchSettlements() }"
              >
                重置
              </Button>
            </div>
          </CardContent>
        </Card>

        <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchSettlements" />

        <Card v-else>
          <CardHeader>
            <CardTitle>商户结算对账单</CardTitle>
            <CardDescription>共 {{ total }} 份结算单（点击行可展开订单/售后明细）</CardDescription>
          </CardHeader>

          <CardContent class="p-0">
            <div v-if="loading" class="space-y-2 p-5">
              <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
            </div>

            <div v-else-if="settlements.length === 0" class="p-5">
              <EmptyState title="暂无结算对账单" description="点击「手工生成结算单」或执行批量结算后将在此展示。">
                <template #icon>
                  <ReceiptText class="size-5" />
                </template>
              </EmptyState>
            </div>

            <div v-else class="overflow-x-auto">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead class="w-10" />
                    <TableHead>结算单号 / 商户</TableHead>
                    <TableHead>账期起止</TableHead>
                    <TableHead class="text-right">单量 (订/售)</TableHead>
                    <TableHead class="text-right">订单毛基数</TableHead>
                    <TableHead class="text-right">平台佣金</TableHead>
                    <TableHead class="text-right">售后扣回</TableHead>
                    <TableHead class="text-right">结算净额</TableHead>
                    <TableHead class="text-right">账本快照</TableHead>
                    <TableHead>状态</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <template v-for="row in settlements" :key="row.settlement.id">
                    <TableRow class="cursor-pointer" @click="toggleExpand(row.settlement.id)">
                      <TableCell>
                        <ChevronDown v-if="expandedIds.has(row.settlement.id)" class="size-4 text-muted-foreground" />
                        <ChevronRight v-else class="size-4 text-muted-foreground" />
                      </TableCell>
                      <TableCell>
                        <p class="font-mono text-xs font-medium text-foreground">{{ row.settlement.settlementNo }}</p>
                        <p class="font-mono text-[11px] text-muted-foreground">商户 {{ row.settlement.merchantId }}</p>
                      </TableCell>
                      <TableCell class="text-xs">
                        <div><UtcDateTime :value="row.settlement.periodStart" /></div>
                        <div class="text-muted-foreground">至 <UtcDateTime :value="row.settlement.periodEnd" /></div>
                      </TableCell>
                      <TableCell class="text-right text-xs tabular-nums">
                        {{ row.settlement.orderCount }} / {{ row.settlement.afterSaleCount }}
                      </TableCell>
                      <TableCell class="text-right">
                        <MoneyText :cents="row.settlement.grossOrderAmountCents" />
                      </TableCell>
                      <TableCell class="text-right">
                        <MoneyText :cents="row.settlement.commissionCents" />
                      </TableCell>
                      <TableCell class="text-right">
                        <MoneyText :cents="row.settlement.refundClawbackCents" />
                      </TableCell>
                      <TableCell class="text-right font-semibold">
                        <MoneyText :cents="row.settlement.netSettlementCents" tone="auto" />
                      </TableCell>
                      <TableCell class="text-right">
                        <MoneyText :cents="row.settlement.ledgerBalanceSnapshotCents" />
                      </TableCell>
                      <TableCell>
                        <div class="flex items-center gap-2">
                          <StatusBadge :status="row.settlement.status" />
                          <Button
                            v-if="canWrite && (row.settlement.status === 'GENERATED' || row.settlement.status === 'CONFIRMED')"
                            type="button"
                            size="sm"
                            variant="ghost"
                            :data-testid="`cancel-settlement-btn-${row.settlement.settlementNo}`"
                            @click.stop="handleCancelSettlement(row.settlement.settlementNo)"
                          >
                            <XCircle class="size-3.5 text-danger" />
                            取消
                          </Button>
                        </div>
                      </TableCell>
                    </TableRow>

                    <TableRow v-if="expandedIds.has(row.settlement.id)">
                      <TableCell colspan="10" class="bg-muted/30 p-4 space-y-3">
                        <div
                          data-testid="settlement-debt-snapshot-summary"
                          class="grid gap-3 rounded-lg border border-border bg-card p-3 text-xs sm:grid-cols-3"
                        >
                          <div>
                            <span class="text-muted-foreground">账期仲裁垫付欠款：</span>
                            <MoneyText
                              data-testid="settlement-debt-advance"
                              :cents="row.settlement.debtAdvanceCents ?? 0"
                            />
                          </div>
                          <div>
                            <span class="text-muted-foreground">账期订单自动抵扣：</span>
                            <MoneyText
                              data-testid="settlement-debt-offset"
                              :cents="row.settlement.debtOffsetCents ?? 0"
                            />
                          </div>
                          <div>
                            <span class="text-muted-foreground">期末追偿欠款快照：</span>
                            <MoneyText
                              data-testid="settlement-debt-balance-snapshot"
                              :cents="row.settlement.debtBalanceSnapshotCents ?? 0"
                            />
                          </div>
                        </div>
                        <p class="mb-2 text-xs font-semibold text-foreground">
                          结算明细行（{{ row.items.length }} 笔）
                        </p>
                        <div v-if="row.items.length === 0" class="text-xs text-muted-foreground">无明细项</div>
                        <div v-else class="overflow-x-auto rounded-lg border border-border bg-card">
                          <Table>
                            <TableHeader>
                              <TableRow>
                                <TableHead>类型</TableHead>
                                <TableHead>业务单号</TableHead>
                                <TableHead>关联订单</TableHead>
                                <TableHead class="text-right">毛基数</TableHead>
                                <TableHead class="text-right">平台补贴</TableHead>
                                <TableHead class="text-right">佣金</TableHead>
                                <TableHead class="text-right">净影响</TableHead>
                                <TableHead>业务结算时间</TableHead>
                              </TableRow>
                            </TableHeader>
                            <TableBody>
                              <TableRow v-for="item in row.items" :key="item.id">
                                <TableCell>
                                  <Badge variant="outline">{{ item.itemType }}</Badge>
                                </TableCell>
                                <TableCell class="font-mono text-xs">{{ item.bizNo }}</TableCell>
                                <TableCell class="font-mono text-xs text-muted-foreground">{{ item.orderNo }}</TableCell>
                                <TableCell class="text-right"><MoneyText :cents="item.grossAmountCents" /></TableCell>
                                <TableCell class="text-right"><MoneyText :cents="item.platformPromoCents" /></TableCell>
                                <TableCell class="text-right"><MoneyText :cents="item.commissionCents" /></TableCell>
                                <TableCell class="text-right font-medium">
                                  <MoneyText :cents="item.netImpactCents" tone="auto" />
                                </TableCell>
                                <TableCell><UtcDateTime :value="item.bizSettledAt" /></TableCell>
                              </TableRow>
                            </TableBody>
                          </Table>
                        </div>
                      </TableCell>
                    </TableRow>
                  </template>
                </TableBody>
              </Table>
            </div>

            <Pagination
              v-model:page="page"
              :page-size="pageSize"
              :total="total"
              :disabled="loading"
              @change="fetchSettlements"
            />
          </CardContent>
        </Card>
      </TabsContent>

      <!-- Tab 2: Batch Jobs -->
      <TabsContent value="jobs" class="space-y-4">
        <div
          v-if="jobConflictNotice"
          role="status"
          class="rounded-xl border border-warning/35 bg-warning/10 px-4 py-3 text-sm text-warning"
        >
          {{ jobConflictNotice }}
        </div>

        <ErrorState v-if="jobsError && !jobsLoading" :message="jobsError" @retry="fetchJobs" />

        <Card v-else>
          <CardHeader>
            <CardTitle>批量结算任务审计日志（mall_settlement_job_run）</CardTitle>
            <CardDescription>共 {{ jobsTotal }} 次批处理运行记录</CardDescription>
          </CardHeader>

          <CardContent class="p-0">
            <div v-if="jobsLoading" class="space-y-2 p-5">
              <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
            </div>

            <div v-else-if="jobs.length === 0" class="p-5">
              <EmptyState
                title="暂无批量结算运行记录"
                description="点击右上角「立即执行批量结算」可手动触发一次全商户周期结算。"
              />
            </div>

            <div v-else class="overflow-x-auto">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>运行编号</TableHead>
                    <TableHead>触发方式</TableHead>
                    <TableHead>账期窗口</TableHead>
                    <TableHead class="text-right">扫描商户</TableHead>
                    <TableHead class="text-right">生成</TableHead>
                    <TableHead class="text-right">空账期跳过</TableHead>
                    <TableHead class="text-right">失败</TableHead>
                    <TableHead>完成时间</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow v-for="run in jobs" :key="run.id" data-testid="settlement-job-row">
                    <TableCell class="font-mono text-xs font-medium text-foreground">{{ run.runNo }}</TableCell>
                    <TableCell>
                      <StatusBadge :status="run.triggerType" />
                    </TableCell>
                    <TableCell class="text-xs">
                      <div><UtcDateTime :value="run.periodStart" /></div>
                      <div class="text-muted-foreground">至 <UtcDateTime :value="run.periodEnd" /></div>
                    </TableCell>
                    <TableCell class="text-right tabular-nums">{{ run.totalMerchants }}</TableCell>
                    <TableCell class="text-right font-medium tabular-nums text-success">
                      {{ run.generatedCount }}
                    </TableCell>
                    <TableCell class="text-right tabular-nums text-muted-foreground">
                      {{ run.skippedEmptyCount }}
                    </TableCell>
                    <TableCell
                      class="text-right tabular-nums"
                      :class="run.failedCount > 0 ? 'font-semibold text-danger' : 'text-muted-foreground'"
                    >
                      {{ run.failedCount }}
                    </TableCell>
                    <TableCell>
                      <UtcDateTime :value="run.finishedAt" />
                    </TableCell>
                  </TableRow>
                </TableBody>
              </Table>
            </div>

            <Pagination
              v-model:page="jobsPage"
              :page-size="pageSize"
              :total="jobsTotal"
              :disabled="jobsLoading"
              @change="fetchJobs"
            />
          </CardContent>
        </Card>
      </TabsContent>
    </Tabs>

    <!-- Manual Generate Settlement Modal -->
    <Dialog v-model:open="genOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">为指定商户手工生成结算单</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            按选定账期汇总商户已结算订单与售后扣回，生成不可变对账单。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">目标商户 *</label>
            <Select v-model="genForm.merchantId">
              <option value="" disabled>请选择商户</option>
              <option v-for="m in merchants" :key="m.merchantId" :value="m.merchantId">
                {{ m.merchantId }} · {{ m.merchantName }}
              </option>
            </Select>
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">账期开始时间 *</label>
            <Input v-model="genForm.periodStartLocal" type="datetime-local" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">账期结束时间 *</label>
            <Input v-model="genForm.periodEndLocal" type="datetime-local" />
          </div>

          <p
            v-if="genError"
            role="alert"
            data-testid="generate-settlement-error"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ genError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="genOpen = false">取消</Button>
          <IdempotentButton data-testid="generate-settlement-submit" :action="handleGenerateSettlement">
            生成结算单
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

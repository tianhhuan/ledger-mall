<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { Plus, RefreshCw, Tag } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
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
  CouponDiscountType,
  CouponTemplateStatus,
  CouponTemplateView,
  FundingParty,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'
import MemberCouponGrantsPanel from './MemberCouponGrantsPanel.vue'

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const templates = shallowRef<CouponTemplateView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  merchantId: '',
  status: '' as '' | CouponTemplateStatus,
})

const canWrite = computed(() => auth.hasPermission('mall:coupon:write'))

const createOpen = ref(false)
const createError = ref('')

function toLocalDateTimeInput(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

const createForm = reactive({
  merchantId: '',
  templateCode: '',
  name: '',
  discountType: 'FIXED_AMOUNT' as CouponDiscountType,
  fundingParty: 'PLATFORM' as FundingParty,
  platformShareBps: 10000 as number | null,
  thresholdCents: 10000 as number | null,
  discountValue: 1000 as number | null,
  maxDiscountCents: 0 as number | null,
  totalQuota: '100',
  perMemberLimit: '1',
  validFromLocal: '',
  validToLocal: '',
})

watch(
  () => createForm.fundingParty,
  (party) => {
    if (party === 'PLATFORM') createForm.platformShareBps = 10000
    else if (party === 'MERCHANT') createForm.platformShareBps = 0
    else if (
      createForm.platformShareBps === null ||
      createForm.platformShareBps <= 0 ||
      createForm.platformShareBps >= 10000
    ) {
      createForm.platformShareBps = 5000
    }
  },
)

watch(
  () => createForm.discountType,
  (dt) => {
    createForm.discountValue = dt === 'FIXED_AMOUNT' ? 1000 : 1000
  },
)

function formatSharePercent(bps: number): string {
  const whole = Math.floor(bps / 100)
  const frac = String(bps % 100).padStart(2, '0')
  return `${whole}.${frac}%`
}

async function fetchTemplates() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listCouponTemplates({
      page: page.value,
      pageSize,
      merchantId: filters.merchantId.trim() || undefined,
      status: filters.status || undefined,
    })
    templates.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载优惠券模板失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchTemplates()
}

function resetFilters() {
  filters.merchantId = ''
  filters.status = ''
  page.value = 1
  void fetchTemplates()
}

function openCreateModal() {
  createError.value = ''
  const now = new Date()
  const nextMonth = new Date(now.getTime() + 30 * 24 * 60 * 60 * 1000)
  createForm.merchantId = ''
  createForm.templateCode = ''
  createForm.name = ''
  createForm.discountType = 'FIXED_AMOUNT'
  createForm.fundingParty = 'PLATFORM'
  createForm.platformShareBps = 10000
  createForm.thresholdCents = 10000
  createForm.discountValue = 1000
  createForm.maxDiscountCents = 0
  createForm.totalQuota = '100'
  createForm.perMemberLimit = '1'
  createForm.validFromLocal = toLocalDateTimeInput(now)
  createForm.validToLocal = toLocalDateTimeInput(nextMonth)
  createOpen.value = true
}

async function handleCreate() {
  createError.value = ''
  const code = createForm.templateCode.trim()
  const name = createForm.name.trim()
  if (!code || !name) {
    createError.value = '请填写优惠券编码和名称'
    return
  }
  if (createForm.thresholdCents === null || createForm.discountValue === null || createForm.discountValue <= 0) {
    createError.value = '请填写合法的使用门槛与优惠面额'
    return
  }
  if (createForm.platformShareBps === null) {
    createError.value = '请填写平台分摊比例 (bps)'
    return
  }

  const totalQuota = Number.parseInt(String(createForm.totalQuota ?? '').trim(), 10)
  const perMemberLimit = Number.parseInt(String(createForm.perMemberLimit ?? '').trim(), 10)
  if (!Number.isFinite(totalQuota) || totalQuota < 1 || !Number.isFinite(perMemberLimit) || perMemberLimit < 1) {
    createError.value = '发行总量与每人限领必须为正整数'
    return
  }

  const validFromTs = Date.parse(createForm.validFromLocal)
  const validToTs = Date.parse(createForm.validToLocal)
  if (Number.isNaN(validFromTs) || Number.isNaN(validToTs) || validToTs <= validFromTs) {
    createError.value = '请选择有效的有效期范围（结束时间必须晚于开始时间）'
    return
  }

  try {
    await api.createCouponTemplate({
      merchantId: createForm.merchantId.trim() || null,
      templateCode: code,
      name,
      discountType: createForm.discountType,
      fundingParty: createForm.fundingParty,
      platformShareBps: createForm.platformShareBps,
      thresholdCents: createForm.thresholdCents,
      discountValue: createForm.discountValue,
      maxDiscountCents: createForm.maxDiscountCents ?? 0,
      totalQuota,
      perMemberLimit,
      validFrom: new Date(validFromTs).toISOString(),
      validTo: new Date(validToTs).toISOString(),
    })
    toast.success(`优惠券模板「${name}」创建成功`)
    createOpen.value = false
    await fetchTemplates()
  } catch (error) {
    if (error instanceof ApiError) {
      createError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    createError.value = error instanceof Error ? error.message : '创建优惠券模板失败'
  }
}

onMounted(() => {
  void fetchTemplates()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">优惠券管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          配置平台/商户/联合出资优惠券模板，精准控制满减门槛、平台分摊基点与发行配额。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchTemplates">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新列表
        </Button>
        <Button
          v-if="canWrite"
          type="button"
          size="sm"
          data-testid="create-coupon-btn"
          @click="openCreateModal"
        >
          <Plus class="size-4" />
          新建优惠券
        </Button>
      </div>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-3">
        <Select
          v-model="filters.status"
          :options="[
            { label: '全部状态', value: '' },
            { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
            { label: '已暂停 (PAUSED)', value: 'PAUSED' },
            { label: '已过期 (EXPIRED)', value: 'EXPIRED' },
          ]"
        />
        <Input v-model="filters.merchantId" placeholder="商户 ID（0 为平台券）" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchTemplates" />

    <Card v-else>
      <CardHeader>
        <CardTitle>优惠券模板列表</CardTitle>
        <CardDescription>共 {{ total }} 个优惠券模板</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="templates.length === 0" class="p-5">
          <EmptyState
            title="暂无优惠券模板"
            description="点击右上角「新建优惠券」发布首张平台或联合优惠券。"
          >
            <template #icon>
              <Tag class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>名称 / 编码</TableHead>
                <TableHead>门槛 / 面额</TableHead>
                <TableHead>出资方与分摊</TableHead>
                <TableHead class="text-right">已领 / 总量</TableHead>
                <TableHead>有效期</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="tpl in templates" :key="tpl.id">
                <TableCell>
                  <p class="font-medium text-foreground">{{ tpl.name }}</p>
                  <p class="font-mono text-xs text-muted-foreground">{{ tpl.templateCode }}</p>
                </TableCell>
                <TableCell>
                  <div class="text-xs text-muted-foreground">
                    满 <MoneyText :cents="tpl.thresholdCents" />
                    <span v-if="tpl.discountType === 'FIXED_AMOUNT'">
                      减 <MoneyText :cents="tpl.discountValue" class="font-semibold text-foreground" />
                    </span>
                    <span v-else class="font-semibold text-foreground">
                      减 {{ formatSharePercent(tpl.discountValue) }}
                    </span>
                  </div>
                </TableCell>
                <TableCell>
                  <div class="flex items-center gap-1.5">
                    <Badge variant="outline">{{ tpl.fundingParty }}</Badge>
                    <span class="text-xs tabular-nums text-muted-foreground">
                      平台 {{ formatSharePercent(tpl.platformShareBps) }}
                    </span>
                  </div>
                </TableCell>
                <TableCell class="text-right tabular-nums">
                  {{ tpl.issuedQty }} / {{ tpl.totalQuota }}
                </TableCell>
                <TableCell class="text-xs">
                  <div><UtcDateTime :value="tpl.validFrom" /></div>
                  <div class="text-muted-foreground">至 <UtcDateTime :value="tpl.validTo" /></div>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="tpl.status" />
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
          @change="fetchTemplates"
        />
      </CardContent>
    </Card>

    <!-- Create Coupon Modal -->
    <Dialog v-model:open="createOpen">
      <DialogContent class="max-w-2xl">
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">新建优惠券模板</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            PLATFORM 平台分摊固定 10000 bps，MERCHANT 固定 0 bps，SHARED 支持 1~9999 bps。
          </DialogDescription>
        </DialogHeader>

        <div class="grid gap-3.5 sm:grid-cols-2">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">模板编码 *</label>
            <Input v-model="createForm.templateCode" placeholder="CPN-2026-SUMMER" data-testid="coupon-code-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">优惠券名称 *</label>
            <Input v-model="createForm.name" placeholder="满100减10自营券" data-testid="coupon-name-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">折扣类型</label>
            <Select
              v-model="createForm.discountType"
              :options="[
                { label: '固定满减 (FIXED_AMOUNT)', value: 'FIXED_AMOUNT' },
                { label: '百分比折扣 (PERCENTAGE)', value: 'PERCENTAGE' },
              ]"
            />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">出资方</label>
            <Select
              v-model="createForm.fundingParty"
              :options="[
                { label: '平台承担 (PLATFORM)', value: 'PLATFORM' },
                { label: '商户承担 (MERCHANT)', value: 'MERCHANT' },
                { label: '联合分摊 (SHARED)', value: 'SHARED' },
              ]"
            />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">使用门槛 (元)</label>
            <MoneyInput v-model="createForm.thresholdCents" data-testid="coupon-threshold-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">
              {{ createForm.discountType === 'FIXED_AMOUNT' ? '减免面额 (元) *' : '折扣比例 (bps, 1000=10%) *' }}
            </label>
            <MoneyInput
              v-if="createForm.discountType === 'FIXED_AMOUNT'"
              v-model="createForm.discountValue"
              :min-cents="1"
              data-testid="coupon-discount-input"
            />
            <BpsInput v-else v-model="createForm.discountValue" :min="1" :max="9999" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">平台分摊比例 (bps)</label>
            <BpsInput
              v-model="createForm.platformShareBps"
              :min="createForm.fundingParty === 'SHARED' ? 1 : 0"
              :max="createForm.fundingParty === 'SHARED' ? 9999 : 10000"
              :disabled="createForm.fundingParty !== 'SHARED'"
            />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">归属商户 ID (留空为平台)</label>
            <Input v-model="createForm.merchantId" placeholder="平台券留空或填 0" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">发行总量 *</label>
            <Input v-model="createForm.totalQuota" type="number" min="1" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">每人限领 *</label>
            <Input v-model="createForm.perMemberLimit" type="number" min="1" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">生效时间 *</label>
            <Input v-model="createForm.validFromLocal" type="datetime-local" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">失效时间 *</label>
            <Input v-model="createForm.validToLocal" type="datetime-local" />
          </div>
        </div>

        <p
          v-if="createError"
          role="alert"
          class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
        >
          {{ createError }}
        </p>

        <DialogFooter>
          <Button type="button" variant="outline" @click="createOpen = false">取消</Button>
          <IdempotentButton data-testid="coupon-create-submit" :action="handleCreate">
            创建优惠券
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
    <MemberCouponGrantsPanel />
  </div>
</template>

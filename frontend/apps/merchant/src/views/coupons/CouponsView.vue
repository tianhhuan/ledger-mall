<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { Plus, RefreshCw, Tag } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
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
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const items = shallowRef<CouponTemplateView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const statusFilter = ref<'ALL' | CouponTemplateStatus>('ALL')

const modalOpen = ref(false)
const saving = ref(false)
const formError = ref('')

function defaultLocalDatetime(offsetDays: number): string {
  const d = new Date(Date.now() + offsetDays * 24 * 60 * 60 * 1000)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

const form = reactive({
  templateCode: '',
  name: '',
  discountType: 'FIXED_AMOUNT' as CouponDiscountType,
  thresholdCents: 5000 as number | null,
  discountValue: 1000 as number | null,
  discountBpsInput: '8500',
  maxDiscountCents: 0 as number | null,
  totalQuota: '100',
  perMemberLimit: '1',
  validFromLocal: defaultLocalDatetime(0),
  validToLocal: defaultLocalDatetime(30),
})

const statusOptions = [
  { label: '全部状态', value: 'ALL' },
  { label: '生效中 (ACTIVE)', value: 'ACTIVE' },
  { label: '已暂停 (PAUSED)', value: 'PAUSED' },
  { label: '已过期 (EXPIRED)', value: 'EXPIRED' },
]

const discountTypeOptions = [
  { label: '满减券 (FIXED_AMOUNT)', value: 'FIXED_AMOUNT' },
  { label: '折扣券 (PERCENTAGE)', value: 'PERCENTAGE' },
]

async function fetchTemplates() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listCouponTemplates({
      page: page.value,
      pageSize,
      status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
    })
    items.value = res.items
    total.value = res.total
  } catch (err) {
    errorMessage.value = err instanceof ApiError ? err.message : '加载优惠券模板失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  form.templateCode = ''
  form.name = ''
  form.discountType = 'FIXED_AMOUNT'
  form.thresholdCents = 5000
  form.discountValue = 1000
  form.discountBpsInput = '8500'
  form.maxDiscountCents = 0
  form.totalQuota = '100'
  form.perMemberLimit = '1'
  form.validFromLocal = defaultLocalDatetime(0)
  form.validToLocal = defaultLocalDatetime(30)
  formError.value = ''
  modalOpen.value = true
}

function toUtcIso(localVal: string): string | null {
  const ms = Date.parse(localVal)
  if (!Number.isFinite(ms)) return null
  return new Date(ms).toISOString()
}

async function submitCreate() {
  formError.value = ''
  if (!form.templateCode.trim() || !form.name.trim()) {
    formError.value = '请填写模板编码与名称'
    return
  }
  const totalQuota = Number(form.totalQuota)
  const perMemberLimit = Number(form.perMemberLimit)
  if (!Number.isInteger(totalQuota) || totalQuota <= 0) {
    formError.value = '发放总量必须为正整数'
    return
  }
  if (!Number.isInteger(perMemberLimit) || perMemberLimit <= 0) {
    formError.value = '每人限领必须为正整数'
    return
  }
  const discountValue =
    form.discountType === 'FIXED_AMOUNT'
      ? Number(form.discountValue ?? 0)
      : Number(form.discountBpsInput)
  if (!Number.isInteger(discountValue) || discountValue <= 0) {
    formError.value = '优惠力度必须为正整数'
    return
  }
  if (form.discountType === 'PERCENTAGE' && (discountValue <= 0 || discountValue >= 10000)) {
    formError.value = '折扣 BPS 需在 1 ~ 9999 之间（例如 8500 表示 85 折）'
    return
  }
  const validFrom = toUtcIso(form.validFromLocal)
  const validTo = toUtcIso(form.validToLocal)
  if (!validFrom || !validTo || validTo <= validFrom) {
    formError.value = '请检查有效时间范围，结束时间必须晚于开始时间'
    return
  }

  saving.value = true
  try {
    await api.createCouponTemplate({
      templateCode: form.templateCode.trim(),
      name: form.name.trim(),
      discountType: form.discountType,
      fundingParty: 'MERCHANT',
      platformShareBps: 0,
      thresholdCents: Math.max(0, form.thresholdCents ?? 0),
      discountValue,
      maxDiscountCents: Math.max(0, form.maxDiscountCents ?? 0),
      totalQuota,
      perMemberLimit,
      validFrom,
      validTo,
    })
    toast.success('店铺优惠券模板创建成功')
    modalOpen.value = false
    await fetchTemplates()
  } catch (err) {
    formError.value = err instanceof ApiError ? err.message : '创建优惠券失败'
  } finally {
    saving.value = false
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
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">店铺优惠券管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          商户自建全店营销优惠券（强制 <code class="font-mono">MERCHANT</code> 出资、平台分摊 <code class="font-mono">0%</code>），发行后顾客可在商城领券中心领取。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button variant="outline" size="sm" @click="fetchTemplates">
          <RefreshCw class="size-4" />
          刷新
        </Button>
        <Button data-testid="create-coupon-template-btn" size="sm" @click="openCreate">
          <Plus class="size-4" />
          新建店铺优惠券
        </Button>
      </div>
    </div>

    <Card>
      <CardHeader class="flex-row items-center justify-between gap-3">
        <CardTitle class="flex items-center gap-2 text-base">
          <Tag class="size-4 text-primary" />
          本店优惠券模板
        </CardTitle>
        <div class="w-44">
          <Select
            v-model="statusFilter"
            :options="statusOptions"
            @update:model-value="() => { page = 1; void fetchTemplates() }"
          />
        </div>
      </CardHeader>
      <CardContent>
        <div v-if="loading" class="space-y-2 py-4">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <ErrorState v-else-if="errorMessage" :description="errorMessage" @retry="fetchTemplates" />
        <EmptyState
          v-else-if="items.length === 0"
          title="暂无店铺优惠券"
          description="点击右上角“新建店铺优惠券”创建全额商户出资的活动券。"
        />
        <template v-else>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>名称 / 编码</TableHead>
                <TableHead>优惠类型与力度</TableHead>
                <TableHead>出资方</TableHead>
                <TableHead>已领 / 配额</TableHead>
                <TableHead>有效期 (UTC)</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="tpl in items" :key="tpl.id">
                <TableCell>
                  <p class="font-medium text-foreground">{{ tpl.name }}</p>
                  <p class="font-mono text-xs text-muted-foreground">{{ tpl.templateCode }}</p>
                </TableCell>
                <TableCell class="text-xs">
                  <div class="font-medium text-foreground">
                    <template v-if="tpl.discountType === 'FIXED_AMOUNT'">
                      满 <MoneyText :cents="tpl.thresholdCents" /> 减
                      <MoneyText :cents="tpl.discountValue" />
                    </template>
                    <template v-else>
                      满 <MoneyText :cents="tpl.thresholdCents" /> 享 {{ (tpl.discountValue / 1000).toFixed(1) }} 折
                      <span v-if="tpl.maxDiscountCents > 0" class="text-muted-foreground">
                        (封顶 <MoneyText :cents="tpl.maxDiscountCents" />)
                      </span>
                    </template>
                  </div>
                </TableCell>
                <TableCell>
                  <Badge variant="outline">
                    {{ tpl.fundingParty }} ({{ tpl.platformShareBps }} bps)
                  </Badge>
                </TableCell>
                <TableCell class="font-mono text-xs">
                  {{ tpl.issuedQty }} / {{ tpl.totalQuota }}
                  <span class="text-muted-foreground">(限{{ tpl.perMemberLimit }}/人)</span>
                </TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  <div>起：<UtcDateTime :value="tpl.validFrom" /></div>
                  <div>止：<UtcDateTime :value="tpl.validTo" /></div>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="tpl.status" />
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>

          <Pagination
            v-if="total > pageSize"
            class="mt-4"
            :page="page"
            :page-size="pageSize"
            :total="total"
            @update:page="(p) => { page = p; void fetchTemplates() }"
          />
        </template>
      </CardContent>
    </Card>

    <Dialog v-model:open="modalOpen">
      <DialogContent class="max-w-lg max-h-[85vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>新建店铺优惠券</DialogTitle>
          <DialogDescription>
            系统固定锁定出资方为 <code class="font-mono">MERCHANT</code>，平台分摊比例 <code class="font-mono">0 bps</code>。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-3">
          <div class="grid gap-3 sm:grid-cols-2">
            <div>
              <label class="text-xs font-medium text-foreground">模板编码</label>
              <Input
                v-model="form.templateCode"
                data-testid="coupon-code-input"
                placeholder="如 SHOP_SAVE10"
                class="mt-1"
              />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">优惠券名称</label>
              <Input
                v-model="form.name"
                data-testid="coupon-name-input"
                placeholder="如 店铺满50减10"
                class="mt-1"
              />
            </div>
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div>
              <label class="text-xs font-medium text-foreground">优惠类型</label>
              <Select v-model="form.discountType" :options="discountTypeOptions" class="mt-1" />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">门槛金额（分）</label>
              <MoneyInput v-model="form.thresholdCents" class="mt-1" />
            </div>
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div v-if="form.discountType === 'FIXED_AMOUNT'">
              <label class="text-xs font-medium text-foreground">减免金额（分）</label>
              <MoneyInput v-model="form.discountValue" class="mt-1" />
            </div>
            <div v-else>
              <label class="text-xs font-medium text-foreground">折扣（BPS，如 8500=85折）</label>
              <Input v-model="form.discountBpsInput" type="number" min="1" max="9999" class="mt-1" />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">最高优惠上限（分，0 不限）</label>
              <MoneyInput v-model="form.maxDiscountCents" class="mt-1" />
            </div>
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div>
              <label class="text-xs font-medium text-foreground">发放总配额</label>
              <Input v-model="form.totalQuota" type="number" min="1" class="mt-1" />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">每人限领张数</label>
              <Input v-model="form.perMemberLimit" type="number" min="1" class="mt-1" />
            </div>
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div>
              <label class="text-xs font-medium text-foreground">生效开始时间</label>
              <Input v-model="form.validFromLocal" type="datetime-local" class="mt-1" />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">失效结束时间</label>
              <Input v-model="form.validToLocal" type="datetime-local" class="mt-1" />
            </div>
          </div>

          <div class="flex items-center justify-between rounded-md border border-border bg-muted/30 px-3 py-2 text-xs">
            <span class="text-muted-foreground">出资约定（不可更改）</span>
            <Badge variant="outline">MERCHANT · platformShareBps = 0</Badge>
          </div>

          <p v-if="formError" class="rounded-md bg-destructive/10 px-3 py-2 text-xs text-destructive">
            {{ formError }}
          </p>
        </div>

        <DialogFooter>
          <Button variant="outline" @click="modalOpen = false">取消</Button>
          <Button data-testid="submit-coupon-template-btn" :loading="saving" @click="submitCreate">
            创建优惠券
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

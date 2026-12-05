<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Pencil, Plus, RefreshCw, Trash2, Truck } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerFooter,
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
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  ShippingChargeType,
  ShippingTemplateDetailView,
  ShippingTemplateStatus,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

interface RuleDraftRow {
  regionCode: string
  firstUnit: string
  firstFeeCents: number | null
  extraUnit: string
  extraFeeCents: number | null
}

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const list = shallowRef<ShippingTemplateDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  merchantId: '',
  status: '' as '' | ShippingTemplateStatus,
})

const canWrite = computed(() => auth.hasPermission('mall:shipping:write'))

const drawerOpen = ref(false)
const isEditing = ref(false)
const editingDetail = shallowRef<ShippingTemplateDetailView | null>(null)
const formError = ref('')

const form = reactive({
  merchantId: '',
  templateCode: '',
  name: '',
  chargeType: 'FLAT' as ShippingChargeType,
  freeThresholdCents: 9900 as number | null,
  status: 'ACTIVE' as ShippingTemplateStatus,
  rules: [] as RuleDraftRow[],
})

function makeRule(regionCode = 'DEFAULT'): RuleDraftRow {
  return {
    regionCode,
    firstUnit: '1',
    firstFeeCents: 1000,
    extraUnit: '1',
    extraFeeCents: 500,
  }
}

async function fetchTemplates() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listShippingTemplates({
      page: page.value,
      pageSize,
      merchantId: filters.merchantId.trim() || undefined,
      status: filters.status || undefined,
    })
    list.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载运费模板失败'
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

function openCreateDrawer() {
  isEditing.value = false
  editingDetail.value = null
  formError.value = ''
  form.merchantId = ''
  form.templateCode = ''
  form.name = ''
  form.chargeType = 'FLAT'
  form.freeThresholdCents = 9900
  form.status = 'ACTIVE'
  form.rules = [makeRule('DEFAULT')]
  drawerOpen.value = true
}

function openEditDrawer(item: ShippingTemplateDetailView) {
  isEditing.value = true
  editingDetail.value = item
  formError.value = ''
  form.merchantId = item.template.merchantId
  form.templateCode = item.template.templateCode
  form.name = item.template.name
  form.chargeType = item.template.chargeType
  form.freeThresholdCents = item.template.freeThresholdCents
  form.status = item.template.status
  form.rules = item.rules.map((r) => ({
    regionCode: r.regionCode,
    firstUnit: String(r.firstUnit),
    firstFeeCents: r.firstFeeCents,
    extraUnit: String(r.extraUnit),
    extraFeeCents: r.extraFeeCents,
  }))
  drawerOpen.value = true
}

function addRuleRow() {
  form.rules.push(makeRule('CN-310000'))
}

function removeRuleRow(idx: number) {
  if (form.rules.length <= 1) return
  form.rules.splice(idx, 1)
}

async function handleSave() {
  formError.value = ''
  const name = form.name.trim()
  const code = form.templateCode.trim()
  if (!name || (!isEditing.value && !code)) {
    formError.value = '请填写模板编码与模板名称'
    return
  }

  const builtRules = []
  let hasDefault = false
  for (const row of form.rules) {
    const region = row.regionCode.trim().toUpperCase()
    if (!region) {
      formError.value = '区域编码不能为空'
      return
    }
    if (region === 'DEFAULT') {
      hasDefault = true
    }
    const firstUnit = Number.parseInt(String(row.firstUnit ?? '').trim(), 10)
    const extraUnit = Number.parseInt(String(row.extraUnit ?? '').trim(), 10)
    if (!Number.isFinite(firstUnit) || firstUnit < 1 || !Number.isFinite(extraUnit) || extraUnit < 1) {
      formError.value = `区域 ${region} 的首单位与续单位必须 >= 1`
      return
    }
    if (row.firstFeeCents === null || row.extraFeeCents === null) {
      formError.value = `请填写区域 ${region} 的合法运费金额`
      return
    }
    builtRules.push({
      regionCode: region,
      firstUnit,
      firstFeeCents: row.firstFeeCents,
      extraUnit,
      extraFeeCents: row.extraFeeCents,
    })
  }

  if (!hasDefault) {
    formError.value = '运费模板必须包含一条 regionCode 为 DEFAULT 的兜底规则'
    return
  }

  try {
    if (isEditing.value && editingDetail.value) {
      await api.updateShippingTemplate(editingDetail.value.template.id, {
        name,
        chargeType: form.chargeType,
        freeThresholdCents: form.freeThresholdCents ?? 0,
        status: form.status,
        version: editingDetail.value.template.version,
        rules: builtRules,
      })
      toast.success(`运费模板「${name}」已更新`)
    } else {
      await api.createShippingTemplate({
        merchantId: form.merchantId.trim() || null,
        templateCode: code,
        name,
        chargeType: form.chargeType,
        freeThresholdCents: form.freeThresholdCents ?? 0,
        rules: builtRules,
      })
      toast.success(`运费模板「${name}」创建成功`)
    }
    drawerOpen.value = false
    await fetchTemplates()
  } catch (error) {
    if (error instanceof ApiError) {
      formError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    formError.value = error instanceof Error ? error.message : '保存运费模板失败'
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
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">运费模板管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          配置商品计费方式、满额包邮门槛与区域阶梯运费规则（强制校验包含 DEFAULT 兜底规则）。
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
          data-testid="create-shipping-btn"
          @click="openCreateDrawer"
        >
          <Plus class="size-4" />
          新建运费模板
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
            { label: '已停用 (DISABLED)', value: 'DISABLED' },
          ]"
        />
        <Input v-model="filters.merchantId" placeholder="商户 ID (可选)" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchTemplates" />

    <Card v-else>
      <CardHeader>
        <CardTitle>运费模板列表</CardTitle>
        <CardDescription>共 {{ total }} 个运费模板</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="list.length === 0" class="p-5">
          <EmptyState
            title="暂无运费模板"
            description="点击右上角「新建运费模板」配置默认与区域运费规则。"
          >
            <template #icon>
              <Truck class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>名称 / 编码</TableHead>
                <TableHead>计费方式</TableHead>
                <TableHead class="text-right">满额包邮门槛</TableHead>
                <TableHead>区域规则数</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead v-if="canWrite" class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in list" :key="item.template.id">
                <TableCell>
                  <p class="font-medium text-foreground">{{ item.template.name }}</p>
                  <p class="font-mono text-xs text-muted-foreground">{{ item.template.templateCode }}</p>
                </TableCell>
                <TableCell>
                  <Badge variant="outline">{{ item.template.chargeType }}</Badge>
                </TableCell>
                <TableCell class="text-right">
                  <MoneyText v-if="item.template.freeThresholdCents > 0" :cents="item.template.freeThresholdCents" />
                  <span v-else class="text-xs text-muted-foreground">不限</span>
                </TableCell>
                <TableCell class="text-xs text-muted-foreground tabular-nums">
                  {{ item.rules.length }} 条规则
                </TableCell>
                <TableCell>
                  <StatusBadge :status="item.template.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="item.template.updatedAt" />
                </TableCell>
                <TableCell v-if="canWrite" class="text-right">
                  <Button type="button" variant="ghost" size="sm" class="h-8 px-2.5 text-xs" @click="openEditDrawer(item)">
                    <Pencil class="size-3.5" />
                    编辑规则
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
          @change="fetchTemplates"
        />
      </CardContent>
    </Card>

    <!-- Create / Edit Shipping Template Drawer -->
    <Drawer v-model:open="drawerOpen">
      <DrawerContent size="xl">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            {{ isEditing ? `编辑运费模板 · ${form.templateCode}` : '新建运费模板' }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            必须至少配置一条 regionCode = DEFAULT 的全国兜底运费规则。
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-5">
          <div class="grid gap-3.5 sm:grid-cols-2">
            <div v-if="!isEditing" class="space-y-1">
              <label class="text-xs font-medium text-foreground">模板编码 *</label>
              <Input v-model="form.templateCode" placeholder="SHIP-STD-01" data-testid="shipping-code-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">模板名称 *</label>
              <Input v-model="form.name" placeholder="全国标准运费模板" data-testid="shipping-name-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">计费方式</label>
              <Select
                v-model="form.chargeType"
                :options="[
                  { label: '固定运费 (FLAT)', value: 'FLAT' },
                  { label: '按件计费 (BY_QTY)', value: 'BY_QTY' },
                  { label: '按重计费 (BY_WEIGHT)', value: 'BY_WEIGHT' },
                  { label: '全国包邮 (FREE)', value: 'FREE' },
                ]"
              />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">满额包邮门槛 (元, 0=不开启)</label>
              <MoneyInput v-model="form.freeThresholdCents" data-testid="shipping-threshold-input" />
            </div>
            <div v-if="isEditing" class="space-y-1">
              <label class="text-xs font-medium text-foreground">模板状态</label>
              <Select
                v-model="form.status"
                :options="[
                  { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
                  { label: '已停用 (DISABLED)', value: 'DISABLED' },
                ]"
              />
            </div>
            <div v-else class="space-y-1">
              <label class="text-xs font-medium text-foreground">归属商户 ID (自营留空)</label>
              <Input v-model="form.merchantId" placeholder="可选" />
            </div>
          </div>

          <div class="space-y-3 border-t border-border pt-4">
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold text-foreground">区域运费规则（必须包含 DEFAULT）</span>
              <Button type="button" variant="outline" size="sm" @click="addRuleRow">
                <Plus class="size-3.5" />
                新增区域行
              </Button>
            </div>

            <div
              v-for="(rule, idx) in form.rules"
              :key="idx"
              class="space-y-3 rounded-xl border border-border bg-background/60 p-3.5"
            >
              <div class="flex items-center justify-between">
                <span class="text-xs font-medium text-muted-foreground">规则 #{{ idx + 1 }}</span>
                <Button
                  v-if="form.rules.length > 1"
                  type="button"
                  variant="ghost"
                  size="sm"
                  class="h-7 px-2 text-xs text-danger"
                  @click="removeRuleRow(idx)"
                >
                  <Trash2 class="size-3.5" />
                  删除
                </Button>
              </div>
              <div class="grid gap-3 sm:grid-cols-5">
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">区域编码 *</label>
                  <Input v-model="rule.regionCode" placeholder="DEFAULT" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">首单位</label>
                  <Input v-model="rule.firstUnit" type="number" min="1" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">首费 (元)</label>
                  <MoneyInput v-model="rule.firstFeeCents" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">续单位</label>
                  <Input v-model="rule.extraUnit" type="number" min="1" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">续费 (元)</label>
                  <MoneyInput v-model="rule.extraFeeCents" />
                </div>
              </div>
            </div>
          </div>

          <p
            v-if="formError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ formError }}
          </p>
        </DrawerBody>

        <DrawerFooter>
          <Button type="button" variant="outline" @click="drawerOpen = false">取消</Button>
          <IdempotentButton data-testid="shipping-save-submit" :action="handleSave">
            {{ isEditing ? '保存更新' : '创建运费模板' }}
          </IdempotentButton>
        </DrawerFooter>
      </DrawerContent>
    </Drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Edit, Plus, RefreshCw, Trash2, Truck } from '@lucide/vue'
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
  ShippingChargeType,
  ShippingTemplateDetailView,
  ShippingTemplateRuleInput,
  ShippingTemplateStatus,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

interface EditableRule {
  regionCode: string
  firstUnit: string
  firstFeeCents: number | null
  extraUnit: string
  extraFeeCents: number | null
}

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const items = shallowRef<ShippingTemplateDetailView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const statusFilter = ref<'ALL' | ShippingTemplateStatus>('ALL')

const modalOpen = ref(false)
const saving = ref(false)
const formError = ref('')
const editingItem = shallowRef<ShippingTemplateDetailView | null>(null)

const form = reactive({
  templateCode: '',
  name: '',
  chargeType: 'FLAT' as ShippingChargeType,
  freeThresholdCents: 0 as number | null,
  status: 'ACTIVE' as ShippingTemplateStatus,
  rules: [] as EditableRule[],
})

const statusOptions = [
  { label: '全部状态', value: 'ALL' },
  { label: '启用中', value: 'ACTIVE' },
  { label: '已停用', value: 'DISABLED' },
]

const editStatusOptions = [
  { label: 'ACTIVE (启用)', value: 'ACTIVE' },
  { label: 'DISABLED (停用)', value: 'DISABLED' },
]

const chargeTypeOptions = [
  { label: '包邮 (FREE)', value: 'FREE' },
  { label: '按单固定 (FLAT)', value: 'FLAT' },
  { label: '按件计费 (BY_QTY)', value: 'BY_QTY' },
  { label: '按重计费 (BY_WEIGHT)', value: 'BY_WEIGHT' },
]

const chargeTypeLabel = computed(() => (type: ShippingChargeType) => {
  const map: Record<ShippingChargeType, string> = {
    FREE: '包邮 (FREE)',
    FLAT: '固定运费 (FLAT)',
    BY_QTY: '按件计费 (BY_QTY)',
    BY_WEIGHT: '按重计费 (BY_WEIGHT)',
  }
  return map[type] ?? type
})

function emptyRule(): EditableRule {
  return {
    regionCode: 'DEFAULT',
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
      status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
    })
    items.value = res.items
    total.value = res.total
  } catch (err) {
    errorMessage.value = err instanceof ApiError ? err.message : '加载运费模板失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingItem.value = null
  form.templateCode = ''
  form.name = ''
  form.chargeType = 'FLAT'
  form.freeThresholdCents = 0
  form.status = 'ACTIVE'
  form.rules = [emptyRule()]
  formError.value = ''
  modalOpen.value = true
}

function openEdit(detail: ShippingTemplateDetailView) {
  editingItem.value = detail
  form.templateCode = detail.template.templateCode
  form.name = detail.template.name
  form.chargeType = detail.template.chargeType
  form.freeThresholdCents = detail.template.freeThresholdCents
  form.status = detail.template.status
  form.rules =
    detail.rules.length > 0
      ? detail.rules.map((r) => ({
          regionCode: r.regionCode,
          firstUnit: String(r.firstUnit),
          firstFeeCents: r.firstFeeCents,
          extraUnit: String(r.extraUnit),
          extraFeeCents: r.extraFeeCents,
        }))
      : [emptyRule()]
  formError.value = ''
  modalOpen.value = true
}

function addRule() {
  form.rules.push({
    regionCode: '',
    firstUnit: '1',
    firstFeeCents: 1000,
    extraUnit: '1',
    extraFeeCents: 500,
  })
}

function removeRule(idx: number) {
  if (form.rules.length > 1) {
    form.rules.splice(idx, 1)
  }
}

async function submitForm() {
  formError.value = ''
  if (!editingItem.value && !form.templateCode.trim()) {
    formError.value = '请填写模板编码'
    return
  }
  if (!form.name.trim()) {
    formError.value = '请填写模板名称'
    return
  }
  const rules: ShippingTemplateRuleInput[] = []
  for (const r of form.rules) {
    const regionCode = r.regionCode.trim()
    const firstUnit = Number(r.firstUnit)
    const extraUnit = Number(r.extraUnit)
    if (!regionCode) {
      formError.value = '每条规则必须填写区域代码（默认填 DEFAULT）'
      return
    }
    if (!Number.isInteger(firstUnit) || firstUnit < 1 || !Number.isInteger(extraUnit) || extraUnit < 1) {
      formError.value = '首重/首件与续重/续件必须为大于等于 1 的整数'
      return
    }
    rules.push({
      regionCode,
      firstUnit,
      firstFeeCents: Math.max(0, r.firstFeeCents ?? 0),
      extraUnit,
      extraFeeCents: Math.max(0, r.extraFeeCents ?? 0),
    })
  }

  saving.value = true
  try {
    if (editingItem.value) {
      await api.updateShippingTemplate(editingItem.value.template.id, {
        name: form.name.trim(),
        chargeType: form.chargeType,
        freeThresholdCents: Math.max(0, form.freeThresholdCents ?? 0),
        status: form.status,
        version: editingItem.value.template.version,
        rules,
      })
      toast.success('运费模板更新成功')
    } else {
      await api.createShippingTemplate({
        templateCode: form.templateCode.trim(),
        name: form.name.trim(),
        chargeType: form.chargeType,
        freeThresholdCents: Math.max(0, form.freeThresholdCents ?? 0),
        rules,
      })
      toast.success('运费模板创建成功')
    }
    modalOpen.value = false
    await fetchTemplates()
  } catch (err) {
    formError.value = err instanceof ApiError ? err.message : '保存运费模板失败'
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
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">运费模板管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          维护本店运费计算规则（包邮/固定/按件/按重），支持商品发布时直接绑定。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button variant="outline" size="sm" @click="fetchTemplates">
          <RefreshCw class="size-4" />
          刷新
        </Button>
        <Button data-testid="create-shipping-template-btn" size="sm" @click="openCreate">
          <Plus class="size-4" />
          新建运费模板
        </Button>
      </div>
    </div>

    <Card>
      <CardHeader class="flex-row items-center justify-between gap-3">
        <CardTitle class="flex items-center gap-2 text-base">
          <Truck class="size-4 text-primary" />
          本店运费模板列表
        </CardTitle>
        <div class="w-40">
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
          title="暂无运费模板"
          description="点击右上角“新建运费模板”配置本店基础运费规则。"
        />
        <template v-else>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>模板名称 / 编码</TableHead>
                <TableHead>计费方式</TableHead>
                <TableHead>满额包邮门槛</TableHead>
                <TableHead>规则条目</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>版本 / 更新时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="detail in items" :key="detail.template.id">
                <TableCell>
                  <p class="font-medium text-foreground">{{ detail.template.name }}</p>
                  <p class="font-mono text-xs text-muted-foreground">{{ detail.template.templateCode }}</p>
                </TableCell>
                <TableCell>
                  <Badge variant="outline">{{ chargeTypeLabel(detail.template.chargeType) }}</Badge>
                </TableCell>
                <TableCell>
                  <span v-if="detail.template.freeThresholdCents > 0">
                    满 <MoneyText :cents="detail.template.freeThresholdCents" /> 包邮
                  </span>
                  <span v-else class="text-xs text-muted-foreground">无满额包邮</span>
                </TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  <div v-for="rule in detail.rules.slice(0, 2)" :key="rule.id" class="leading-5">
                    <span class="font-mono text-foreground">{{ rule.regionCode }}</span>:
                    首{{ rule.firstUnit }}=<MoneyText :cents="rule.firstFeeCents" />,
                    续{{ rule.extraUnit }}+<MoneyText :cents="rule.extraFeeCents" />
                  </div>
                  <span v-if="detail.rules.length > 2" class="text-[11px] text-muted-foreground">
                    等 {{ detail.rules.length }} 条规则
                  </span>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="detail.template.status" />
                </TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  <div>v{{ detail.template.version }}</div>
                  <UtcDateTime :value="detail.template.updatedAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button
                    :data-testid="`edit-shipping-template-${detail.template.id}`"
                    size="sm"
                    variant="outline"
                    @click="openEdit(detail)"
                  >
                    <Edit class="size-3.5" />
                    编辑
                  </Button>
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
      <DialogContent class="max-w-2xl max-h-[85vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>{{ editingItem ? '编辑运费模板' : '新建运费模板' }}</DialogTitle>
          <DialogDescription>
            {{ editingItem ? `模板编码: ${editingItem.template.templateCode} (v${editingItem.template.version})` : '模板仅归属于当前商户，金额单位为分。' }}
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div v-if="!editingItem">
              <label class="text-xs font-medium text-foreground">模板编码</label>
              <Input
                v-model="form.templateCode"
                data-testid="shipping-template-code-input"
                placeholder="如 TPL_STD_01"
                class="mt-1"
              />
            </div>
            <div :class="editingItem ? 'sm:col-span-2' : ''">
              <label class="text-xs font-medium text-foreground">模板名称</label>
              <Input
                v-model="form.name"
                data-testid="shipping-template-name-input"
                placeholder="如 全国标准快递"
                class="mt-1"
              />
            </div>
          </div>

          <div class="grid gap-3 sm:grid-cols-3">
            <div>
              <label class="text-xs font-medium text-foreground">计费方式</label>
              <Select v-model="form.chargeType" :options="chargeTypeOptions" class="mt-1" />
            </div>
            <div>
              <label class="text-xs font-medium text-foreground">满额包邮门槛（分，0 表示不开启）</label>
              <MoneyInput v-model="form.freeThresholdCents" class="mt-1" />
            </div>
            <div v-if="editingItem">
              <label class="text-xs font-medium text-foreground">状态</label>
              <Select v-model="form.status" :options="editStatusOptions" class="mt-1" />
            </div>
          </div>

          <div class="space-y-2 rounded-lg border border-border p-3">
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold text-foreground">区域计费规则</span>
              <Button type="button" size="sm" variant="outline" @click="addRule">
                <Plus class="size-3.5" />
                添加规则
              </Button>
            </div>
            <div
              v-for="(rule, idx) in form.rules"
              :key="idx"
              class="grid items-end gap-2 rounded border border-border/70 bg-muted/20 p-2 sm:grid-cols-6"
            >
              <div>
                <label class="text-[11px] text-muted-foreground">区域代码</label>
                <Input v-model="rule.regionCode" placeholder="DEFAULT" class="mt-0.5" />
              </div>
              <div>
                <label class="text-[11px] text-muted-foreground">首单位</label>
                <Input v-model="rule.firstUnit" type="number" min="1" class="mt-0.5" />
              </div>
              <div>
                <label class="text-[11px] text-muted-foreground">首费（分）</label>
                <MoneyInput v-model="rule.firstFeeCents" class="mt-0.5" />
              </div>
              <div>
                <label class="text-[11px] text-muted-foreground">续单位</label>
                <Input v-model="rule.extraUnit" type="number" min="1" class="mt-0.5" />
              </div>
              <div>
                <label class="text-[11px] text-muted-foreground">续费（分）</label>
                <MoneyInput v-model="rule.extraFeeCents" class="mt-0.5" />
              </div>
              <div class="flex justify-end">
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  :disabled="form.rules.length <= 1"
                  @click="removeRule(idx)"
                >
                  <Trash2 class="size-3.5 text-destructive" />
                </Button>
              </div>
            </div>
          </div>

          <p v-if="formError" class="rounded-md bg-destructive/10 px-3 py-2 text-xs text-destructive">
            {{ formError }}
          </p>
        </div>

        <DialogFooter>
          <Button variant="outline" @click="modalOpen = false">取消</Button>
          <Button data-testid="submit-shipping-template-btn" :loading="saving" @click="submitForm">
            保存模板
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

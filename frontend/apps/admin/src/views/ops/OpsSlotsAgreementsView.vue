<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { FileText, LayoutGrid, Plus, RefreshCw, Trash2 } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MediaPicker,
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
  AgreementStatus,
  OpsSlotStatus,
  OpsSlotType,
  OpsSlotView,
  PlatformAgreementView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:ops-config:write'))
const loading = ref(true)
const errorMessage = ref('')

const slots = shallowRef<OpsSlotView[]>([])
const agreements = shallowRef<PlatformAgreementView[]>([])

const slotTypeOptions = [
  { label: '首页横幅 BANNER', value: 'BANNER' },
  { label: '金刚区入口 KINGKONG', value: 'KINGKONG' },
  { label: '推荐位 FEATURED', value: 'FEATURED' },
  { label: '热搜词 HOT_SEARCH', value: 'HOT_SEARCH' },
]

const slotForm = reactive({
  editingId: '',
  version: 1,
  slotType: 'BANNER' as OpsSlotType,
  title: '',
  subtitle: '',
  imageUrl: '',
  linkUrl: '/',
  spuId: '',
  sortOrder: '10',
  status: 'ACTIVE' as OpsSlotStatus,
})

const agreementForm = reactive({
  code: 'USER_TERMS',
  title: '',
  content: '',
  versionNo: 'v1.0',
  status: 'PUBLISHED' as AgreementStatus,
})

async function fetchAll() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [slotPage, agRes] = await Promise.all([
      api.listOpsSlots({ page: 1, pageSize: 50 }),
      api.listAgreements(),
    ])
    slots.value = slotPage.items
    agreements.value = agRes.items
    if (agRes.items.length > 0 && !agreementForm.title) {
      loadAgreementIntoForm(agRes.items[0])
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载轻运营配置与协议失败'
  } finally {
    loading.value = false
  }
}

function editSlot(slot: OpsSlotView) {
  slotForm.editingId = slot.id
  slotForm.version = slot.version
  slotForm.slotType = slot.slotType
  slotForm.title = slot.title
  slotForm.subtitle = slot.subtitle || ''
  slotForm.imageUrl = slot.imageUrl || ''
  slotForm.linkUrl = slot.linkUrl || ''
  slotForm.spuId = slot.spuId || ''
  slotForm.sortOrder = String(slot.sortOrder)
  slotForm.status = slot.status
}

function resetSlotForm() {
  slotForm.editingId = ''
  slotForm.version = 1
  slotForm.slotType = 'BANNER'
  slotForm.title = ''
  slotForm.subtitle = ''
  slotForm.imageUrl = ''
  slotForm.linkUrl = '/'
  slotForm.spuId = ''
  slotForm.sortOrder = '10'
  slotForm.status = 'ACTIVE'
}

async function handleSaveSlot() {
  if (!slotForm.title.trim()) {
    toast.error('请填写运营位标题')
    return
  }
  try {
    const body = {
      slotType: slotForm.slotType,
      title: slotForm.title.trim(),
      subtitle: slotForm.subtitle.trim() || null,
      imageUrl: slotForm.imageUrl.trim() || null,
      linkUrl: slotForm.linkUrl.trim() || null,
      spuId: slotForm.spuId.trim() || null,
      sortOrder: Number(slotForm.sortOrder || 0),
      status: slotForm.status,
      ...(slotForm.editingId ? { version: slotForm.version } : {}),
    }
    if (slotForm.editingId) {
      await api.updateOpsSlot(slotForm.editingId, body)
      toast.success('运营位已更新')
    } else {
      await api.createOpsSlot(body)
      toast.success('运营位已创建')
    }
    resetSlotForm()
    await fetchAll()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存运营位失败')
  }
}

async function handleDeleteSlot(id: string) {
  try {
    await api.deleteOpsSlot(id)
    toast.success('运营位已删除')
    await fetchAll()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '删除失败')
  }
}

function loadAgreementIntoForm(ag: PlatformAgreementView) {
  agreementForm.code = ag.agreementCode
  agreementForm.title = ag.title
  agreementForm.content = ag.content
  agreementForm.versionNo = ag.versionNo
  agreementForm.status = ag.status
}

async function handleSaveAgreement() {
  if (!agreementForm.code.trim() || !agreementForm.title.trim() || !agreementForm.content.trim()) {
    toast.error('请填写完整协议编码、标题与正文内容')
    return
  }
  try {
    await api.upsertAgreement(agreementForm.code.trim(), {
      title: agreementForm.title.trim(),
      content: agreementForm.content,
      versionNo: agreementForm.versionNo.trim() || 'v1.0',
      status: agreementForm.status,
    })
    toast.success(`协议 ${agreementForm.code} 已保存`)
    await fetchAll()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存协议失败')
  }
}

onMounted(() => {
  void fetchAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <LayoutGrid class="size-5 text-primary" />
          <span>首页轻运营位与平台协议配置</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          结构化配置首页 Banner / 金刚区 / 精选推荐位，及前台注册/登录可访问的用户协议与隐私政策。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="fetchAll">
        <RefreshCw class="mr-1.5 size-3.5" /> 刷新
      </Button>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-44 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchAll" />
    <template v-else>
      <!-- Ops Slots Management -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <Plus class="size-4 text-primary" />
            <span>{{ slotForm.editingId ? `编辑运营位 #${slotForm.editingId}` : '新增首页运营位' }}</span>
          </CardTitle>
        </CardHeader>
        <CardContent class="space-y-4">
          <div v-if="canWrite" class="grid gap-3 sm:grid-cols-4">
            <div class="space-y-1">
              <label class="text-xs font-medium">版块类型</label>
              <Select v-model="slotForm.slotType" :options="slotTypeOptions" data-testid="ops-slot-type-select" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">标题 *</label>
              <Input v-model="slotForm.title" placeholder="例如：春季新品专场" data-testid="ops-slot-title-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">副标题</label>
              <Input v-model="slotForm.subtitle" placeholder="精选满减叠加直降" data-testid="ops-slot-subtitle-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">跳转链接 / 路由</label>
              <Input v-model="slotForm.linkUrl" placeholder="/ 或 /products/100" data-testid="ops-slot-link-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">关联 SPU ID（可选）</label>
              <Input v-model="slotForm.spuId" placeholder="SPU ID" />
            </div>
            <div class="space-y-1 sm:col-span-2">
              <label class="text-xs font-medium">运营位图片（可选）</label>
              <MediaPicker v-model="slotForm.imageUrl" :api="api" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">排序权重</label>
              <Input v-model="slotForm.sortOrder" type="number" />
            </div>
            <div class="flex items-end gap-2">
              <IdempotentButton class="flex-1" data-testid="ops-slot-save-btn" :action="handleSaveSlot">
                {{ slotForm.editingId ? '保存修改' : '添加运营位' }}
              </IdempotentButton>
              <Button v-if="slotForm.editingId" type="button" variant="ghost" @click="resetSlotForm">取消</Button>
            </div>
          </div>

          <EmptyState v-if="slots.length === 0" title="暂未配置运营位" description="添加 BANNER / KINGKONG / FEATURED 后商城首页将立即渲染对应专区。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>类型</TableHead>
                <TableHead>标题 / 副标题</TableHead>
                <TableHead>跳转 / SPU</TableHead>
                <TableHead>排序</TableHead>
                <TableHead>状态</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="s in slots" :key="s.id">
                <TableCell><Badge variant="outline">{{ s.slotType }}</Badge></TableCell>
                <TableCell>
                  <div class="font-medium">{{ s.title }}</div>
                  <div v-if="s.subtitle" class="text-xs text-muted-foreground">{{ s.subtitle }}</div>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">
                  {{ s.linkUrl || '-' }} {{ s.spuId ? `(SPU #${s.spuId})` : '' }}
                </TableCell>
                <TableCell class="text-xs tabular-nums">{{ s.sortOrder }}</TableCell>
                <TableCell><StatusBadge :status="s.status" /></TableCell>
                <TableCell class="text-right">
                  <div v-if="canWrite" class="inline-flex items-center gap-1">
                    <Button type="button" size="sm" variant="ghost" @click="editSlot(s)">编辑</Button>
                    <Button type="button" size="sm" variant="ghost" @click="handleDeleteSlot(s.id)">
                      <Trash2 class="size-3.5 text-danger" />
                    </Button>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <!-- Platform Agreements Management -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <FileText class="size-4 text-primary" />
            <span>平台协议文档配置 ({{ agreements.length }})</span>
          </CardTitle>
          <CardDescription>点击现有协议即可编辑版本与正文，并发布给商城前台读取展示。</CardDescription>
        </CardHeader>
        <CardContent class="space-y-4">
          <div class="flex flex-wrap gap-2">
            <Button
              v-for="ag in agreements"
              :key="ag.agreementCode"
              type="button"
              size="sm"
              :variant="agreementForm.code === ag.agreementCode ? 'default' : 'outline'"
              @click="loadAgreementIntoForm(ag)"
            >
              {{ ag.agreementCode }} · {{ ag.versionNo }} ({{ ag.status }})
            </Button>
          </div>

          <div v-if="canWrite" class="grid gap-3 sm:grid-cols-4">
            <div class="space-y-1">
              <label class="text-xs font-medium">协议编码</label>
              <Input v-model="agreementForm.code" placeholder="USER_TERMS" data-testid="agreement-code-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">协议标题</label>
              <Input v-model="agreementForm.title" data-testid="agreement-title-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">版本号</label>
              <Input v-model="agreementForm.versionNo" data-testid="agreement-version-input" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium">发布状态</label>
              <Select
                v-model="agreementForm.status"
                :options="[{ label: '已发布 PUBLISHED', value: 'PUBLISHED' }, { label: '草稿 DRAFT', value: 'DRAFT' }]"
                data-testid="agreement-status-select"
              />
            </div>
            <div class="space-y-1 sm:col-span-4">
              <label class="text-xs font-medium">协议正文（纯文本或 Markdown）</label>
              <textarea
                v-model="agreementForm.content"
                rows="4"
                data-testid="agreement-content-input"
                class="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs text-foreground"
              />
            </div>
            <div class="flex items-center justify-between text-xs text-muted-foreground sm:col-span-4">
              <span v-if="agreements.find((a) => a.agreementCode === agreementForm.code)?.publishedAt">
                上次发布：<UtcDateTime :value="agreements.find((a) => a.agreementCode === agreementForm.code)!.publishedAt!" />
              </span>
              <span v-else />
              <IdempotentButton data-testid="agreement-save-btn" :action="handleSaveAgreement">
                保存并发布协议
              </IdempotentButton>
            </div>
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>

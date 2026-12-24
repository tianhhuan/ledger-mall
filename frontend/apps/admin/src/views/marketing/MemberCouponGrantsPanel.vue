<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, shallowRef, watch } from 'vue'
import { Megaphone, RefreshCw, RotateCcw } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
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
  Input,
  Select,
  Skeleton,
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
  CouponTemplateView,
  MemberCouponGrantBatchDetailView,
  MemberCouponGrantBatchView,
  MemberCouponGrantPreviewView,
} from '@/api/adminClient'
import type { MemberGroupView, MemberTagView } from '@/api/admin/ops'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()
const canRead = computed(() => auth.hasPermission('mall:coupon:read'))
const canWrite = computed(() => auth.hasPermission('mall:coupon:write'))

const templates = shallowRef<CouponTemplateView[]>([])
const tags = shallowRef<MemberTagView[]>([])
const groups = shallowRef<MemberGroupView[]>([])
const batches = shallowRef<MemberCouponGrantBatchView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 10
const loading = ref(true)
const errorMessage = ref('')
const actionBusy = ref(false)

const form = reactive({
  templateId: '',
  targetType: 'MEMBERS' as 'MEMBERS' | 'TAG' | 'GROUP' | 'ALL',
  memberIdsText: '',
  tagIds: [] as string[],
  groupIds: [] as string[],
  remark: '',
})
const preview = ref<MemberCouponGrantPreviewView | null>(null)
const previewError = ref('')
const previewSignature = ref('')
const idempotencyKey = ref(createIdempotencyKey('mcg'))
const selectedBatch = ref<MemberCouponGrantBatchDetailView | null>(null)
const detailLoading = ref(false)
let pollTimer: ReturnType<typeof setTimeout> | undefined

const targetIds = computed(() => {
  if (form.targetType === 'MEMBERS') {
    return form.memberIdsText.split(/[\s,，]+/).map((s) => s.trim()).filter(Boolean)
  }
  if (form.targetType === 'TAG') return form.tagIds
  if (form.targetType === 'GROUP') return form.groupIds
  return []
})
const currentSignature = computed(() =>
  JSON.stringify({ templateId: form.templateId, targetType: form.targetType, targetIds: targetIds.value }),
)

function errorText(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    return `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
  }
  return error instanceof Error ? error.message : fallback
}

async function fetchMeta() {
  const [tplRes, tagRes, groupRes] = await Promise.allSettled([
    api.listCouponTemplates({ page: 1, pageSize: 100, status: 'ACTIVE' }),
    api.listMemberTags(),
    api.listMemberGroups(),
  ])
  if (tplRes.status === 'fulfilled') {
    templates.value = tplRes.value.items
    if (!form.templateId && tplRes.value.items[0]) form.templateId = tplRes.value.items[0].id
  }
  if (tagRes.status === 'fulfilled') tags.value = tagRes.value
  if (groupRes.status === 'fulfilled') groups.value = groupRes.value
}

async function fetchBatches() {
  if (!canRead.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listMemberCouponGrants({ page: page.value, pageSize })
    batches.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = errorText(error, '加载定向发券批次失败')
  } finally {
    loading.value = false
  }
}

function toggleTag(id: string) {
  form.tagIds = form.tagIds.includes(id) ? form.tagIds.filter((x) => x !== id) : [...form.tagIds, id]
}

function toggleGroup(id: string) {
  form.groupIds = form.groupIds.includes(id) ? form.groupIds.filter((x) => x !== id) : [...form.groupIds, id]
}

watch(
  () => [form.templateId, form.targetType, form.memberIdsText, [...form.tagIds].join(','), [...form.groupIds].join(',')],
  () => {
    preview.value = null
    previewError.value = ''
    previewSignature.value = ''
  },
)

async function runPreview() {
  previewError.value = ''
  if (!form.templateId) {
    previewError.value = '请选择优惠券模板'
    return
  }
  if (form.targetType !== 'ALL' && targetIds.value.length === 0) {
    previewError.value = '请选择目标会员、标签或分组'
    return
  }
  actionBusy.value = true
  try {
    preview.value = await api.previewMemberCouponGrant({
      templateId: form.templateId,
      targetType: form.targetType,
      targetIds: targetIds.value.length ? targetIds.value : undefined,
    })
    previewSignature.value = currentSignature.value
  } catch (error) {
    preview.value = null
    previewError.value = errorText(error, '预览定向人群失败')
  } finally {
    actionBusy.value = false
  }
}

function schedulePoll(batchNo: string) {
  if (pollTimer) clearTimeout(pollTimer)
  pollTimer = setTimeout(() => {
    const status = selectedBatch.value?.batch.status
    if (selectedBatch.value?.batch.batchNo === batchNo && (status === 'PENDING' || status === 'PROCESSING')) {
      void refreshBatch(batchNo)
    }
  }, 600)
}

async function confirmGrant() {
  if (actionBusy.value) return
  if (!preview.value || previewSignature.value !== currentSignature.value) {
    previewError.value = '请先预览当前目标人群'
    return
  }
  actionBusy.value = true
  try {
    const detail = await api.createMemberCouponGrant({
      idempotencyKey: idempotencyKey.value,
      templateId: form.templateId,
      targetType: form.targetType,
      targetIds: targetIds.value.length ? targetIds.value : undefined,
      remark: form.remark.trim() || undefined,
    })
    selectedBatch.value = detail
    idempotencyKey.value = createIdempotencyKey('mcg')
    toast.success(`批次 ${detail.batch.batchNo} 已冻结 ${detail.batch.totalCount} 人并开始异步发放`)
    await fetchBatches()
    if (detail.batch.status === 'PENDING' || detail.batch.status === 'PROCESSING') {
      schedulePoll(detail.batch.batchNo)
    }
  } catch (error) {
    previewError.value = errorText(error, '确认发券失败')
  } finally {
    actionBusy.value = false
  }
}

async function refreshBatch(batchNo: string) {
  detailLoading.value = true
  try {
    const detail = await api.getMemberCouponGrant(batchNo)
    selectedBatch.value = detail
    if (detail.batch.status === 'PENDING' || detail.batch.status === 'PROCESSING') {
      schedulePoll(batchNo)
    }
    await fetchBatches()
  } catch (error) {
    toast.error(errorText(error, '刷新批次失败'))
  } finally {
    detailLoading.value = false
  }
}

async function retryFailed() {
  const batchNo = selectedBatch.value?.batch.batchNo
  if (!batchNo || actionBusy.value) return
  actionBusy.value = true
  try {
    const detail = await api.retryMemberCouponGrant(batchNo)
    selectedBatch.value = detail
    toast.success('已仅重试失败项')
    await fetchBatches()
    if (detail.batch.status === 'PENDING' || detail.batch.status === 'PROCESSING') {
      schedulePoll(batchNo)
    }
  } catch (error) {
    toast.error(errorText(error, '重试失败项失败'))
  } finally {
    actionBusy.value = false
  }
}

onMounted(() => {
  if (canRead.value) {
    void fetchMeta()
    void fetchBatches()
  }
})
onUnmounted(() => {
  if (pollTimer) clearTimeout(pollTimer)
})
</script>

<template>
  <Card data-testid="member-coupon-grants-panel">
    <CardHeader>
      <CardTitle class="flex items-center gap-2 text-base">
        <Megaphone class="size-4 text-primary" />
        按会员人群定向发券
      </CardTitle>
      <CardDescription>
        预览去重人数后冻结名单，异步分批调用领券服务发放平台券；展示成功、跳过与失败原因，失败项可单独重试。
      </CardDescription>
    </CardHeader>
    <CardContent class="space-y-4">
      <div class="grid gap-3 sm:grid-cols-3">
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">优惠券模板</label>
          <Select
            v-model="form.templateId"
            data-testid="grant-template-select"
            :options="templates.map((t) => ({ label: `${t.name} (额度 ${t.totalQuota - t.issuedQty}/${t.totalQuota})`, value: t.id }))"
          />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">目标类型</label>
          <Select
            v-model="form.targetType"
            data-testid="grant-target-type"
            :options="[
              { label: '指定会员', value: 'MEMBERS' },
              { label: '标签人群', value: 'TAG' },
              { label: '分组人群', value: 'GROUP' },
              { label: '全部会员', value: 'ALL' },
            ]"
          />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">备注（选填）</label>
          <Input v-model="form.remark" data-testid="grant-remark" placeholder="发券活动说明" maxlength="255" />
        </div>
      </div>

      <div v-if="form.targetType === 'MEMBERS'" class="space-y-1">
        <label class="text-xs font-medium text-foreground">会员 ID（逗号分隔）</label>
        <Input v-model="form.memberIdsText" data-testid="grant-member-ids" placeholder="如 1,2,3" />
      </div>
      <div v-else-if="form.targetType === 'TAG'" class="flex flex-wrap gap-2">
        <label
          v-for="tag in tags"
          :key="tag.id"
          class="flex items-center gap-1.5 rounded-md border border-border px-2 py-1 text-xs"
        >
          <input
            type="checkbox"
            :checked="form.tagIds.includes(tag.id)"
            :data-testid="`grant-tag-${tag.id}`"
            @change="toggleTag(tag.id)"
          />
          <span>{{ tag.name }} ({{ tag.memberCount }})</span>
        </label>
      </div>
      <div v-else-if="form.targetType === 'GROUP'" class="flex flex-wrap gap-2">
        <label
          v-for="group in groups"
          :key="group.id"
          class="flex items-center gap-1.5 rounded-md border border-border px-2 py-1 text-xs"
        >
          <input
            type="checkbox"
            :checked="form.groupIds.includes(group.id)"
            :data-testid="`grant-group-${group.id}`"
            @change="toggleGroup(group.id)"
          />
          <span>{{ group.name }} ({{ group.memberCount }})</span>
        </label>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <Button type="button" data-testid="grant-preview-btn" :disabled="actionBusy || !canWrite" @click="runPreview">
          预览去重人数
        </Button>
        <Button
          type="button"
          variant="outline"
          data-testid="grant-confirm-btn"
          :disabled="actionBusy || !canWrite || !preview"
          @click="confirmGrant"
        >
          确认冻结并发放
        </Button>
      </div>
      <p v-if="previewError" class="text-xs text-danger" role="alert">{{ previewError }}</p>
      <div
        v-if="preview"
        data-testid="grant-preview"
        class="rounded-lg border border-border bg-muted/30 p-3 text-sm"
      >
        模板 {{ preview.templateName }}（{{ preview.templateStatus }}） ·
        {{ preview.targetType }} 命中 {{ preview.requestedMemberCount }} 人次，去重后
        <strong data-testid="grant-deduped-count">{{ preview.dedupedMemberCount }}</strong> 人
      </div>

      <div class="space-y-2">
        <div class="flex items-center justify-between">
          <h3 class="text-sm font-semibold">发放批次追踪</h3>
          <Button type="button" size="sm" variant="outline" :disabled="loading" data-testid="grant-list-refresh" @click="fetchBatches">
            <RefreshCw class="size-3.5" />
            刷新列表
          </Button>
        </div>
        <div v-if="loading" class="space-y-2">
          <Skeleton class="h-10 w-full" />
        </div>
        <ErrorState v-else-if="errorMessage" :description="errorMessage" />
        <EmptyState v-else-if="batches.length === 0" title="暂无定向发券批次" />
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>批次号</TableHead>
              <TableHead>模板</TableHead>
              <TableHead>目标</TableHead>
              <TableHead>总数</TableHead>
              <TableHead>成功 / 跳过 / 失败</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>操作人 / 时间</TableHead>
              <TableHead class="text-right">详情</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="b in batches" :key="b.batchNo" :data-testid="`grant-batch-${b.batchNo}`">
              <TableCell class="font-mono text-xs">{{ b.batchNo }}</TableCell>
              <TableCell>{{ b.templateName }}</TableCell>
              <TableCell>{{ b.targetType }}</TableCell>
              <TableCell>{{ b.totalCount }}</TableCell>
              <TableCell>{{ b.successCount }} / {{ b.skippedCount }} / {{ b.failedCount }}</TableCell>
              <TableCell>
                <Badge variant="outline" :data-testid="`grant-status-${b.batchNo}`">{{ b.status }}</Badge>
              </TableCell>
              <TableCell class="text-xs text-muted-foreground">
                #{{ b.createdBy }} · <UtcDateTime :value="b.createdAt" />
              </TableCell>
              <TableCell class="text-right">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  :data-testid="`grant-view-${b.batchNo}`"
                  @click="refreshBatch(b.batchNo)"
                >
                  查看
                </Button>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </div>

      <div v-if="selectedBatch" data-testid="grant-detail" class="space-y-3 rounded-xl border border-border p-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <p class="font-mono text-sm font-semibold">{{ selectedBatch.batch.batchNo }}</p>
            <p class="text-xs text-muted-foreground">
              {{ selectedBatch.batch.templateName }} · {{ selectedBatch.batch.targetType }} ·
              成功 {{ selectedBatch.batch.successCount }} / 跳过 {{ selectedBatch.batch.skippedCount }} /
              失败 {{ selectedBatch.batch.failedCount }} / 待处理 {{ selectedBatch.batch.pendingCount }}
              <span v-if="selectedBatch.batch.remark"> · {{ selectedBatch.batch.remark }}</span>
            </p>
          </div>
          <div class="flex gap-2">
            <Button
              type="button"
              size="sm"
              variant="outline"
              :disabled="detailLoading"
              data-testid="grant-refresh-btn"
              @click="refreshBatch(selectedBatch.batch.batchNo)"
            >
              <RefreshCw :class="{ 'animate-spin': detailLoading }" />
              刷新进度
            </Button>
            <Button
              v-if="selectedBatch.batch.failedCount > 0"
              type="button"
              size="sm"
              :disabled="actionBusy || !canWrite"
              data-testid="grant-retry-btn"
              @click="retryFailed"
            >
              <RotateCcw class="size-3.5" />
              仅重试失败项
            </Button>
          </div>
        </div>
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>会员 ID</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>券号</TableHead>
              <TableHead>原因 / 信息</TableHead>
              <TableHead>尝试次数</TableHead>
              <TableHead>更新时间</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="item in selectedBatch.items"
              :key="item.id"
              :data-testid="`grant-item-${item.memberId}`"
            >
              <TableCell class="font-mono text-xs">#{{ item.memberId }}</TableCell>
              <TableCell><Badge variant="outline">{{ item.status }}</Badge></TableCell>
              <TableCell class="font-mono text-xs">{{ item.couponNo || '—' }}</TableCell>
              <TableCell class="text-xs">
                <span v-if="item.reasonCode">{{ item.reasonCode }}</span>
                <span v-if="item.reasonMessage"> · {{ item.reasonMessage }}</span>
                <span v-if="!item.reasonCode && !item.reasonMessage">—</span>
              </TableCell>
              <TableCell>{{ item.attempts }}</TableCell>
              <TableCell class="text-xs"><UtcDateTime :value="item.updatedAt" /></TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </div>
    </CardContent>
  </Card>
</template>

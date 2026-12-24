<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { CalendarCheck, RefreshCw } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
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
import { createB2cAdminApi, type B2cCheckinRuleView } from '@/api/b2cApi'
import { useAuthStore } from '@/stores/auth'

const api = createB2cAdminApi()
const auth = useAuthStore()
const canWrite = computed(() => auth.hasPermission('mall:b2c-loyalty:write'))

const rules = shallowRef<B2cCheckinRuleView[]>([])
const loading = ref(true)
const errorMessage = ref('')
const submitting = ref(false)
const formError = ref('')
const form = reactive({
  effectiveFromLocal: '',
  timezone: 'Asia/Shanghai',
  basePoints: '10',
  cycleDays: '7',
  cycleBonusPoints: '50',
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
})

function toUtcIso(local: string): string {
  if (!local) return ''
  const parsed = new Date(local)
  if (Number.isNaN(parsed.getTime())) return ''
  return parsed.toISOString()
}

function errorText(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    return `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
  }
  return error instanceof Error ? error.message : fallback
}

async function fetchRules() {
  loading.value = true
  errorMessage.value = ''
  try {
    rules.value = await api.listCheckinRules()
  } catch (error) {
    errorMessage.value = errorText(error, '加载签到规则失败')
  } finally {
    loading.value = false
  }
}

function initForm() {
  const now = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  form.effectiveFromLocal = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}T${pad(now.getHours())}:${pad(now.getMinutes())}`
  form.timezone = 'Asia/Shanghai'
  form.basePoints = '10'
  form.cycleDays = '7'
  form.cycleBonusPoints = '50'
  form.status = 'ACTIVE'
  formError.value = ''
}

async function createRule() {
  if (submitting.value) return
  formError.value = ''
  const effectiveFrom = toUtcIso(form.effectiveFromLocal)
  const timezone = form.timezone.trim()
  const basePoints = Number.parseInt(form.basePoints, 10)
  const cycleDays = Number.parseInt(form.cycleDays, 10)
  const cycleBonusPoints = Number.parseInt(form.cycleBonusPoints, 10)
  if (!effectiveFrom) {
    formError.value = '请填写生效时间'
    return
  }
  if (!timezone) {
    formError.value = '请填写业务时区（IANA，如 Asia/Shanghai）'
    return
  }
  if (!Number.isSafeInteger(basePoints) || basePoints < 0 || !Number.isSafeInteger(cycleBonusPoints) || cycleBonusPoints < 0) {
    formError.value = '基础积分与周期奖励必须为非负整数'
    return
  }
  if (!Number.isSafeInteger(cycleDays) || cycleDays < 1 || cycleDays > 365) {
    formError.value = '周期天数需在 1-365 之间'
    return
  }
  submitting.value = true
  try {
    const created = await api.createCheckinRule({
      effectiveFrom,
      timezone,
      basePoints,
      cycleDays,
      cycleBonusPoints,
      status: form.status,
    })
    toast.success(`签到规则 #${created.id} 已创建（${created.timezone}，${created.cycleDays} 天一周期）`)
    await fetchRules()
  } catch (error) {
    formError.value = errorText(error, '创建签到规则失败')
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  initForm()
  void fetchRules()
})
</script>

<template>
  <Card data-testid="checkin-rules-panel">
    <CardHeader>
      <CardTitle class="flex items-center gap-2 text-base">
        <CalendarCheck class="size-4 text-primary" />
        B2C 每日签到规则与周期奖励
      </CardTitle>
      <CardDescription>
        按业务时区划分自然日（UTC 落库），新版本仅对生效时间后的签到生效，历史签到记录与积分不追改。
      </CardDescription>
    </CardHeader>
    <CardContent class="space-y-4">
      <div class="grid gap-3 sm:grid-cols-6">
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">生效时间 *</label>
          <Input v-model="form.effectiveFromLocal" type="datetime-local" data-testid="checkin-rule-effective" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">业务时区 *</label>
          <Input v-model="form.timezone" data-testid="checkin-rule-timezone" placeholder="Asia/Shanghai" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">每日基础积分 *</label>
          <Input v-model="form.basePoints" type="number" min="0" data-testid="checkin-rule-base" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">周期天数 *</label>
          <Input v-model="form.cycleDays" type="number" min="1" max="365" data-testid="checkin-rule-cycle" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">周期奖励积分 *</label>
          <Input v-model="form.cycleBonusPoints" type="number" min="0" data-testid="checkin-rule-bonus" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">状态</label>
          <Select
            v-model="form.status"
            data-testid="checkin-rule-status"
            :options="[
              { label: '生效 (ACTIVE)', value: 'ACTIVE' },
              { label: '停用 (DISABLED)', value: 'DISABLED' },
            ]"
          />
        </div>
      </div>
      <div class="flex items-center gap-2">
        <Button
          type="button"
          data-testid="checkin-rule-submit"
          :disabled="submitting || !canWrite"
          @click="createRule"
        >
          创建规则版本
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" data-testid="checkin-rule-refresh" @click="fetchRules">
          <RefreshCw class="size-3.5" />
          刷新
        </Button>
      </div>
      <p v-if="formError" class="text-xs text-danger" role="alert">{{ formError }}</p>

      <div v-if="loading" class="space-y-2">
        <Skeleton class="h-10 w-full" />
      </div>
      <ErrorState v-else-if="errorMessage" :description="errorMessage" />
      <EmptyState v-else-if="rules.length === 0" title="暂无签到规则" description="创建首个规则后会员即可签到" />
      <Table v-else>
        <TableHeader>
          <TableRow>
            <TableHead>版本</TableHead>
            <TableHead>业务时区</TableHead>
            <TableHead>基础积分 / 周期</TableHead>
            <TableHead>生效时间</TableHead>
            <TableHead>状态</TableHead>
            <TableHead>创建人 / 时间</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow v-for="rule in rules" :key="rule.id" :data-testid="`checkin-rule-${rule.id}`">
            <TableCell class="font-mono text-xs">#{{ rule.id }} v{{ rule.version }}</TableCell>
            <TableCell>{{ rule.timezone }}</TableCell>
            <TableCell>{{ rule.basePoints }} 分 / {{ rule.cycleDays }} 天 +{{ rule.cycleBonusPoints }} 分</TableCell>
            <TableCell><UtcDateTime :value="rule.effectiveFrom" /></TableCell>
            <TableCell><Badge variant="outline">{{ rule.status }}</Badge></TableCell>
            <TableCell class="text-xs text-muted-foreground">
              #{{ rule.createdBy || 'system' }} · <UtcDateTime :value="rule.createdAt" />
            </TableCell>
          </TableRow>
        </TableBody>
      </Table>
    </CardContent>
  </Card>
</template>

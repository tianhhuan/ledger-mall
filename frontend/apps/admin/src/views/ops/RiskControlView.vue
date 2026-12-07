<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Plus, RefreshCw, ShieldAlert, ShieldCheck, Trash2 } from '@lucide/vue'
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
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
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
  RateLimitPolicyView,
  RiskAuditStatsView,
  RiskBlacklistStatus,
  RiskBlacklistView,
  RiskConfigView,
  RiskDimension,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:risk:write'))

// Config state
const configLoading = ref(true)
const configSaving = ref(false)
const configError = ref('')
const config = ref<RiskConfigView | null>(null)
const configForm = reactive({
  registerCaptchaEnabled: false,
  seckillCaptchaEnabled: false,
  loginFailCaptchaThreshold: 3,
})

// Policies & audit stats state
const policiesLoading = ref(true)
const policiesError = ref('')
const rateLimitEnabled = ref(true)
const rateLimits = shallowRef<RateLimitPolicyView[]>([])
const stats = ref<RiskAuditStatsView | null>(null)

// Blacklist state
const blLoading = ref(true)
const blError = ref('')
const blacklist = shallowRef<RiskBlacklistView[]>([])
const blTotal = ref(0)
const blPage = ref(1)
const blPageSize = 20
const dimFilter = ref<'' | RiskDimension>('')
const statusFilter = ref<'' | RiskBlacklistStatus>('')
const keywordFilter = ref('')

// Upsert modal
const modalOpen = ref(false)
const modalSaving = ref(false)
const blForm = reactive<{
  dimension: RiskDimension
  targetValue: string
  reason: string
  status: RiskBlacklistStatus
  expiresHours: string
}>({
  dimension: 'IP',
  targetValue: '',
  reason: '',
  status: 'ACTIVE',
  expiresHours: '',
})

async function loadConfig() {
  configLoading.value = true
  configError.value = ''
  try {
    const res = await api.getRiskConfig()
    config.value = res
    configForm.registerCaptchaEnabled = res.registerCaptchaEnabled
    configForm.seckillCaptchaEnabled = res.seckillCaptchaEnabled
    configForm.loginFailCaptchaThreshold = res.loginFailCaptchaThreshold
  } catch (err) {
    configError.value = err instanceof Error ? err.message : '加载验证码开关配置失败'
  } finally {
    configLoading.value = false
  }
}

async function saveConfig() {
  if (!canWrite.value || configSaving.value) return
  configSaving.value = true
  try {
    const updated = await api.updateRiskConfig({
      registerCaptchaEnabled: configForm.registerCaptchaEnabled,
      seckillCaptchaEnabled: configForm.seckillCaptchaEnabled,
      loginFailCaptchaThreshold: Math.max(1, Math.min(50, Number(configForm.loginFailCaptchaThreshold) || 3)),
    })
    config.value = updated
    toast.success('风控验证码开关配置已保存')
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '保存配置失败')
  } finally {
    configSaving.value = false
  }
}

async function loadPolicies() {
  policiesLoading.value = true
  policiesError.value = ''
  try {
    const res = await api.getRiskPolicies()
    rateLimitEnabled.value = res.enabled
    rateLimits.value = res.rateLimits
    stats.value = res.stats
  } catch (err) {
    policiesError.value = err instanceof Error ? err.message : '加载限流策略与审计计数失败'
  } finally {
    policiesLoading.value = false
  }
}

async function loadBlacklist(page = 1) {
  blLoading.value = true
  blError.value = ''
  blPage.value = page
  try {
    const res = await api.listRiskBlacklist({
      dimension: dimFilter.value || undefined,
      status: statusFilter.value || undefined,
      keyword: keywordFilter.value.trim() || undefined,
      page,
      pageSize: blPageSize,
    })
    blacklist.value = res.items
    blTotal.value = res.total
  } catch (err) {
    blError.value = err instanceof Error ? err.message : '加载风控黑名单失败'
  } finally {
    blLoading.value = false
  }
}

function openCreateModal() {
  blForm.dimension = 'IP'
  blForm.targetValue = ''
  blForm.reason = ''
  blForm.status = 'ACTIVE'
  blForm.expiresHours = ''
  modalOpen.value = true
}

async function submitBlacklist() {
  if (!canWrite.value || modalSaving.value) return
  if (!blForm.targetValue.trim() || !blForm.reason.trim()) {
    toast.error('请填写拦截目标和原因')
    return
  }
  modalSaving.value = true
  try {
    const hours = Number(blForm.expiresHours)
    const expiresAt =
      blForm.expiresHours.trim() && Number.isFinite(hours) && hours > 0
        ? new Date(Date.now() + hours * 3600_000).toISOString()
        : null
    await api.upsertRiskBlacklist({
      dimension: blForm.dimension,
      targetValue: blForm.targetValue.trim(),
      reason: blForm.reason.trim(),
      status: blForm.status,
      expiresAt,
    })
    modalOpen.value = false
    toast.success('黑名单条目已保存')
    await loadBlacklist(1)
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '保存黑名单失败')
  } finally {
    modalSaving.value = false
  }
}

async function handleDeleteBlacklist(item: RiskBlacklistView) {
  if (!canWrite.value) return
  try {
    await api.deleteRiskBlacklist(item.id)
    toast.success(`已移除黑名单 ${item.dimension}: ${item.targetValue}`)
    await loadBlacklist(blPage.value)
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '删除失败')
  }
}

async function refreshAll() {
  await Promise.all([loadConfig(), loadPolicies(), loadBlacklist(blPage.value)])
}

onMounted(() => {
  void refreshAll()
})
</script>

<template>
  <div class="space-y-6" data-testid="risk-control-view">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">风控与限流管理</h1>
        <p class="mt-1 text-xs text-muted-foreground">
          管理 Redis 滑动窗口限流策略、一次性图形验证码开关与多维度（IP / 手机号 / 会员）风控黑名单。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button variant="outline" size="sm" @click="refreshAll">
          <RefreshCw class="mr-1.5 size-3.5" />
          刷新全部
        </Button>
        <Button v-if="canWrite" size="sm" data-testid="risk-add-blacklist-btn" @click="openCreateModal">
          <Plus class="mr-1.5 size-3.5" />
          新增黑名单
        </Button>
      </div>
    </div>

    <!-- Audit Stats -->
    <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
      <Card>
        <CardHeader class="pb-2">
          <CardDescription>限流拦截次数 (429)</CardDescription>
          <CardTitle class="text-2xl font-mono" data-testid="risk-stat-rate-limit">
            {{ stats?.rateLimitBlockedTotal ?? 0 }}
          </CardTitle>
        </CardHeader>
      </Card>
      <Card>
        <CardHeader class="pb-2">
          <CardDescription>黑名单拦截次数 (403)</CardDescription>
          <CardTitle class="text-2xl font-mono" data-testid="risk-stat-blacklist">
            {{ stats?.blacklistBlockedTotal ?? 0 }}
          </CardTitle>
        </CardHeader>
      </Card>
      <Card>
        <CardHeader class="pb-2">
          <CardDescription>图形验证码签发数</CardDescription>
          <CardTitle class="text-2xl font-mono">
            {{ stats?.captchaIssuedTotal ?? 0 }}
          </CardTitle>
        </CardHeader>
      </Card>
      <Card>
        <CardHeader class="pb-2">
          <CardDescription>图形验证码失败数</CardDescription>
          <CardTitle class="text-2xl font-mono">
            {{ stats?.captchaFailedTotal ?? 0 }}
          </CardTitle>
        </CardHeader>
      </Card>
    </div>

    <!-- Captcha Switches -->
    <Card>
      <CardHeader>
        <CardTitle class="flex items-center gap-2 text-base">
          <ShieldCheck class="size-4 text-primary" />
          图形验证码防刷开关
        </CardTitle>
        <CardDescription>
          控制注册、秒杀下单及连续登录失败触发图形验证码的策略开关。
        </CardDescription>
      </CardHeader>
      <CardContent>
        <Skeleton v-if="configLoading" class="h-20 w-full" />
        <ErrorState v-else-if="configError" :message="configError" @retry="loadConfig" />
        <div v-else class="flex flex-wrap items-center justify-between gap-4">
          <div class="flex flex-wrap items-center gap-6 text-sm">
            <label class="flex cursor-pointer items-center gap-2">
              <input
                v-model="configForm.registerCaptchaEnabled"
                type="checkbox"
                :disabled="!canWrite"
                data-testid="risk-toggle-register-captcha"
                class="size-4 rounded border-border accent-primary"
              />
              <span>注册强制图形验证码</span>
            </label>
            <label class="flex cursor-pointer items-center gap-2">
              <input
                v-model="configForm.seckillCaptchaEnabled"
                type="checkbox"
                :disabled="!canWrite"
                data-testid="risk-toggle-seckill-captcha"
                class="size-4 rounded border-border accent-primary"
              />
              <span>秒杀下单强制图形验证码</span>
            </label>
            <label class="flex items-center gap-2">
              <span class="text-muted-foreground">连续登录失败触发阈值</span>
              <Input
                v-model.number="configForm.loginFailCaptchaThreshold"
                type="number"
                min="1"
                max="50"
                :disabled="!canWrite"
                class="w-20"
                data-testid="risk-login-fail-threshold"
              />
              <span class="text-xs text-muted-foreground">次</span>
            </label>
          </div>
          <IdempotentButton
            v-if="canWrite"
            :loading="configSaving"
            data-testid="risk-save-config-btn"
            @click="saveConfig"
          >
            保存开关配置
          </IdempotentButton>
        </div>
      </CardContent>
    </Card>

    <!-- Rate Limit Policies -->
    <Card>
      <CardHeader>
        <div class="flex items-center justify-between">
          <div>
            <CardTitle class="text-base">Redis Lua 滑动窗口限流策略</CardTitle>
            <CardDescription>默认保护注册、登录、领券、秒杀下单、提交评价与媒体预签名端点。</CardDescription>
          </div>
          <Badge :variant="rateLimitEnabled ? 'success' : 'neutral'">
            {{ rateLimitEnabled ? '已启用' : '已关闭' }}
          </Badge>
        </div>
      </CardHeader>
      <CardContent>
        <Skeleton v-if="policiesLoading" class="h-32 w-full" />
        <ErrorState v-else-if="policiesError" :message="policiesError" @retry="loadPolicies" />
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>Operation ID</TableHead>
              <TableHead>受保护动作</TableHead>
              <TableHead>滑动窗口</TableHead>
              <TableHead>单 IP 上限</TableHead>
              <TableHead>单账号上限</TableHead>
              <TableHead>累计拦截</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="p in rateLimits" :key="p.operationId">
              <TableCell class="font-mono text-xs">{{ p.operationId }}</TableCell>
              <TableCell>{{ p.label }}</TableCell>
              <TableCell class="font-mono text-xs">{{ p.windowSeconds }}s</TableCell>
              <TableCell class="font-mono text-xs">{{ p.ipLimit }} 次</TableCell>
              <TableCell class="font-mono text-xs">{{ p.accountLimit }} 次 ({{ p.accountDimension }})</TableCell>
              <TableCell class="font-mono text-xs">
                {{ stats?.byOperation?.[p.operationId] ?? 0 }}
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <!-- Blacklist Management -->
    <Card>
      <CardHeader>
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <CardTitle class="flex items-center gap-2 text-base">
              <ShieldAlert class="size-4 text-destructive" />
              风控黑名单 ({{ blTotal }})
            </CardTitle>
            <CardDescription>支持 IP / MOBILE / MEMBER_ID 维度即时拦截，过期自动放行。</CardDescription>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <select
              v-model="dimFilter"
              class="h-9 rounded-lg border border-border bg-background px-2.5 text-xs"
              @change="loadBlacklist(1)"
            >
              <option value="">全部维度</option>
              <option value="IP">IP</option>
              <option value="MOBILE">MOBILE</option>
              <option value="MEMBER_ID">MEMBER_ID</option>
            </select>
            <select
              v-model="statusFilter"
              class="h-9 rounded-lg border border-border bg-background px-2.5 text-xs"
              @change="loadBlacklist(1)"
            >
              <option value="">全部状态</option>
              <option value="ACTIVE">ACTIVE</option>
              <option value="DISABLED">DISABLED</option>
            </select>
            <Input
              v-model="keywordFilter"
              placeholder="搜索目标值或原因"
              class="h-9 w-44 text-xs"
              @keyup.enter="loadBlacklist(1)"
            />
            <Button variant="outline" size="sm" @click="loadBlacklist(1)">查询</Button>
          </div>
        </div>
      </CardHeader>
      <CardContent>
        <Skeleton v-if="blLoading" class="h-40 w-full" />
        <ErrorState v-else-if="blError" :message="blError" @retry="loadBlacklist(blPage)" />
        <EmptyState
          v-else-if="blacklist.length === 0"
          title="暂无黑名单记录"
          description="当前筛选条件下没有风控黑名单条目。"
        />
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>ID</TableHead>
              <TableHead>维度</TableHead>
              <TableHead>目标值</TableHead>
              <TableHead>拦截原因</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>生效时间</TableHead>
              <TableHead>过期时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="item in blacklist" :key="item.id">
              <TableCell class="font-mono text-xs">{{ item.id }}</TableCell>
              <TableCell>
                <Badge variant="outline">{{ item.dimension }}</Badge>
              </TableCell>
              <TableCell class="font-mono text-xs">{{ item.targetValue }}</TableCell>
              <TableCell class="max-w-xs truncate text-xs">{{ item.reason }}</TableCell>
              <TableCell>
                <Badge :variant="item.status === 'ACTIVE' ? 'danger' : 'neutral'">
                  {{ item.status }}
                </Badge>
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="item.effectiveAt" />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime v-if="item.expiresAt" :value="item.expiresAt" />
                <span v-else class="text-muted-foreground">永久</span>
              </TableCell>
              <TableCell class="text-right">
                <Button
                  v-if="canWrite"
                  variant="ghost"
                  size="sm"
                  class="text-destructive hover:text-destructive"
                  @click="handleDeleteBlacklist(item)"
                >
                  <Trash2 class="size-3.5" />
                </Button>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <!-- Upsert Blacklist Modal -->
    <Dialog v-model:open="modalOpen">
      <DialogContent class="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>新增 / 更新风控黑名单</DialogTitle>
          <DialogDescription>
            同维度同目标会自动更新原因、状态及有效期并立即刷新 Redis 缓存。
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-4 pt-2">
          <div class="space-y-1.5">
            <label class="block text-xs font-medium">拦截维度</label>
            <select
              v-model="blForm.dimension"
              class="h-9 w-full rounded-lg border border-border bg-background px-3 text-sm"
              data-testid="risk-modal-dimension"
            >
              <option value="IP">IP</option>
              <option value="MOBILE">MOBILE</option>
              <option value="MEMBER_ID">MEMBER_ID</option>
            </select>
          </div>
          <div class="space-y-1.5">
            <label class="block text-xs font-medium">目标值</label>
            <Input
              v-model="blForm.targetValue"
              placeholder="如 198.51.100.1 / 13800138000 / 1001"
              data-testid="risk-modal-target"
            />
          </div>
          <div class="space-y-1.5">
            <label class="block text-xs font-medium">拦截原因</label>
            <Input
              v-model="blForm.reason"
              placeholder="例如：高频恶意刷单"
              data-testid="risk-modal-reason"
            />
          </div>
          <div class="grid grid-cols-2 gap-3">
            <div class="space-y-1.5">
              <label class="block text-xs font-medium">状态</label>
              <select
                v-model="blForm.status"
                class="h-9 w-full rounded-lg border border-border bg-background px-3 text-sm"
              >
                <option value="ACTIVE">ACTIVE</option>
                <option value="DISABLED">DISABLED</option>
              </select>
            </div>
            <div class="space-y-1.5">
              <label class="block text-xs font-medium">有效时长（小时，留空永久）</label>
              <Input
                v-model="blForm.expiresHours"
                type="number"
                min="1"
                placeholder="留空为永久"
              />
            </div>
          </div>
          <div class="flex justify-end gap-2 pt-2">
            <Button variant="outline" @click="modalOpen = false">取消</Button>
            <IdempotentButton
              :loading="modalSaving"
              data-testid="risk-modal-submit"
              @click="submitBlacklist"
            >
              确认保存
            </IdempotentButton>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Lock, Plus, ShieldAlert, Unlock, UserPlus, Users } from '@lucide/vue'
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
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  EmptyState,
  IdempotentButton,
  Input,
  Select,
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
import type { MerchantOperatorView } from '@/api/merchantClient'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const api = getMerchantApi()
const auth = useMerchantAuthStore()

const STORAGE_PREFIX = 'lm_merchant_ops_registry_'

const operators = shallowRef<MerchantOperatorView[]>([])
const createOpen = ref(false)
const createError = ref('')
const createForm = reactive({
  username: '',
  password: '',
  displayName: '',
  mobile: '',
  roleCode: 'OPERATOR' as 'OPERATOR' | 'FINANCE',
})

const confirmOpen = ref(false)
const confirmAction = ref<'FROZEN' | 'ACTIVE'>('FROZEN')
const targetOperator = shallowRef<MerchantOperatorView | null>(null)

const manualOperatorId = ref('')
const manualTargetStatus = ref<'FROZEN' | 'ACTIVE'>('FROZEN')

const currentOperatorId = computed(() => auth.operator?.id ?? '')

function storageKey(): string {
  return `${STORAGE_PREFIX}${auth.merchantId || 'default'}`
}

function loadRegistry(): MerchantOperatorView[] {
  const list: MerchantOperatorView[] = []
  try {
    if (typeof localStorage !== 'undefined') {
      const raw = localStorage.getItem(storageKey())
      if (raw) {
        const parsed = JSON.parse(raw) as MerchantOperatorView[]
        if (Array.isArray(parsed)) {
          list.push(...parsed)
        }
      }
    }
  } catch {
    // Ignore parse errors
  }
  return list
}

function saveRegistry(items: MerchantOperatorView[]) {
  try {
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(storageKey(), JSON.stringify(items))
    }
  } catch {
    // Ignore write errors
  }
}

function upsertOperator(op: MerchantOperatorView) {
  const map = new Map<string, MerchantOperatorView>()
  if (auth.operator) {
    map.set(auth.operator.id, auth.operator)
  }
  for (const existing of operators.value) {
    map.set(existing.id, existing)
  }
  map.set(op.id, op)
  const merged = Array.from(map.values())
  operators.value = merged
  saveRegistry(merged)
}

function syncInitialOperators() {
  const map = new Map<string, MerchantOperatorView>()
  for (const item of loadRegistry()) {
    map.set(item.id, item)
  }
  if (auth.operator) {
    map.set(auth.operator.id, auth.operator)
  }
  operators.value = Array.from(map.values())
}

function openCreateModal() {
  createError.value = ''
  createForm.username = ''
  createForm.password = ''
  createForm.displayName = ''
  createForm.mobile = ''
  createForm.roleCode = 'OPERATOR'
  createOpen.value = true
}

async function handleCreateOperator() {
  createError.value = ''
  if (createForm.username.trim().length < 3) {
    createError.value = '登录账号至少需要 3 个字符'
    return
  }
  if (createForm.password.length < 6) {
    createError.value = '初始密码至少需要 6 个字符'
    return
  }
  if (!createForm.displayName.trim()) {
    createError.value = '请输入操作员显示姓名'
    return
  }

  try {
    const created = await api.createOperator({
      username: createForm.username.trim(),
      password: createForm.password,
      displayName: createForm.displayName.trim(),
      mobile: createForm.mobile.trim() || null,
      roleCode: createForm.roleCode,
    })
    upsertOperator(created)
    toast.success(`已创建 ${created.roleCode} 操作员：${created.username}`)
    createOpen.value = false
  } catch (error) {
    if (error instanceof ApiError) {
      createError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    createError.value = error instanceof Error ? error.message : '创建操作员失败'
  }
}

function triggerStatusChange(op: MerchantOperatorView, status: 'FROZEN' | 'ACTIVE') {
  if (op.id === currentOperatorId.value) {
    toast.warning('禁止 OWNER 冻结或停用自身账号')
    return
  }
  targetOperator.value = op
  confirmAction.value = status
  confirmOpen.value = true
}

async function executeStatusChange() {
  if (!targetOperator.value) return
  try {
    const updated = await api.updateOperatorStatus(targetOperator.value.id, {
      status: confirmAction.value,
    })
    upsertOperator(updated)
    if (confirmAction.value === 'FROZEN') {
      toast.success(`已冻结操作员 ${updated.username}，其存量会话已被立即踢出`)
    } else {
      toast.success(`已解冻操作员 ${updated.username}`)
    }
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}

async function handleManualStatusChange() {
  const id = manualOperatorId.value.trim()
  if (!id) {
    toast.warning('请输入目标操作员 ID')
    return
  }
  if (id === currentOperatorId.value) {
    toast.warning('禁止 OWNER 冻结或停用自身账号')
    return
  }
  try {
    const updated = await api.updateOperatorStatus(id, {
      status: manualTargetStatus.value,
    })
    upsertOperator(updated)
    manualOperatorId.value = ''
    toast.success(`操作员 ${updated.username} 状态已更新为 ${updated.status}`)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新操作员状态失败')
  }
}

onMounted(() => {
  syncInitialOperators()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">操作员与安全管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          仅 OWNER 可创建子操作员（OPERATOR / FINANCE）并执行实时冻结踢出控制。
        </p>
      </div>

      <Button type="button" data-testid="open-create-operator-btn" @click="openCreateModal">
        <Plus />
        新增操作员
      </Button>
    </div>

    <div class="flex items-start gap-2.5 rounded-xl border border-info/25 bg-info/8 px-4 py-3 text-xs text-foreground">
      <ShieldAlert class="mt-0.5 size-4 shrink-0 text-info" />
      <span>
        冻结操作员将立即在数据库递增 <code class="font-mono">token_version</code> 并写入 Redis
        <code class="font-mono">op:min_ver</code>，该操作员所有存量 JWT 在下一次请求时立即返回 401 被踢下线。
      </span>
    </div>

    <Card>
      <CardHeader>
        <CardTitle class="text-base">本店操作员台账</CardTitle>
        <CardDescription>
          包含当前登录 OWNER 与本工作台新建/管理的操作员记录（当前契约未提供全量列表查询接口，支持下方按 ID 纳管历史操作员）。
        </CardDescription>
      </CardHeader>
      <CardContent class="p-0">
        <div v-if="operators.length === 0" class="p-6">
          <EmptyState title="暂无操作员记录" description="点击右上角「新增操作员」创建子账号" :icon="Users" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>ID / 编号</TableHead>
              <TableHead>账号 / 姓名</TableHead>
              <TableHead>角色</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>Token 版本</TableHead>
              <TableHead>创建时间</TableHead>
              <TableHead class="text-right">安全操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="op in operators"
              :key="op.id"
              :data-testid="`operator-row-${op.username}`"
            >
              <TableCell class="font-mono text-xs">
                <div>{{ op.id }}</div>
                <div class="text-muted-foreground">{{ op.operatorNo }}</div>
              </TableCell>
              <TableCell>
                <div class="font-medium text-foreground">
                  {{ op.username }}
                  <Badge v-if="op.id === currentOperatorId" variant="neutral" class="ml-1 text-[10px]">
                    当前自身
                  </Badge>
                </div>
                <div class="text-xs text-muted-foreground">{{ op.displayName }}</div>
              </TableCell>
              <TableCell>
                <Badge :variant="op.roleCode === 'OWNER' ? 'default' : op.roleCode === 'FINANCE' ? 'success' : 'info'">
                  {{ op.roleCode }}
                </Badge>
              </TableCell>
              <TableCell>
                <StatusBadge :status="op.status" />
              </TableCell>
              <TableCell class="font-mono text-xs">v{{ op.tokenVersion }}</TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="op.createdAt" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-2">
                  <Button
                    v-if="op.status === 'ACTIVE'"
                    type="button"
                    variant="destructive"
                    size="sm"
                    :disabled="op.id === currentOperatorId"
                    :data-testid="`freeze-operator-${op.username}`"
                    @click="triggerStatusChange(op, 'FROZEN')"
                  >
                    <Lock class="size-3.5" />
                    冻结
                  </Button>
                  <Button
                    v-else
                    type="button"
                    variant="outline"
                    size="sm"
                    :disabled="op.id === currentOperatorId"
                    :data-testid="`unfreeze-operator-${op.username}`"
                    @click="triggerStatusChange(op, 'ACTIVE')"
                  >
                    <Unlock class="size-3.5" />
                    解冻
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <!-- Manual Operator ID Management -->
    <Card>
      <CardHeader>
        <CardTitle class="text-sm">按操作员 ID 快速纳管/调态</CardTitle>
        <CardDescription>若子操作员由早期会话创建，可输入操作员数字 ID 直接调整状态并同步到当前列表。</CardDescription>
      </CardHeader>
      <CardContent class="flex flex-wrap items-center gap-3">
        <Input
          v-model="manualOperatorId"
          class="w-52"
          placeholder="输入操作员 ID（如 1002）"
          data-testid="manual-operator-id-input"
        />
        <Select
          v-model="manualTargetStatus"
          class="w-40"
          :options="[
            { label: '冻结 (FROZEN)', value: 'FROZEN' },
            { label: '解冻 (ACTIVE)', value: 'ACTIVE' },
          ]"
        />
        <IdempotentButton variant="outline" :action="handleManualStatusChange" data-testid="manual-operator-submit">
          执行状态变更
        </IdempotentButton>
      </CardContent>
    </Card>

    <!-- Create Operator Modal -->
    <Dialog v-model:open="createOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="flex items-center gap-2">
            <UserPlus class="size-4 text-primary" />
            新增子操作员
          </DialogTitle>
          <DialogDescription>
            仅允许创建 OPERATOR（商品/订单/售后）或 FINANCE（结算/提现）角色。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-3 py-1">
          <div class="space-y-1.5">
            <label for="op-username" class="text-xs font-medium text-foreground">登录账号 *</label>
            <Input
              id="op-username"
              v-model="createForm.username"
              data-testid="create-op-username"
              placeholder="至少 3 个字符，如 alpha_op"
            />
          </div>
          <div class="space-y-1.5">
            <label for="op-password" class="text-xs font-medium text-foreground">初始密码 *</label>
            <Input
              id="op-password"
              v-model="createForm.password"
              data-testid="create-op-password"
              type="password"
              placeholder="至少 6 位"
            />
          </div>
          <div class="space-y-1.5">
            <label for="op-display-name" class="text-xs font-medium text-foreground">显示姓名 *</label>
            <Input
              id="op-display-name"
              v-model="createForm.displayName"
              data-testid="create-op-display-name"
              placeholder="如 运营小二"
            />
          </div>
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label for="op-role" class="text-xs font-medium text-foreground">分配角色 *</label>
              <Select
                id="op-role"
                v-model="createForm.roleCode"
                data-testid="create-op-role"
                :options="[
                  { label: 'OPERATOR · 运营操作员', value: 'OPERATOR' },
                  { label: 'FINANCE · 财务专员', value: 'FINANCE' },
                ]"
              />
            </div>
            <div class="space-y-1.5">
              <label for="op-mobile" class="text-xs font-medium text-foreground">手机号（可选）</label>
              <Input
                id="op-mobile"
                v-model="createForm.mobile"
                data-testid="create-op-mobile"
                placeholder="13800000000"
              />
            </div>
          </div>

          <p
            v-if="createError"
            role="alert"
            data-testid="create-op-error"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ createError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="createOpen = false">取消</Button>
          <IdempotentButton data-testid="create-op-submit" :action="handleCreateOperator">
            确认创建
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Freeze / Unfreeze ConfirmDialog -->
    <ConfirmDialog
      v-model:open="confirmOpen"
      :title="confirmAction === 'FROZEN' ? '确认冻结该操作员？' : '确认解冻该操作员？'"
      :description="
        confirmAction === 'FROZEN'
          ? `冻结后将立即递增 op:min_ver 踢出该操作员全部在线会话（目标账号：${targetOperator?.username ?? ''}）。`
          : `解冻后操作员 ${targetOperator?.username ?? ''} 可重新登录商户工作台。`
      "
      :tone="confirmAction === 'FROZEN' ? 'danger' : 'default'"
      :confirm-text="confirmAction === 'FROZEN' ? '确认冻结并踢出' : '确认解冻'"
      :on-confirm="executeStatusChange"
    />
  </div>
</template>

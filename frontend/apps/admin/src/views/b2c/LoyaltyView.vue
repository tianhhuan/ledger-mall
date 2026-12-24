<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Coins, RefreshCw, Search, SlidersHorizontal } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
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
  Select,
  Skeleton,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import { getAdminApi, useAuthStore } from '@/stores/auth'
import {
  createB2cAdminApi,
  type B2cLoyaltyProfileView,
  type B2cPointsLedgerView,
} from '@/api/b2cApi'
import type { MemberView } from '@/api/adminClient'
import CheckinRulesPanel from './CheckinRulesPanel.vue'

const auth = useAuthStore()
const coreApi = getAdminApi()
const b2cApi = createB2cAdminApi()

const memberIdInput = ref('')
const memberOptions = shallowRef<MemberView[]>([])
const loading = ref(false)
const errorMessage = ref('')
const profile = shallowRef<B2cLoyaltyProfileView | null>(null)
const sessionLedgers = shallowRef<B2cPointsLedgerView[]>([])

const canWrite = computed(() => auth.hasPermission('mall:b2c-loyalty:write'))

const adjustOpen = ref(false)
const adjustError = ref('')
const replayNotice = ref('')
const adjustForm = reactive({
  deltaPoints: '500',
  growthDelta: '0',
  remark: '',
  idempotencyKey: createIdempotencyKey('pts'),
})

async function loadRecentMembers() {
  if (!auth.hasPermission('mall:member:read')) return
  try {
    const res = await coreApi.listMembers({ page: 1, pageSize: 20 })
    memberOptions.value = res.items
    if (!memberIdInput.value && res.items[0]) {
      memberIdInput.value = res.items[0].id
    }
  } catch {
    // Non-fatal helper
  }
}

async function queryLoyalty() {
  const memberId = memberIdInput.value.trim()
  if (!memberId) {
    errorMessage.value = '请输入或选择会员 ID (memberId)'
    return
  }
  loading.value = true
  errorMessage.value = ''
  try {
    profile.value = await b2cApi.getMemberLoyalty(memberId)
  } catch (error) {
    profile.value = null
    if (error instanceof ApiError) {
      errorMessage.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
    } else {
      errorMessage.value = error instanceof Error ? error.message : '查询会员积分失败'
    }
  } finally {
    loading.value = false
  }
}

function openAdjustModal() {
  adjustError.value = ''
  replayNotice.value = ''
  adjustForm.deltaPoints = '500'
  adjustForm.growthDelta = '0'
  adjustForm.remark = ''
  adjustForm.idempotencyKey = createIdempotencyKey('pts')
  adjustOpen.value = true
}

function regenerateKey() {
  adjustForm.idempotencyKey = createIdempotencyKey('pts')
  replayNotice.value = ''
}

async function handleAdjustPoints() {
  if (!profile.value) return
  adjustError.value = ''
  replayNotice.value = ''

  const deltaPoints = Number.parseInt(String(adjustForm.deltaPoints ?? '').trim(), 10)
  const growthDelta = Number.parseInt(String(adjustForm.growthDelta ?? '0').trim() || '0', 10)
  const idempotencyKey = adjustForm.idempotencyKey.trim()

  if (!Number.isSafeInteger(deltaPoints) || deltaPoints === 0) {
    adjustError.value = '积分变动值必须为非零整数（正数发放，负数扣减）'
    return
  }
  if (!Number.isSafeInteger(growthDelta)) {
    adjustError.value = '成长值变动必须为整数'
    return
  }
  if (!idempotencyKey) {
    adjustError.value = '幂等键 (idempotencyKey) 不能为空'
    return
  }

  try {
    const res = await b2cApi.adjustMemberPoints(profile.value.account.memberId, {
      idempotencyKey,
      deltaPoints,
      growthDelta,
      remark: adjustForm.remark.trim() || undefined,
    })

    profile.value = {
      ...profile.value,
      account: res.account,
    }
    // Refresh full profile so currentTier/nextTier stay accurate
    profile.value = await b2cApi.getMemberLoyalty(res.account.memberId)

    const exists = sessionLedgers.value.some((e) => e.id === res.ledgerEntry.id)
    if (!exists) {
      sessionLedgers.value = [res.ledgerEntry, ...sessionLedgers.value]
    }

    if (res.idempotentReplay) {
      const msg = `幂等重放命中（key=${idempotencyKey}）：返回既有流水 #${res.ledgerEntry.id}，未重复调账。`
      replayNotice.value = msg
      toast.info(msg)
    } else {
      toast.success(`积分调账成功：当前可用积分 ${res.account.pointsBalance}`)
    }
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_B2C_INSUFFICIENT_POINTS' || error.status === 409) {
        const msg = `调账被拦截（${error.status} ${error.errorCode ?? 'CONFLICT'}）：${error.message}`
        adjustError.value = msg
        toast.warning(msg)
        return
      }
      adjustError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    adjustError.value = error instanceof Error ? error.message : '积分调账失败'
  }
}

onMounted(async () => {
  await loadRecentMembers()
  if (memberIdInput.value) {
    await queryLoyalty()
  }
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">B2C 会员积分查询与调账</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          按会员 ID 查询等级、成长值与积分余额，并支持带幂等键的手工积分调账与冲正。
        </p>
      </div>
    </div>

    <!-- Search Card -->
    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-3">
        <div class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">快捷选择会员（可选）</label>
          <Select v-model="memberIdInput" @change="queryLoyalty">
            <option value="">手动输入 memberId</option>
            <option v-for="m in memberOptions" :key="m.id" :value="m.id">
              {{ m.id }} · {{ m.nickname }} ({{ m.mobile }})
            </option>
          </Select>
        </div>
        <div class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">会员 ID (memberId)</label>
          <Input
            v-model="memberIdInput"
            placeholder="输入会员 ID，如 1"
            data-testid="loyalty-member-id-input"
            @keyup.enter="queryLoyalty"
          />
        </div>
        <div class="flex items-end gap-2">
          <Button
            type="button"
            size="sm"
            class="flex-1"
            :disabled="loading"
            data-testid="loyalty-query-btn"
            @click="queryLoyalty"
          >
            <Search class="size-3.5" />
            查询积分账户
          </Button>
          <Button
            v-if="profile"
            type="button"
            variant="outline"
            size="sm"
            :disabled="loading"
            @click="queryLoyalty"
          >
            <RefreshCw :class="{ 'animate-spin': loading }" />
          </Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="queryLoyalty" />

    <div v-else-if="loading" class="grid gap-4 sm:grid-cols-4">
      <Skeleton v-for="i in 4" :key="i" class="h-28 w-full rounded-xl" />
    </div>

    <Card v-else-if="!profile">
      <CardContent class="p-6">
        <EmptyState
          title="请输入会员 ID 查询"
          description="输入会员 ID 后可查看该会员当前等级、成长值、可用积分并执行手工调账。"
        >
          <template #icon>
            <Coins class="size-5" />
          </template>
        </EmptyState>
      </CardContent>
    </Card>

    <template v-else>
      <!-- Account Summary Cards -->
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex items-center gap-2">
          <Badge variant="info" class="font-mono">memberId: {{ profile.account.memberId }}</Badge>
          <Badge variant="outline">{{ profile.currentTier?.tierName ?? profile.account.tierCode }}</Badge>
          <span v-if="profile.nextTier" class="text-xs text-muted-foreground">
            距下一等级 {{ profile.nextTier.tierName }} 还需
            {{ Math.max(0, profile.nextTier.minGrowthValue - profile.account.growthValue) }} 成长值
          </span>
        </div>

        <Button
          v-if="canWrite"
          type="button"
          size="sm"
          data-testid="open-adjust-points-btn"
          @click="openAdjustModal"
        >
          <SlidersHorizontal class="size-3.5" />
          手工调整积分
        </Button>
      </div>

      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Card>
          <CardContent class="p-5">
            <p class="text-xs text-muted-foreground">当前可用积分</p>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground" data-testid="loyalty-points-balance">
              {{ profile.account.pointsBalance }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">版本 v{{ profile.account.version }}</p>
          </CardContent>
        </Card>
        <Card>
          <CardContent class="p-5">
            <p class="text-xs text-muted-foreground">当前成长值</p>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground">
              {{ profile.account.growthValue }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">等级 {{ profile.account.tierCode }}</p>
          </CardContent>
        </Card>
        <Card>
          <CardContent class="p-5">
            <p class="text-xs text-muted-foreground">累计获得积分</p>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-success">
              +{{ profile.account.lifetimePointsEarned }}
            </p>
          </CardContent>
        </Card>
        <Card>
          <CardContent class="p-5">
            <p class="text-xs text-muted-foreground">累计消耗积分</p>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-muted-foreground">
              -{{ profile.account.lifetimePointsSpent }}
            </p>
          </CardContent>
        </Card>
      </div>

      <!-- Session Adjustment Ledger -->
      <Card>
        <CardHeader>
          <CardTitle>本次会话调账流水记录</CardTitle>
          <CardDescription>
            展示手工调账接口返回的新增/幂等重放积分流水（mall_b2c_points_ledger）
          </CardDescription>
        </CardHeader>
        <CardContent class="p-0">
          <div v-if="sessionLedgers.length === 0" class="p-5 text-xs text-muted-foreground">
            暂无本次调账流水，点击右上角「手工调整积分」发起调账后将在此展示流水凭证。
          </div>
          <div v-else class="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>流水 ID</TableHead>
                  <TableHead>变动类型</TableHead>
                  <TableHead class="text-right">积分变动</TableHead>
                  <TableHead class="text-right">变动后余额</TableHead>
                  <TableHead class="text-right">成长值变动</TableHead>
                  <TableHead>幂等键</TableHead>
                  <TableHead>备注</TableHead>
                  <TableHead>时间</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="entry in sessionLedgers" :key="entry.id">
                  <TableCell class="font-mono text-xs">{{ entry.id }}</TableCell>
                  <TableCell>
                    <Badge variant="outline">{{ entry.changeType }}</Badge>
                  </TableCell>
                  <TableCell
                    class="text-right font-semibold tabular-nums"
                    :class="entry.deltaPoints >= 0 ? 'text-success' : 'text-danger'"
                  >
                    {{ entry.deltaPoints > 0 ? `+${entry.deltaPoints}` : entry.deltaPoints }}
                  </TableCell>
                  <TableCell class="text-right tabular-nums">{{ entry.balanceAfter }}</TableCell>
                  <TableCell class="text-right tabular-nums text-muted-foreground">
                    {{ entry.growthDelta > 0 ? `+${entry.growthDelta}` : entry.growthDelta }}
                  </TableCell>
                  <TableCell class="max-w-44 truncate font-mono text-[11px] text-muted-foreground">
                    {{ entry.idempotencyKey }}
                  </TableCell>
                  <TableCell class="text-xs text-muted-foreground">{{ entry.remark || '—' }}</TableCell>
                  <TableCell>
                    <UtcDateTime :value="entry.createdAt" />
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
        </CardContent>
      </Card>
    </template>

    <!-- Adjust Points Dialog -->
    <Dialog v-model:open="adjustOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">手工调整会员积分</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            会员 ID {{ profile?.account.memberId }} · 当前可用积分 {{ profile?.account.pointsBalance }}
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">积分变动值（正加负减）*</label>
              <Input
                v-model="adjustForm.deltaPoints"
                type="number"
                placeholder="例如 500 或 -999"
                data-testid="adjust-delta-points-input"
              />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">成长值变动</label>
              <Input v-model="adjustForm.growthDelta" type="number" placeholder="0" />
            </div>
          </div>

          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">幂等键 (idempotencyKey) *</label>
            <div class="flex gap-2">
              <Input
                v-model="adjustForm.idempotencyKey"
                class="font-mono text-xs"
                data-testid="adjust-idempotency-input"
              />
              <Button type="button" variant="outline" size="sm" @click="regenerateKey">
                换新键
              </Button>
            </div>
            <p class="text-[11px] text-muted-foreground">
              保持同一幂等键再次提交将触发后端幂等重放，不会重复增减积分。
            </p>
          </div>

          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">调账原因 / 备注</label>
            <Textarea
              v-model="adjustForm.remark"
              placeholder="例如 客诉补偿 / 错误积分扣回"
              data-testid="adjust-remark-input"
            />
          </div>

          <p
            v-if="replayNotice"
            role="status"
            data-testid="adjust-replay-notice"
            class="rounded-lg border border-info/35 bg-info/10 px-3 py-2 text-xs text-info"
          >
            {{ replayNotice }}
          </p>

          <p
            v-if="adjustError"
            role="alert"
            data-testid="adjust-error-alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ adjustError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="adjustOpen = false">关闭</Button>
          <IdempotentButton data-testid="adjust-points-submit" :action="handleAdjustPoints">
            提交调账
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
    <CheckinRulesPanel />
  </div>
</template>

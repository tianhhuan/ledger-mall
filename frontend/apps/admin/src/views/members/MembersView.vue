<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Ban, CheckCircle2, RefreshCw, ShieldAlert, Users } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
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
import type { MemberStatus, MemberView } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()

const canWrite = computed(() => auth.hasPermission('mall:member:write'))

const loading = ref(true)
const errorMessage = ref('')
const members = shallowRef<MemberView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | MemberStatus,
  mobile: '',
})

async function fetchMembers() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listMembers({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      mobile: filters.mobile.trim() || undefined,
    })
    members.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '加载会员列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchMembers()
}

function resetFilters() {
  filters.status = ''
  filters.mobile = ''
  applyFilters()
}

async function handleStatusChange(member: MemberView, target: MemberStatus) {
  try {
    const updated = await api.updateMemberStatus(member.id, { status: target })
    toast.success(
      `会员 ${updated.nickname} 状态已更新为 ${updated.status}（tokenVersion=${updated.tokenVersion}）`,
    )
    await fetchMembers()
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '更新会员状态失败')
  }
}

onMounted(() => {
  void fetchMembers()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">会员管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          查看商城注册会员、账户状态与令牌版本；冻结或禁用会员将即时递增 <code class="font-mono">token_version</code> 并吊销登录态。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchMembers">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新
      </Button>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-4">
        <Select
          v-model="filters.status"
          data-testid="filter-member-status"
          :options="[
            { label: '全部状态', value: '' },
            { label: '正常 (ACTIVE)', value: 'ACTIVE' },
            { label: '已冻结 (FROZEN)', value: 'FROZEN' },
            { label: '已禁用 (DISABLED)', value: 'DISABLED' },
          ]"
        />
        <Input
          v-model="filters.mobile"
          data-testid="filter-member-mobile"
          placeholder="手机号搜索"
          class="sm:col-span-2"
          @keyup.enter="applyFilters"
        />
        <div class="flex gap-2">
          <Button type="button" class="flex-1" @click="applyFilters">查询</Button>
          <Button type="button" variant="outline" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <Card>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-6">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <div v-else-if="errorMessage" class="p-6">
          <ErrorState :description="errorMessage" @retry="fetchMembers" />
        </div>
        <div v-else-if="members.length === 0" class="p-6">
          <EmptyState title="暂无符合条件的会员" description="调整筛选条件后重试" :icon="Users" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>会员编号 / 昵称</TableHead>
              <TableHead>手机号</TableHead>
              <TableHead>Token 版本</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>最近登录 / 注册时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="m in members"
              :key="m.id"
              :data-testid="`member-row-${m.id}`"
            >
              <TableCell>
                <p class="font-medium text-foreground">{{ m.nickname }}</p>
                <p class="font-mono text-xs text-muted-foreground">{{ m.memberNo }} · #{{ m.id }}</p>
              </TableCell>
              <TableCell class="font-mono text-xs">{{ m.mobile }}</TableCell>
              <TableCell class="font-mono text-xs">
                <Badge variant="outline">v{{ m.tokenVersion }}</Badge>
              </TableCell>
              <TableCell>
                <StatusBadge :status="m.status" :data-testid="`member-status-${m.id}`" />
              </TableCell>
              <TableCell class="text-xs text-muted-foreground">
                <div v-if="m.lastLoginAt">
                  最近：<UtcDateTime :value="m.lastLoginAt" />
                </div>
                <div>
                  注册：<UtcDateTime :value="m.createdAt" />
                </div>
              </TableCell>
              <TableCell class="text-right">
                <div v-if="canWrite" class="inline-flex items-center gap-1.5">
                  <IdempotentButton
                    v-if="m.status === 'ACTIVE'"
                    size="sm"
                    variant="outline"
                    :data-testid="`freeze-member-${m.id}`"
                    :action="() => handleStatusChange(m, 'FROZEN')"
                  >
                    <ShieldAlert class="size-3.5 text-warning" />
                    冻结
                  </IdempotentButton>
                  <IdempotentButton
                    v-if="m.status !== 'DISABLED'"
                    size="sm"
                    variant="destructive"
                    :data-testid="`disable-member-${m.id}`"
                    :action="() => handleStatusChange(m, 'DISABLED')"
                  >
                    <Ban class="size-3.5" />
                    禁用
                  </IdempotentButton>
                  <IdempotentButton
                    v-if="m.status !== 'ACTIVE'"
                    size="sm"
                    variant="outline"
                    :data-testid="`activate-member-${m.id}`"
                    :action="() => handleStatusChange(m, 'ACTIVE')"
                  >
                    <CheckCircle2 class="size-3.5 text-primary" />
                    恢复启用
                  </IdempotentButton>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Pagination
      v-if="total > pageSize"
      v-model:page="page"
      :total="total"
      :page-size="pageSize"
      @update:page="fetchMembers"
    />
  </div>
</template>

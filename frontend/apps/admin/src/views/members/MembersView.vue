<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Ban, CheckCircle2, RefreshCw, ShieldAlert, Trash2, UserRoundSearch, Users } from '@lucide/vue'
import { ApiError, formatCents, formatUtcDateTime } from '@ledgermall/api'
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
  AdminMemberDetailView,
  MemberAfterSaleBriefView,
  MemberAuditView,
  MemberCouponBriefView,
  MemberGroupView,
  MemberOrderBriefView,
  MemberStatus,
  MemberTagView,
  MemberView,
} from '@/api/admin/ops'
import { createB2cAdminApi, type B2cLoyaltyProfileView } from '@/api/b2cApi'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const b2cApi = createB2cAdminApi()
const auth = useAuthStore()

const canWrite = computed(() => auth.hasPermission('mall:member:write'))
const canReadB2cLoyalty = computed(
  () => auth.deploymentPath === 'b2c' && auth.hasPermission('mall:b2c-loyalty:read'),
)

const loading = ref(true)
const errorMessage = ref('')
const members = shallowRef<MemberView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const tags = shallowRef<MemberTagView[]>([])
const groups = shallowRef<MemberGroupView[]>([])
const auditLogs = shallowRef<MemberAuditView[]>([])
const tagName = ref('')
const groupName = ref('')
const selectedIds = ref<string[]>([])
const batchTarget = ref('')

const filters = reactive({
  status: '' as '' | MemberStatus,
  mobile: '',
  tagId: '',
  groupId: '',
})

const detailMemberId = ref('')
const detailLoading = ref(false)
const detailError = ref('')
const detail = shallowRef<AdminMemberDetailView | null>(null)
const detailOrders = shallowRef<MemberOrderBriefView[]>([])
const detailOrdersTotal = ref(0)
const detailOrdersPage = ref(1)
const detailAfterSales = shallowRef<MemberAfterSaleBriefView[]>([])
const detailAfterSalesTotal = ref(0)
const detailAfterSalesPage = ref(1)
const detailCoupons = shallowRef<MemberCouponBriefView[]>([])
const detailPageSize = 10
const loyalty = shallowRef<B2cLoyaltyProfileView | null>(null)
const loyaltyError = ref('')

const allSelected = computed(
  () => members.value.length > 0 && members.value.every((m) => selectedIds.value.includes(m.id)),
)

function errorText(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    return `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
  }
  return error instanceof Error ? error.message : fallback
}

async function fetchMembers() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listMembers({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      mobile: filters.mobile.trim() || undefined,
      tagId: filters.tagId || undefined,
      groupId: filters.groupId || undefined,
    })
    members.value = res.items
    total.value = res.total
    selectedIds.value = selectedIds.value.filter((id) => res.items.some((m) => m.id === id))
  } catch (error) {
    errorMessage.value = errorText(error, '加载会员列表失败')
  } finally {
    loading.value = false
  }
}

async function fetchSegments() {
  const [tagRes, groupRes, auditRes] = await Promise.allSettled([
    api.listMemberTags(),
    api.listMemberGroups(),
    api.listMemberAuditLogs({ page: 1, pageSize: 10 }),
  ])
  if (tagRes.status === 'fulfilled') tags.value = tagRes.value
  if (groupRes.status === 'fulfilled') groups.value = groupRes.value
  if (auditRes.status === 'fulfilled') auditLogs.value = auditRes.value.items
}

function applyFilters() {
  page.value = 1
  void fetchMembers()
}

function resetFilters() {
  filters.status = ''
  filters.mobile = ''
  filters.tagId = ''
  filters.groupId = ''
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
    toast.error(errorText(error, '更新会员状态失败'))
  }
}

function toggleMember(id: string) {
  selectedIds.value = selectedIds.value.includes(id)
    ? selectedIds.value.filter((x) => x !== id)
    : [...selectedIds.value, id]
}

function toggleAll() {
  selectedIds.value = allSelected.value ? [] : members.value.map((m) => m.id)
}

async function createTag() {
  const name = tagName.value.trim()
  if (!name) {
    toast.warning('请输入标签名称')
    return
  }
  try {
    const created = await api.createMemberTag({ name })
    tagName.value = ''
    toast.success(`标签「${created.name}」已创建`)
    await fetchSegments()
  } catch (error) {
    toast.error(errorText(error, '创建标签失败'))
  }
}

async function removeTag(tag: MemberTagView) {
  try {
    await api.deleteMemberTag(tag.id)
    toast.success(`标签「${tag.name}」已删除`)
    if (filters.tagId === tag.id) filters.tagId = ''
    await Promise.all([fetchSegments(), fetchMembers()])
  } catch (error) {
    toast.error(errorText(error, '删除标签失败'))
  }
}

async function createGroup() {
  const name = groupName.value.trim()
  if (!name) {
    toast.warning('请输入分组名称')
    return
  }
  try {
    const created = await api.createMemberGroup({ name })
    groupName.value = ''
    toast.success(`分组「${created.name}」已创建`)
    await fetchSegments()
  } catch (error) {
    toast.error(errorText(error, '创建分组失败'))
  }
}

async function removeGroup(group: MemberGroupView) {
  try {
    await api.deleteMemberGroup(group.id)
    toast.success(`分组「${group.name}」已删除`)
    if (filters.groupId === group.id) filters.groupId = ''
    await Promise.all([fetchSegments(), fetchMembers()])
  } catch (error) {
    toast.error(errorText(error, '删除分组失败'))
  }
}

async function runBatch(action: 'ADD' | 'REMOVE') {
  if (selectedIds.value.length === 0) {
    toast.warning('请先勾选需要批量操作的会员')
    return
  }
  const [kind, id] = String(batchTarget.value || '').split(':')
  if (!kind || !id) {
    toast.warning('请选择目标标签或分组')
    return
  }
  try {
    const body = { action, memberIds: selectedIds.value }
    const res = kind === 'tag'
      ? await api.batchBindMemberTag(id, body)
      : await api.batchBindMemberGroup(id, body)
    toast.success(
      `请求 ${res.requestedCount} 人：新增 ${res.addedCount}，移除 ${res.removedCount}，跳过 ${res.skippedCount}（审计 #${res.auditId}）`,
    )
    selectedIds.value = []
    await Promise.all([fetchMembers(), fetchSegments()])
  } catch (error) {
    toast.error(errorText(error, '批量操作失败'))
  }
}

async function loadMemberOrders(memberId: string, targetPage: number) {
  detailOrdersPage.value = targetPage
  const res = await api.listMemberOrders(memberId, { page: targetPage, pageSize: detailPageSize })
  detailOrders.value = res.items
  detailOrdersTotal.value = res.total
}

async function loadMemberAfterSales(memberId: string, targetPage: number) {
  detailAfterSalesPage.value = targetPage
  const res = await api.listMemberAfterSales(memberId, { page: targetPage, pageSize: detailPageSize })
  detailAfterSales.value = res.items
  detailAfterSalesTotal.value = res.total
}

async function openDetail(member: MemberView) {
  detailMemberId.value = member.id
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  loyalty.value = null
  loyaltyError.value = ''
  detailOrders.value = []
  detailAfterSales.value = []
  detailCoupons.value = []
  try {
    const [summary, ordersRes, asRes, coupons] = await Promise.all([
      api.getMemberDetail(member.id),
      api.listMemberOrders(member.id, { page: 1, pageSize: detailPageSize }),
      api.listMemberAfterSales(member.id, { page: 1, pageSize: detailPageSize }),
      api.listMemberCoupons(member.id),
    ])
    detail.value = summary
    detailOrders.value = ordersRes.items
    detailOrdersTotal.value = ordersRes.total
    detailOrdersPage.value = ordersRes.page
    detailAfterSales.value = asRes.items
    detailAfterSalesTotal.value = asRes.total
    detailAfterSalesPage.value = asRes.page
    detailCoupons.value = coupons
    if (canReadB2cLoyalty.value) {
      try {
        loyalty.value = await b2cApi.getMemberLoyalty(member.id)
      } catch (error) {
        loyaltyError.value = errorText(error, '加载 B2C 等级积分失败')
      }
    }
  } catch (error) {
    detailError.value = errorText(error, '加载会员详情失败')
  } finally {
    detailLoading.value = false
  }
}

function closeDetail() {
  detailMemberId.value = ''
  detail.value = null
  detailError.value = ''
  loyalty.value = null
  loyaltyError.value = ''
}

async function pageOrders(targetPage: number) {
  try {
    await loadMemberOrders(detailMemberId.value, targetPage)
  } catch (error) {
    toast.error(errorText(error, '加载会员订单失败'))
  }
}

async function pageAfterSales(targetPage: number) {
  try {
    await loadMemberAfterSales(detailMemberId.value, targetPage)
  } catch (error) {
    toast.error(errorText(error, '加载会员售后失败'))
  }
}

onMounted(() => {
  void fetchMembers()
  void fetchSegments()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">会员管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          会员标签与分组、批量绑定及审计、会员消费汇总与订单/售后/优惠券详情；手机号在管理与详情中脱敏展示。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchMembers">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新
      </Button>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-6">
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
          @keyup.enter="applyFilters"
        />
        <Select
          v-model="filters.tagId"
          data-testid="filter-member-tag"
          :options="[{ label: '全部标签', value: '' }, ...tags.map((t) => ({ label: t.name, value: t.id }))]"
        />
        <Select
          v-model="filters.groupId"
          data-testid="filter-member-group"
          :options="[{ label: '全部分组', value: '' }, ...groups.map((g) => ({ label: g.name, value: g.id }))]"
        />
        <div class="flex gap-2 sm:col-span-2">
          <Button type="button" class="flex-1" data-testid="member-search-btn" @click="applyFilters">查询</Button>
          <Button type="button" variant="outline" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <div class="grid gap-4 lg:grid-cols-2">
      <Card>
        <CardHeader>
          <CardTitle class="text-base">会员标签</CardTitle>
          <CardDescription>删除已绑定的标签会被服务端拒绝，避免误删引用。</CardDescription>
        </CardHeader>
        <CardContent class="space-y-3">
          <div v-if="canWrite" class="flex gap-2">
            <Input v-model="tagName" placeholder="新标签名称" data-testid="tag-name-input" />
            <Button type="button" data-testid="create-tag-btn" @click="createTag">新增标签</Button>
          </div>
          <div v-if="tags.length === 0" class="text-xs text-muted-foreground">暂无标签</div>
          <div
            v-for="tag in tags"
            :key="tag.id"
            :data-testid="`tag-row-${tag.id}`"
            class="flex items-center justify-between rounded-lg border border-border px-3 py-2 text-sm"
          >
            <div class="flex items-center gap-2">
              <Badge variant="outline">{{ tag.color || 'TAG' }}</Badge>
              <span>{{ tag.name }}</span>
              <span class="text-xs text-muted-foreground">{{ tag.memberCount }} 人</span>
            </div>
            <Button
              v-if="canWrite"
              type="button"
              size="sm"
              variant="outline"
              :data-testid="`delete-tag-${tag.id}`"
              @click="removeTag(tag)"
            >
              <Trash2 class="size-3.5" />
              删除
            </Button>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle class="text-base">会员分组</CardTitle>
          <CardDescription>按分组维护人群并批量调整成员。</CardDescription>
        </CardHeader>
        <CardContent class="space-y-3">
          <div v-if="canWrite" class="flex gap-2">
            <Input v-model="groupName" placeholder="新分组名称" data-testid="group-name-input" />
            <Button type="button" data-testid="create-group-btn" @click="createGroup">新增分组</Button>
          </div>
          <div v-if="groups.length === 0" class="text-xs text-muted-foreground">暂无分组</div>
          <div
            v-for="group in groups"
            :key="group.id"
            :data-testid="`group-row-${group.id}`"
            class="flex items-center justify-between rounded-lg border border-border px-3 py-2 text-sm"
          >
            <div class="flex items-center gap-2">
              <span>{{ group.name }}</span>
              <span class="text-xs text-muted-foreground">{{ group.memberCount }} 人</span>
            </div>
            <Button
              v-if="canWrite"
              type="button"
              size="sm"
              variant="outline"
              :data-testid="`delete-group-${group.id}`"
              @click="removeGroup(group)"
            >
              <Trash2 class="size-3.5" />
              删除
            </Button>
          </div>
        </CardContent>
      </Card>
    </div>

    <Card v-if="canWrite">
      <CardContent class="flex flex-wrap items-center gap-3 p-4">
        <span class="text-sm font-medium">批量绑定：已勾选 {{ selectedIds.length }} 人</span>
        <Select
          v-model="batchTarget"
          data-testid="batch-target-select"
          :options="[
            { label: '选择目标标签/分组', value: '' },
            ...tags.map((t) => ({ label: `标签 · ${t.name}`, value: `tag:${t.id}` })),
            ...groups.map((g) => ({ label: `分组 · ${g.name}`, value: `group:${g.id}` })),
          ]"
        />
        <Button type="button" size="sm" data-testid="batch-add-btn" @click="runBatch('ADD')">批量加入</Button>
        <Button type="button" size="sm" variant="outline" data-testid="batch-remove-btn" @click="runBatch('REMOVE')">
          批量移除
        </Button>
      </CardContent>
    </Card>

    <Card>
      <CardHeader>
        <CardTitle class="text-base">会员列表</CardTitle>
        <CardDescription>支持按状态、脱敏手机号、标签与分组筛选。</CardDescription>
      </CardHeader>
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
              <TableHead>
                <input type="checkbox" :checked="allSelected" aria-label="全选" @change="toggleAll" />
              </TableHead>
              <TableHead>会员编号 / 昵称</TableHead>
              <TableHead>手机号</TableHead>
              <TableHead>Token 版本</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>最近登录 / 注册时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="m in members" :key="m.id" :data-testid="`member-row-${m.id}`">
              <TableCell>
                <input
                  type="checkbox"
                  :checked="selectedIds.includes(m.id)"
                  :data-testid="`select-member-${m.id}`"
                  @change="toggleMember(m.id)"
                />
              </TableCell>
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
                <div v-if="m.lastLoginAt">最近：<UtcDateTime :value="m.lastLoginAt" /></div>
                <div>注册：<UtcDateTime :value="m.createdAt" /></div>
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-1.5">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    :data-testid="`view-member-${m.id}`"
                    @click="openDetail(m)"
                  >
                    <UserRoundSearch class="size-3.5" />
                    详情
                  </Button>
                  <template v-if="canWrite">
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
                  </template>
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

    <Card v-if="detailMemberId" data-testid="member-detail">
      <CardHeader class="flex flex-row items-center justify-between">
        <div>
          <CardTitle class="text-base">会员详情 #{{ detailMemberId }}</CardTitle>
          <CardDescription>消费净额按已支付订单实付减退款汇总，可与订单列表逐笔核对。</CardDescription>
        </div>
        <Button type="button" size="sm" variant="outline" data-testid="close-member-detail" @click="closeDetail">关闭</Button>
      </CardHeader>
      <CardContent class="space-y-4">
        <div v-if="detailLoading" class="space-y-2">
          <Skeleton class="h-8 w-full" />
          <Skeleton class="h-20 w-full" />
        </div>
        <ErrorState v-else-if="detailError" :description="detailError" />
        <template v-else-if="detail">
          <div class="flex flex-wrap items-center gap-3 text-sm">
            <span class="font-medium">{{ detail.member.nickname }}</span>
            <span class="font-mono text-xs text-muted-foreground">{{ detail.member.memberNo }}</span>
            <span class="font-mono text-xs text-muted-foreground">{{ detail.member.mobile }}</span>
            <StatusBadge :status="detail.member.status" />
          </div>
          <div class="flex flex-wrap gap-2">
            <Badge v-for="t in detail.tags" :key="t.id" variant="outline">标签 · {{ t.name }}</Badge>
            <Badge v-for="g in detail.groups" :key="g.id" variant="neutral">分组 · {{ g.name }}</Badge>
          </div>
          <div class="grid gap-3 sm:grid-cols-4">
            <div class="rounded-lg border border-border p-3 text-sm">
              <p class="text-xs text-muted-foreground">订单数 / 已支付</p>
              <p class="font-semibold">{{ detail.summary.orderCount }} / {{ detail.summary.paidOrderCount }}</p>
            </div>
            <div class="rounded-lg border border-border p-3 text-sm">
              <p class="text-xs text-muted-foreground">已支付金额</p>
              <p class="font-semibold">{{ formatCents(detail.summary.paidAmountCents) }}</p>
            </div>
            <div class="rounded-lg border border-border p-3 text-sm">
              <p class="text-xs text-muted-foreground">退款金额</p>
              <p class="font-semibold">{{ formatCents(detail.summary.refundedAmountCents) }}</p>
            </div>
            <div class="rounded-lg border border-border p-3 text-sm" data-testid="member-net-paid">
              <p class="text-xs text-muted-foreground">消费净额</p>
              <p class="font-semibold">{{ formatCents(detail.summary.netPaidAmountCents) }}</p>
            </div>
            <div class="rounded-lg border border-border p-3 text-sm">
              <p class="text-xs text-muted-foreground">售后单</p>
              <p class="font-semibold">{{ detail.summary.afterSaleCount }}</p>
            </div>
            <div class="rounded-lg border border-border p-3 text-sm">
              <p class="text-xs text-muted-foreground">优惠券（可用/总数）</p>
              <p class="font-semibold">{{ detail.summary.availableCouponCount }} / {{ detail.summary.couponCount }}</p>
            </div>
            <div
              v-if="loyalty"
              class="col-span-2 rounded-lg border border-border p-3 text-sm"
              data-testid="member-loyalty"
            >
              <p class="text-xs text-muted-foreground">B2C 等级与积分</p>
              <p class="font-semibold">
                {{ loyalty.currentTier?.tierName || loyalty.account.tierCode }} · 成长值 {{ loyalty.account.growthValue }} · 积分 {{ loyalty.account.pointsBalance }}
              </p>
            </div>
            <div v-else-if="loyaltyError" class="col-span-2 text-xs text-danger">{{ loyaltyError }}</div>
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold">订单（分页）</h3>
            <div v-if="detailOrders.length === 0" class="text-xs text-muted-foreground">暂无订单</div>
            <Table v-else>
              <TableHeader>
                <TableRow>
                  <TableHead>订单号</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>实付</TableHead>
                  <TableHead>已退款</TableHead>
                  <TableHead>净额</TableHead>
                  <TableHead>创建时间</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="o in detailOrders" :key="o.orderNo" :data-testid="`detail-order-${o.orderNo}`">
                  <TableCell class="font-mono text-xs">{{ o.orderNo }}</TableCell>
                  <TableCell>{{ o.status }}</TableCell>
                  <TableCell>{{ formatCents(o.payableAmountCents) }}</TableCell>
                  <TableCell>{{ formatCents(o.refundedAmountCents) }}</TableCell>
                  <TableCell>{{ formatCents(o.netPaidAmountCents) }}</TableCell>
                  <TableCell class="text-xs"><UtcDateTime :value="o.createdAt" /></TableCell>
                </TableRow>
              </TableBody>
            </Table>
            <Pagination
              v-if="detailOrdersTotal > detailPageSize"
              :page="detailOrdersPage"
              :total="detailOrdersTotal"
              :page-size="detailPageSize"
              @update:page="pageOrders"
            />
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold">售后（分页）</h3>
            <div v-if="detailAfterSales.length === 0" class="text-xs text-muted-foreground">暂无售后</div>
            <Table v-else>
              <TableHeader>
                <TableRow>
                  <TableHead>售后单号</TableHead>
                  <TableHead>订单号</TableHead>
                  <TableHead>类型</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>退款金额</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="a in detailAfterSales" :key="a.afterSaleNo">
                  <TableCell class="font-mono text-xs">{{ a.afterSaleNo }}</TableCell>
                  <TableCell class="font-mono text-xs">{{ a.orderNo }}</TableCell>
                  <TableCell>{{ a.afterSaleType }}</TableCell>
                  <TableCell>{{ a.status }}</TableCell>
                  <TableCell>{{ formatCents(a.refundBuyerCents) }}</TableCell>
                </TableRow>
              </TableBody>
            </Table>
            <Pagination
              v-if="detailAfterSalesTotal > detailPageSize"
              :page="detailAfterSalesPage"
              :total="detailAfterSalesTotal"
              :page-size="detailPageSize"
              @update:page="pageAfterSales"
            />
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold">优惠券</h3>
            <div v-if="detailCoupons.length === 0" class="text-xs text-muted-foreground">暂无优惠券</div>
            <div v-else class="space-y-1.5">
              <div
                v-for="c in detailCoupons"
                :key="c.couponNo"
                class="flex flex-wrap items-center justify-between rounded-lg border border-border px-3 py-2 text-xs"
              >
                <span>{{ c.templateName }} · {{ formatCents(c.discountValue) }} · 满 {{ formatCents(c.thresholdCents) }}</span>
                <span class="text-muted-foreground">{{ c.status }} · 至 {{ formatUtcDateTime(c.validTo) }}</span>
              </div>
            </div>
          </div>
        </template>
      </CardContent>
    </Card>

    <Card>
      <CardHeader>
        <CardTitle class="text-base">会员运营审计日志</CardTitle>
        <CardDescription>记录标签/分组创建、删除与批量绑定的操作人、目标与数量。</CardDescription>
      </CardHeader>
      <CardContent>
        <div v-if="auditLogs.length === 0" class="text-xs text-muted-foreground">暂无审计记录</div>
        <div v-else class="space-y-1.5" data-testid="member-audit-list">
          <div
            v-for="log in auditLogs"
            :key="log.id"
            class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
          >
            <span>
              #{{ log.id }} <code>{{ log.action }}</code> · {{ log.targetType }} {{ log.targetName || log.targetId }}
              · 新增 {{ log.addedCount }} / 移除 {{ log.removedCount }} / 跳过 {{ log.skippedCount }}
            </span>
            <span class="text-muted-foreground">操作人 #{{ log.actorId }} · <UtcDateTime :value="log.createdAt" /></span>
          </div>
        </div>
      </CardContent>
    </Card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Award, Pencil, RefreshCw } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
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
import { createB2cAdminApi, type B2cTierStatus, type B2cTierView } from '@/api/b2cApi'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const b2cApi = createB2cAdminApi()

const loading = ref(true)
const errorMessage = ref('')
const tiers = shallowRef<B2cTierView[]>([])

const canWrite = computed(() => auth.hasPermission('mall:b2c-loyalty:write'))

const editOpen = ref(false)
const editError = ref('')
const editingTier = ref<B2cTierView | null>(null)
const editForm = reactive({
  tierName: '',
  minGrowthValue: '0',
  pointsRateBps: 10000 as number | null,
  sortOrder: '1',
  status: 'ACTIVE' as B2cTierStatus,
})

function formatMultiplier(bps: number): string {
  const whole = Math.floor(bps / 10000)
  const frac = String(Math.floor((bps % 10000) / 100)).padStart(2, '0')
  return `${whole}.${frac}x`
}

async function fetchTiers() {
  loading.value = true
  errorMessage.value = ''
  try {
    const items = await b2cApi.listTiers()
    tiers.value = [...items].sort((a, b) => a.sortOrder - b.sortOrder)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载会员等级配置失败'
  } finally {
    loading.value = false
  }
}

function openEditModal(tier: B2cTierView) {
  editError.value = ''
  editingTier.value = tier
  editForm.tierName = tier.tierName
  editForm.minGrowthValue = String(tier.minGrowthValue)
  editForm.pointsRateBps = tier.pointsRateBps
  editForm.sortOrder = String(tier.sortOrder)
  editForm.status = tier.status
  editOpen.value = true
}

async function handleSaveTier() {
  if (!editingTier.value) return
  editError.value = ''
  const tierName = editForm.tierName.trim()
  const minGrowthValue = Number.parseInt(String(editForm.minGrowthValue ?? '').trim(), 10)
  const sortOrder = Number.parseInt(String(editForm.sortOrder ?? '').trim(), 10)
  if (!tierName) {
    editError.value = '等级名称不能为空'
    return
  }
  if (!Number.isFinite(minGrowthValue) || minGrowthValue < 0) {
    editError.value = '成长值门槛必须为非负整数'
    return
  }
  if (editForm.pointsRateBps === null || editForm.pointsRateBps < 0 || editForm.pointsRateBps > 100000) {
    editError.value = '积分倍率基点需在 0 ~ 100000 之间'
    return
  }
  if (!Number.isFinite(sortOrder)) {
    editError.value = '排序值必须为整数'
    return
  }

  try {
    await b2cApi.updateTier(editingTier.value.tierCode, {
      tierName,
      minGrowthValue,
      pointsRateBps: editForm.pointsRateBps,
      sortOrder,
      status: editForm.status,
    })
    toast.success(`等级「${tierName} (${editingTier.value.tierCode})」保存成功`)
    editOpen.value = false
    await fetchTiers()
  } catch (error) {
    if (error instanceof ApiError) {
      editError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    editError.value = error instanceof Error ? error.message : '更新等级配置失败'
  }
}

onMounted(() => {
  void fetchTiers()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">B2C 会员等级配置</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          配置自营体系会员等级（BRONZE / SILVER / GOLD / PLATINUM）成长值门槛与积分回馈倍率。
        </p>
      </div>

      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchTiers">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新等级
      </Button>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchTiers" />

    <template v-else>
      <div v-if="loading" class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Skeleton v-for="i in 4" :key="i" class="h-32 w-full rounded-xl" />
      </div>

      <div v-else-if="tiers.length > 0" class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Card v-for="tier in tiers" :key="tier.id" :data-testid="`tier-card-${tier.tierCode}`">
          <CardContent class="p-5">
            <div class="flex items-center justify-between gap-2">
              <Badge variant="outline" class="font-mono">{{ tier.tierCode }}</Badge>
              <StatusBadge :status="tier.status" />
            </div>
            <p class="mt-3 text-lg font-semibold text-foreground">{{ tier.tierName }}</p>
            <div class="mt-2 flex items-baseline justify-between text-xs text-muted-foreground">
              <span>成长值门槛</span>
              <span class="font-semibold tabular-nums text-foreground">{{ tier.minGrowthValue }}</span>
            </div>
            <div class="mt-1 flex items-baseline justify-between text-xs text-muted-foreground">
              <span>积分倍率</span>
              <span class="font-semibold tabular-nums text-primary">
                {{ formatMultiplier(tier.pointsRateBps) }} ({{ tier.pointsRateBps }} bps)
              </span>
            </div>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>等级规则明细</CardTitle>
          <CardDescription>10000 bps = 1.00x 标准积分倍率</CardDescription>
        </CardHeader>

        <CardContent class="p-0">
          <div v-if="!loading && tiers.length === 0" class="p-5">
            <EmptyState title="暂无会员等级配置" description="请检查 mall-b2c 模块初始化种子数据。">
              <template #icon>
                <Award class="size-5" />
              </template>
            </EmptyState>
          </div>

          <div v-else class="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>等级编码</TableHead>
                  <TableHead>等级名称</TableHead>
                  <TableHead class="text-right">最低成长值</TableHead>
                  <TableHead class="text-right">积分倍率</TableHead>
                  <TableHead class="text-right">排序</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>更新时间</TableHead>
                  <TableHead v-if="canWrite" class="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="tier in tiers" :key="tier.id" :data-testid="`tier-row-${tier.tierCode}`">
                  <TableCell class="font-mono text-xs font-semibold">{{ tier.tierCode }}</TableCell>
                  <TableCell class="font-medium text-foreground">{{ tier.tierName }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ tier.minGrowthValue }}</TableCell>
                  <TableCell class="text-right tabular-nums">
                    <span class="font-medium text-foreground">{{ formatMultiplier(tier.pointsRateBps) }}</span>
                    <span class="ml-1 text-xs text-muted-foreground">({{ tier.pointsRateBps }} bps)</span>
                  </TableCell>
                  <TableCell class="text-right tabular-nums">{{ tier.sortOrder }}</TableCell>
                  <TableCell>
                    <StatusBadge :status="tier.status" />
                  </TableCell>
                  <TableCell>
                    <UtcDateTime :value="tier.updatedAt" />
                  </TableCell>
                  <TableCell v-if="canWrite" class="text-right">
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      :data-testid="`edit-tier-${tier.tierCode}`"
                      @click="openEditModal(tier)"
                    >
                      <Pencil class="size-3.5" />
                      编辑配置
                    </Button>
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
        </CardContent>
      </Card>
    </template>

    <!-- Edit Tier Dialog -->
    <Dialog v-model:open="editOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">
            编辑会员等级 · {{ editingTier?.tierCode }}
          </DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            调整该等级的成长值门槛、积分倍率基点与状态。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">等级名称 *</label>
            <Input v-model="editForm.tierName" data-testid="tier-name-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">成长值门槛 (minGrowthValue) *</label>
            <Input v-model="editForm.minGrowthValue" type="number" min="0" data-testid="tier-growth-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">积分倍率基点 (pointsRateBps, 10000 = 1.00x) *</label>
            <BpsInput
              v-model="editForm.pointsRateBps"
              :min="0"
              :max="100000"
              :show-multiplier="true"
              data-testid="tier-bps-input"
            />
          </div>
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">排序值</label>
              <Input v-model="editForm.sortOrder" type="number" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">状态</label>
              <Select
                v-model="editForm.status"
                :options="[
                  { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
                  { label: '已停用 (DISABLED)', value: 'DISABLED' },
                ]"
              />
            </div>
          </div>

          <p
            v-if="editError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ editError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="editOpen = false">取消</Button>
          <IdempotentButton data-testid="tier-save-submit" :action="handleSaveTier">
            保存等级
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

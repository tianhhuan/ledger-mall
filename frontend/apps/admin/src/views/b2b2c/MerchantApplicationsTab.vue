<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
import { CheckCircle2, Store, XCircle } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  BpsInput,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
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
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type ApplicationStatus,
  type ApplicationView,
} from '@/api/b2b2cApi'

defineProps<{
  canAudit: boolean
}>()

const emit = defineEmits<{
  approved: []
}>()

const b2b2cApi = createB2b2cAdminApi()
const pageSize = 20

const appsLoading = ref(true)
const appsError = ref('')
const apps = shallowRef<ApplicationView[]>([])
const appsTotal = ref(0)
const appsPage = ref(1)
const appsStatus = ref<'' | ApplicationStatus>('')

const appDrawerOpen = ref(false)
const selectedApp = shallowRef<ApplicationView | null>(null)
const approveCommissionBps = ref<number | null>(500)
const approveRemark = ref('')
const appActionError = ref('')
const rejectAppOpen = ref(false)

function formatBpsPercent(bps: number | null | undefined): string {
  if (bps === null || bps === undefined) return '—'
  const whole = Math.floor(bps / 100)
  const frac = String(bps % 100).padStart(2, '0')
  return `${bps} bps (${whole}.${frac}%)`
}

async function fetchApplications() {
  appsLoading.value = true
  appsError.value = ''
  try {
    const res = await b2b2cApi.listApplications({
      page: appsPage.value,
      pageSize,
      status: appsStatus.value || undefined,
    })
    apps.value = res.items
    appsTotal.value = res.total
  } catch (error) {
    appsError.value = error instanceof Error ? error.message : '加载入驻申请列表失败'
  } finally {
    appsLoading.value = false
  }
}

function openAppDrawer(app: ApplicationView) {
  selectedApp.value = app
  approveCommissionBps.value = app.requestedCommissionBps ?? 500
  approveRemark.value = ''
  appActionError.value = ''
  appDrawerOpen.value = true
}

async function handleApproveApp() {
  if (!selectedApp.value) return
  appActionError.value = ''
  if (approveCommissionBps.value === null || approveCommissionBps.value < 0 || approveCommissionBps.value > 5000) {
    appActionError.value = '请核定合法的默认抽佣基点（0 ~ 5000）'
    return
  }
  try {
    const updated = await b2b2cApi.reviewApplication(selectedApp.value.applicationNo, {
      decision: 'APPROVE',
      overrideCommissionBps: approveCommissionBps.value,
      reviewRemark: approveRemark.value.trim() || null,
    })
    selectedApp.value = updated
    toast.success(`入驻申请 ${updated.applicationNo} 已通过并完成建档`)
    await fetchApplications()
    emit('approved')
  } catch (error) {
    if (error instanceof ApiError) {
      appActionError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    appActionError.value = error instanceof Error ? error.message : '审核通过失败'
  }
}

async function handleRejectApp(reason: string) {
  if (!selectedApp.value) return
  const updated = await b2b2cApi.reviewApplication(selectedApp.value.applicationNo, {
    decision: 'REJECT',
    reviewRemark: reason,
  })
  selectedApp.value = updated
  toast.success(`入驻申请 ${updated.applicationNo} 已驳回`)
  await fetchApplications()
}

onMounted(() => {
  void fetchApplications()
})

defineExpose({
  refresh: fetchApplications,
  loading: appsLoading,
})
</script>

<template>
  <div class="space-y-4">
    <Card>
      <CardContent class="flex flex-wrap items-center gap-3 p-4">
        <Select
          v-model="appsStatus"
          class="w-56"
          :options="[
            { label: '全部申请状态', value: '' },
            { label: '待审核 (SUBMITTED)', value: 'SUBMITTED' },
            { label: '已通过 (APPROVED)', value: 'APPROVED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
          ]"
          @change="() => { appsPage = 1; fetchApplications() }"
        />
      </CardContent>
    </Card>

    <ErrorState v-if="appsError && !appsLoading" :message="appsError" @retry="fetchApplications" />

    <Card v-else>
      <CardHeader>
        <CardTitle>入驻申请列表</CardTitle>
        <CardDescription>共 {{ appsTotal }} 条入驻申请（银行账号严格脱敏展示）</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="appsLoading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="apps.length === 0" class="p-5">
          <EmptyState title="暂无入驻申请" description="公开入驻申请提交后将出现在此队列中。">
            <template #icon>
              <Store class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>申请单号 / 编码</TableHead>
                <TableHead>商户名称</TableHead>
                <TableHead>脱敏结算卡号</TableHead>
                <TableHead>申请费率</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>提交时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="app in apps" :key="app.id">
                <TableCell>
                  <p class="font-mono text-xs font-medium text-foreground">{{ app.applicationNo }}</p>
                  <p class="font-mono text-[11px] text-muted-foreground">{{ app.merchantCode }}</p>
                </TableCell>
                <TableCell class="font-medium text-foreground">{{ app.merchantName }}</TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground" data-testid="masked-bank-cell">
                  {{ app.settlementBankAccountMasked }}
                </TableCell>
                <TableCell class="text-xs tabular-nums">{{ formatBpsPercent(app.requestedCommissionBps) }}</TableCell>
                <TableCell>
                  <StatusBadge :status="app.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="app.createdAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    class="h-8 px-2.5 text-xs"
                    :data-testid="`inspect-app-${app.applicationNo}`"
                    @click="openAppDrawer(app)"
                  >
                    详情与审核
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <Pagination
          v-model:page="appsPage"
          :page-size="pageSize"
          :total="appsTotal"
          :disabled="appsLoading"
          @change="fetchApplications"
        />
      </CardContent>
    </Card>

    <!-- Application Detail & Review Drawer -->
    <Drawer v-model:open="appDrawerOpen">
      <DrawerContent size="lg">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            入驻申请详情 · {{ selectedApp?.applicationNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            资质核验与默认抽佣核定（银行账户仅展示脱敏密文掩码）
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody v-if="selectedApp" class="space-y-5">
          <div class="flex items-center justify-between rounded-xl border border-border bg-muted/40 p-3.5">
            <div>
              <p class="text-sm font-semibold text-foreground">{{ selectedApp.merchantName }}</p>
              <p class="font-mono text-xs text-muted-foreground">{{ selectedApp.merchantCode }}</p>
            </div>
            <StatusBadge :status="selectedApp.status" />
          </div>

          <div class="grid gap-3 rounded-xl border border-border p-4 text-xs sm:grid-cols-2">
            <div>
              <span class="text-muted-foreground">营业执照号</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">{{ selectedApp.businessLicenseNo }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">主账号用户名</span>
              <p class="mt-0.5 font-mono font-medium text-foreground">{{ selectedApp.ownerUsername }}</p>
            </div>
            <div>
              <span class="text-muted-foreground">联系人 / 电话</span>
              <p class="mt-0.5 font-medium text-foreground">
                {{ selectedApp.contactName }} ({{ selectedApp.contactMobile }})
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">申请抽佣费率</span>
              <p class="mt-0.5 font-medium tabular-nums text-foreground">
                {{ formatBpsPercent(selectedApp.requestedCommissionBps) }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">开户行 / 户名</span>
              <p class="mt-0.5 font-medium text-foreground">
                {{ selectedApp.settlementBankName }} · {{ selectedApp.settlementBankAccountHolder }}
              </p>
            </div>
            <div>
              <span class="text-muted-foreground">脱敏结算卡号</span>
              <p class="mt-0.5 font-mono font-semibold text-foreground" data-testid="drawer-masked-bank">
                {{ selectedApp.settlementBankAccountMasked }}
              </p>
            </div>
          </div>

          <div v-if="selectedApp.reviewRemark" class="rounded-xl border border-border bg-muted/30 p-3 text-xs">
            <span class="font-medium text-foreground">审核备注：</span>
            <span class="text-muted-foreground">{{ selectedApp.reviewRemark }}</span>
          </div>

          <!-- Audit Actions -->
          <div
            v-if="selectedApp.status === 'SUBMITTED' && canAudit"
            class="space-y-4 rounded-xl border border-border bg-card p-4"
          >
            <p class="text-xs font-semibold text-foreground">入驻审核操作</p>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">核定默认抽佣费率 (bps, 默认 500)</label>
              <BpsInput v-model="approveCommissionBps" :min="0" :max="5000" data-testid="approve-commission-input" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">审核意见（通过时可选）</label>
              <Textarea v-model="approveRemark" placeholder="资质核验通过，按核定费率建档" />
            </div>

            <p
              v-if="appActionError"
              role="alert"
              class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
            >
              {{ appActionError }}
            </p>

            <div class="flex flex-wrap items-center justify-end gap-2">
              <Button
                type="button"
                variant="destructive"
                size="sm"
                data-testid="reject-app-btn"
                @click="rejectAppOpen = true"
              >
                <XCircle class="size-3.5" />
                驳回并填原因
              </Button>
              <IdempotentButton
                size="sm"
                data-testid="approve-app-btn"
                :action="handleApproveApp"
              >
                <CheckCircle2 class="size-3.5" />
                审核通过并建档
              </IdempotentButton>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <ConfirmDialog
      v-model:open="rejectAppOpen"
      title="驳回商户入驻申请"
      description="驳回后申请人可重新修改资料再次提交，请填写明确的驳回原因。"
      tone="danger"
      :show-reason="true"
      :reason-required="true"
      reason-label="驳回原因"
      confirm-text="确认驳回"
      :on-confirm="handleRejectApp"
    />
  </div>
</template>

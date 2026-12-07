<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Eye, ShieldAlert } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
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
  MoneyInput,
  MoneyText,
  Select,
  StatusBadge,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  AfterSaleType,
  AfterSaleView,
  OrderDetailView,
  OrderItemView,
} from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'
import OrderAfterSaleDetailDrawer from './OrderAfterSaleDetailDrawer.vue'

const props = defineProps<{
  orderNo: string
  order: OrderDetailView['order']
  items: OrderItemView[]
  afterSales: AfterSaleView[]
  applyOpen: boolean
}>()

const emit = defineEmits<{
  'update:applyOpen': [open: boolean]
  refresh: []
}>()

const api = getStorefrontApi()

const applyError = ref('')
const applyIdemKey = ref(createIdempotencyKey('as'))
const shippingValid = ref(true)
const applyForm = reactive({
  afterSaleType: 'REFUND_ONLY' as AfterSaleType,
  reasonCode: 'QUALITY_ISSUE',
  description: '',
  refundShippingCents: 0 as number | null,
  selectedQuantities: {} as Record<string, number>,
})

const cancelAsTarget = ref<string>('')
const cancelAsOpen = ref(false)

const returnDialogOpen = ref(false)
const returnTargetAsNo = ref('')
const returnError = ref('')
const returnForm = reactive({
  returnCarrierCode: 'SF',
  returnTrackingNo: '',
})

const escalateDialogOpen = ref(false)
const escalateTargetAsNo = ref('')
const escalateReason = ref('')
const escalateError = ref('')

const asDetailOpen = ref(false)
const asDetailTargetNo = ref('')

const refundableShippingCents = computed(() =>
  Math.max(0, props.order.shippingAmountCents - props.order.shippingRefundedCents),
)

function canCancelAfterSale(status: AfterSaleView['status']): boolean {
  return status === 'MERCHANT_REVIEWING' || status === 'PLATFORM_REVIEWING' || status === 'WAIT_BUYER_RETURN'
}

watch(
  () => props.applyOpen,
  (open) => {
    if (!open) return
    applyError.value = ''
    applyIdemKey.value = createIdempotencyKey('as')
    applyForm.afterSaleType = 'REFUND_ONLY'
    applyForm.reasonCode = 'QUALITY_ISSUE'
    applyForm.description = ''
    applyForm.refundShippingCents = 0
    const qtyMap: Record<string, number> = {}
    for (const item of props.items) {
      const remaining = Math.max(0, item.quantity - item.refundedQty)
      if (remaining > 0) {
        qtyMap[item.id] = remaining
      }
    }
    applyForm.selectedQuantities = qtyMap
  },
)

watch(
  () => props.orderNo,
  () => {
    cancelAsOpen.value = false
    returnDialogOpen.value = false
    escalateDialogOpen.value = false
    asDetailOpen.value = false
  },
)

function openAfterSaleDetail(afterSaleNo: string) {
  asDetailTargetNo.value = afterSaleNo
  asDetailOpen.value = true
}

async function handleApplyAfterSale() {
  applyError.value = ''
  if (!shippingValid.value) {
    applyError.value = '请输入合法的退运费金额'
    return
  }
  const items = Object.entries(applyForm.selectedQuantities)
    .filter(([, qty]) => Number.isSafeInteger(qty) && qty > 0)
    .map(([orderItemId, quantity]) => ({ orderItemId, quantity }))

  if (items.length === 0) {
    applyError.value = '请至少选择一件申请售后的商品及数量'
    return
  }

  try {
    const created = await api.applyAfterSale({
      idempotencyKey: applyIdemKey.value,
      orderNo: props.orderNo,
      afterSaleType: applyForm.afterSaleType,
      reasonCode: applyForm.reasonCode,
      description: applyForm.description.trim() || null,
      refundShippingCents: applyForm.refundShippingCents ?? 0,
      items,
    })
    toast.success(`售后单 ${created.afterSale.afterSaleNo} 已提交`)
    emit('update:applyOpen', false)
    emit('refresh')
  } catch (error) {
    if (error instanceof ApiError) {
      applyError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    applyError.value = error instanceof Error ? error.message : '提交售后申请失败'
  }
}

function promptCancelAfterSale(afterSaleNo: string) {
  cancelAsTarget.value = afterSaleNo
  cancelAsOpen.value = true
}

async function handleCancelAfterSale() {
  await api.cancelAfterSale(cancelAsTarget.value)
  toast.success(`售后单 ${cancelAsTarget.value} 已撤回`)
  emit('refresh')
}

function openReturnDialog(afterSaleNo: string) {
  returnTargetAsNo.value = afterSaleNo
  returnError.value = ''
  returnForm.returnCarrierCode = 'SF'
  returnForm.returnTrackingNo = ''
  returnDialogOpen.value = true
}

async function handleSubmitReturnShipment() {
  returnError.value = ''
  if (!returnForm.returnCarrierCode.trim() || !returnForm.returnTrackingNo.trim()) {
    returnError.value = '请填写退货承运商编码与退货运单号'
    return
  }
  try {
    await api.submitReturnShipment(returnTargetAsNo.value, {
      returnCarrierCode: returnForm.returnCarrierCode.trim(),
      returnTrackingNo: returnForm.returnTrackingNo.trim(),
    })
    toast.success('退货物流信息已提交')
    returnDialogOpen.value = false
    emit('refresh')
  } catch (error) {
    returnError.value = error instanceof Error ? error.message : '提交退货物流失败'
  }
}

function openEscalateDialog(afterSaleNo: string) {
  escalateTargetAsNo.value = afterSaleNo
  escalateReason.value = ''
  escalateError.value = ''
  escalateDialogOpen.value = true
}

async function handleEscalate() {
  escalateError.value = ''
  try {
    await api.escalateAfterSale(escalateTargetAsNo.value, {
      reason: escalateReason.value.trim() || null,
    })
    toast.success('已申请平台仲裁')
    escalateDialogOpen.value = false
    emit('refresh')
  } catch (error) {
    escalateError.value = error instanceof Error ? error.message : '申请平台仲裁失败'
  }
}
</script>

<template>
  <div>
    <!-- After-Sales Records -->
    <Card class="rounded-2xl border border-border shadow-panel" data-testid="after-sales-section">
      <CardHeader>
        <CardTitle class="flex items-center gap-2 text-base">
          <ShieldAlert class="size-4 text-primary" />
          <span>售后服务进度 ({{ afterSales.length }})</span>
        </CardTitle>
        <CardDescription>展示该订单发起的退款/退货售后单流转状态与买家操作。</CardDescription>
      </CardHeader>
      <CardContent>
        <EmptyState
          v-if="afterSales.length === 0"
          title="暂无售后申请"
          description="如需退款或退货，可点击页面顶部「申请售后」。"
        />
        <div v-else class="space-y-3">
          <div
            v-for="as in afterSales"
            :key="as.afterSaleNo"
            :data-testid="`after-sale-card-${as.afterSaleNo}`"
            class="flex flex-col gap-3 rounded-xl border border-border bg-card p-4 sm:flex-row sm:items-center sm:justify-between"
          >
            <div class="space-y-1.5">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-mono text-xs font-semibold text-foreground">{{ as.afterSaleNo }}</span>
                <StatusBadge :status="as.status" :data-testid="`after-sale-status-${as.afterSaleNo}`" />
                <Badge variant="outline">
                  {{ as.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}
                </Badge>
              </div>
              <div class="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
                <span>原因：{{ as.reasonCode }}</span>
                <span>申请退款：<MoneyText :cents="as.refundBuyerCents" class="font-semibold text-foreground" /></span>
                <UtcDateTime :value="as.createdAt" />
              </div>
              <p v-if="as.description" class="text-xs text-muted-foreground">{{ as.description }}</p>
            </div>

            <div class="flex flex-wrap items-center gap-2">
              <Button
                type="button"
                size="sm"
                variant="outline"
                :data-testid="`inspect-after-sale-${as.afterSaleNo}`"
                @click="openAfterSaleDetail(as.afterSaleNo)"
              >
                <Eye class="size-3.5" />
                进度与明细
              </Button>
              <Button
                v-if="as.status === 'WAIT_BUYER_RETURN'"
                type="button"
                size="sm"
                @click="openReturnDialog(as.afterSaleNo)"
              >
                填写退货物流
              </Button>
              <Button
                v-if="as.status === 'MERCHANT_REJECTED'"
                type="button"
                size="sm"
                variant="outline"
                @click="openEscalateDialog(as.afterSaleNo)"
              >
                申请平台仲裁
              </Button>
              <Button
                v-if="canCancelAfterSale(as.status)"
                type="button"
                size="sm"
                variant="ghost"
                :data-testid="`cancel-after-sale-${as.afterSaleNo}`"
                @click="promptCancelAfterSale(as.afterSaleNo)"
              >
                撤回申请
              </Button>
            </div>
          </div>
        </div>
      </CardContent>
    </Card>

    <!-- Cancel After-Sale Dialog -->
    <ConfirmDialog
      v-model:open="cancelAsOpen"
      title="撤回售后申请？"
      description="撤回后该售后单将变更为 CANCELLED，若仍需售后可重新申请。"
      tone="warning"
      confirm-text="确认撤回"
      :on-confirm="handleCancelAfterSale"
    />

    <!-- Apply After-Sale Modal -->
    <Dialog :open="applyOpen" @update:open="emit('update:applyOpen', $event)">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>申请售后服务</DialogTitle>
          <DialogDescription>
            选择需要售后的商品数量与退款类型，系统将按口径 B 精确计算可退金额。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="block text-xs font-medium text-foreground">售后类型</label>
              <Select v-model="applyForm.afterSaleType" data-testid="after-sale-type">
                <option value="REFUND_ONLY">REFUND_ONLY · 仅退款</option>
                <option value="RETURN_REFUND">RETURN_REFUND · 退货退款</option>
              </Select>
            </div>
            <div class="space-y-1.5">
              <label class="block text-xs font-medium text-foreground">原因编码</label>
              <Select v-model="applyForm.reasonCode" data-testid="after-sale-reason">
                <option value="QUALITY_ISSUE">质量问题</option>
                <option value="NOT_AS_DESCRIBED">与描述不符</option>
                <option value="DAMAGED_IN_TRANSIT">物流破损</option>
                <option value="DONT_WANT">不想要了</option>
                <option value="OTHER">其他原因</option>
              </Select>
            </div>
          </div>

          <div class="space-y-2">
            <label class="block text-xs font-medium text-foreground">选择售后商品及数量</label>
            <div
              v-for="item in items"
              :key="item.id"
              class="flex items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-3 text-xs"
            >
              <div class="min-w-0">
                <div class="truncate font-medium text-foreground">{{ item.spuTitle }}</div>
                <div class="text-muted-foreground">
                  {{ item.skuName }} · 可退 {{ Math.max(0, item.quantity - item.refundedQty) }} 件
                </div>
              </div>
              <Input
                v-model.number="applyForm.selectedQuantities[item.id]"
                type="number"
                :min="0"
                :max="Math.max(0, item.quantity - item.refundedQty)"
                class="h-8 w-20 text-right tabular-nums"
              />
            </div>
          </div>

          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">
              申请退回运费（可退上限 <MoneyText :cents="refundableShippingCents" />）
            </label>
            <MoneyInput
              v-model="applyForm.refundShippingCents"
              :min-cents="0"
              :max-cents="refundableShippingCents"
              placeholder="0.00"
              data-testid="after-sale-shipping-input"
              @update:valid="shippingValid = $event"
            />
          </div>

          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">补充说明</label>
            <Textarea
              v-model="applyForm.description"
              placeholder="请描述具体售后原因（选填）"
              data-testid="after-sale-desc"
            />
          </div>

          <p
            v-if="applyError"
            role="alert"
            data-testid="after-sale-apply-error"
            class="rounded-xl border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ applyError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="emit('update:applyOpen', false)">取消</Button>
          <IdempotentButton data-testid="after-sale-submit-btn" :action="handleApplyAfterSale">
            提交售后申请
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Return Shipment Modal -->
    <Dialog v-model:open="returnDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>填写退货物流</DialogTitle>
          <DialogDescription>售后单 {{ returnTargetAsNo }}</DialogDescription>
        </DialogHeader>
        <div class="space-y-3">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">承运商编码</label>
            <Input v-model="returnForm.returnCarrierCode" placeholder="SF / YTO / ZTO" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">退货运单号</label>
            <Input v-model="returnForm.returnTrackingNo" placeholder="输入寄回物流单号" />
          </div>
          <p v-if="returnError" role="alert" class="text-xs text-danger">{{ returnError }}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="returnDialogOpen = false">取消</Button>
          <IdempotentButton :action="handleSubmitReturnShipment">提交退货单号</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Escalate Arbitration Modal -->
    <Dialog v-model:open="escalateDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>申请平台介入仲裁</DialogTitle>
          <DialogDescription>售后单 {{ escalateTargetAsNo }}</DialogDescription>
        </DialogHeader>
        <div class="space-y-3">
          <Textarea v-model="escalateReason" placeholder="请说明申诉理由" />
          <p v-if="escalateError" role="alert" class="text-xs text-danger">{{ escalateError }}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="escalateDialogOpen = false">取消</Button>
          <IdempotentButton :action="handleEscalate">提交仲裁申请</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <OrderAfterSaleDetailDrawer v-model:open="asDetailOpen" :after-sale-no="asDetailTargetNo" />
  </div>
</template>

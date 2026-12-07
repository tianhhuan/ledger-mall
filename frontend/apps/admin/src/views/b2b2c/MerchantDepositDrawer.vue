<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  IdempotentButton,
  MoneyInput,
  MoneyText,
  StatusBadge,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type DepositChangeType,
  type MerchantDepositSummaryView,
  type MerchantView,
} from '@/api/b2b2cApi'

const props = defineProps<{
  merchant: MerchantView
  canWrite: boolean
  initialDeposit: MerchantDepositSummaryView | null
}>()

const emit = defineEmits<{
  updated: [merchant: MerchantView]
}>()

const b2b2cApi = createB2b2cAdminApi()

const merchantDeposit = shallowRef<MerchantDepositSummaryView | null>(null)
const depositOpen = ref(false)
const depositAction = ref<DepositChangeType>('PAY')
const depositAmountCents = ref<number | null>(null)
const depositAmountValid = ref(true)
const depositRemark = ref('')
const depositIdempotencyKey = ref(createIdempotencyKey('dep'))
const depositError = ref('')

watch(
  () => props.initialDeposit,
  (dep) => {
    merchantDeposit.value = dep
    depositError.value = ''
  },
  { immediate: true },
)

function openDepositModal(action: DepositChangeType) {
  depositAction.value = action
  depositAmountCents.value = null
  depositRemark.value = ''
  depositIdempotencyKey.value = createIdempotencyKey('dep')
  depositError.value = ''
  depositOpen.value = true
}

async function handleOperateDeposit() {
  depositError.value = ''
  if (!depositAmountValid.value || depositAmountCents.value === null || depositAmountCents.value <= 0) {
    depositError.value = '请输入有效的保证金金额（大于 0）'
    return
  }
  try {
    const res = await b2b2cApi.operateMerchantDeposit(props.merchant.merchantId, {
      idempotencyKey: depositIdempotencyKey.value,
      action: depositAction.value,
      amountCents: depositAmountCents.value,
      remark: depositRemark.value.trim() || null,
    })
    toast.success(
      res.idempotentReplay
        ? `保证金操作幂等重放（余额 ${(res.depositBalanceAfterCents / 100).toFixed(2)} 元）`
        : `保证金${depositAction.value === 'PAY' ? '缴纳' : depositAction.value === 'REFUND' ? '退还' : '扣罚'}成功`,
    )
    depositOpen.value = false
    const [fresh, dep] = await Promise.all([
      b2b2cApi.getMerchant(props.merchant.merchantId),
      b2b2cApi.getMerchantDeposit(props.merchant.merchantId, { page: 1, pageSize: 10 }),
    ])
    merchantDeposit.value = dep
    emit('updated', fresh)
  } catch (error) {
    if (error instanceof ApiError) {
      depositError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    depositError.value = error instanceof Error ? error.message : '操作保证金失败'
  }
}
</script>

<template>
  <div v-if="merchantDeposit" data-testid="merchant-deposit-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div>
        <p class="text-xs font-semibold text-foreground">商户保证金（MERCHANT_DEPOSIT）</p>
        <p class="mt-0.5 text-[11px] text-muted-foreground">
          独立负债科目复式记账闭环，支持缴纳、退还与违约扣罚。
        </p>
      </div>
      <div v-if="canWrite" class="flex flex-wrap items-center gap-1.5">
        <Button type="button" size="sm" variant="outline" data-testid="deposit-pay-btn" @click="openDepositModal('PAY')">
          缴纳
        </Button>
        <Button
          type="button"
          size="sm"
          variant="outline"
          :disabled="merchantDeposit.depositBalanceCents <= 0"
          data-testid="deposit-refund-btn"
          @click="openDepositModal('REFUND')"
        >
          退还
        </Button>
        <Button
          type="button"
          size="sm"
          variant="destructive"
          :disabled="merchantDeposit.depositBalanceCents <= 0"
          data-testid="deposit-forfeit-btn"
          @click="openDepositModal('FORFEIT')"
        >
          扣罚
        </Button>
      </div>
    </div>
    <div class="flex items-center justify-between rounded-lg border border-border bg-muted/30 px-3.5 py-2.5 text-xs">
      <span class="text-muted-foreground">当前保证金余额</span>
      <span class="text-base font-semibold" data-testid="admin-merchant-deposit-balance">
        <MoneyText :cents="merchantDeposit.depositBalanceCents" tone="positive" />
      </span>
    </div>
    <div v-if="(merchantDeposit.logs?.items?.length ?? 0) > 0" class="space-y-1.5">
      <div
        v-for="log in merchantDeposit.logs.items"
        :key="log.id"
        class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
      >
        <div class="flex items-center gap-2">
          <StatusBadge :status="log.changeType" />
          <span class="text-muted-foreground">{{ log.remark || log.idempotencyKey }}</span>
        </div>
        <div class="flex items-center gap-3">
          <MoneyText :cents="log.deltaCents" show-plus tone="auto" />
          <span class="text-muted-foreground">余额 <MoneyText :cents="log.balanceAfterCents" /></span>
          <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
        </div>
      </div>
    </div>

    <!-- Deposit Operation Modal -->
    <Dialog v-model:open="depositOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>
            {{ depositAction === 'PAY' ? '缴纳商户保证金' : depositAction === 'REFUND' ? '退还商户保证金' : '扣罚商户保证金' }}
          </DialogTitle>
          <DialogDescription>
            执行复式记账操作（MERCHANT_DEPOSIT），相同幂等键可安全重试。
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-4 py-1">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">金额（元）</label>
            <MoneyInput
              v-model="depositAmountCents"
              :min-cents="1"
              data-testid="deposit-amount-input"
              @update:valid="depositAmountValid = $event"
            />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">备注（可选）</label>
            <Textarea v-model="depositRemark" placeholder="输入保证金业务说明" data-testid="deposit-remark-input" />
          </div>
          <p v-if="depositError" role="alert" class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger">
            {{ depositError }}
          </p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="depositOpen = false">取消</Button>
          <IdempotentButton data-testid="deposit-submit-btn" :action="handleOperateDeposit">
            确认提交
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

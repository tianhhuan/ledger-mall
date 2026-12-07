<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { KeyRound, ShieldAlert } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  IdempotentButton,
  Input,
  MoneyInput,
  MoneyText,
  StatusBadge,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import {
  createB2b2cAdminApi,
  type MerchantDebtSummaryView,
  type MerchantView,
} from '@/api/b2b2cApi'

const props = defineProps<{
  merchant: MerchantView
  canWrite: boolean
  canReadSettlement: boolean
  canPayout: boolean
  initialDebt: MerchantDebtSummaryView | null
}>()

const emit = defineEmits<{
  updated: [merchant: MerchantView]
}>()

const b2b2cApi = createB2b2cAdminApi()

const commissionBpsInput = ref<number | null>(500)
const minWithdrawCentsInput = ref<number | null>(10000)
const merchantActionError = ref('')

const auditExemptInput = ref(false)
const settlementDelayInput = ref('')
const governanceError = ref('')

const merchantDebt = shallowRef<MerchantDebtSummaryView | null>(null)
const repayOpen = ref(false)
const repayAmountCents = ref<number | null>(null)
const repayAmountValid = ref(true)
const repayRemark = ref('')
const repayIdempotencyKey = ref(createIdempotencyKey('repay'))
const repayError = ref('')
const repayReplayNotice = ref('')

watch(
  () => [props.merchant, props.initialDebt] as const,
  ([fresh, debt]) => {
    commissionBpsInput.value = fresh.defaultCommissionBps ?? 500
    minWithdrawCentsInput.value = fresh.minWithdrawCents ?? 10000
    auditExemptInput.value = Boolean(fresh.productAuditExempt)
    settlementDelayInput.value =
      fresh.settlementDelayDays !== null && fresh.settlementDelayDays !== undefined
        ? String(fresh.settlementDelayDays)
        : ''
    merchantDebt.value = debt
    merchantActionError.value = ''
    governanceError.value = ''
  },
  { immediate: true },
)

function openRepayModal() {
  repayAmountCents.value = merchantDebt.value?.debtBalanceCents || null
  repayRemark.value = ''
  repayIdempotencyKey.value = createIdempotencyKey('repay')
  repayError.value = ''
  repayReplayNotice.value = ''
  repayOpen.value = true
}

function refreshRepayIdempotencyKey() {
  repayIdempotencyKey.value = createIdempotencyKey('repay')
  repayReplayNotice.value = ''
}

async function handleRepayDebt() {
  repayError.value = ''
  repayReplayNotice.value = ''
  if (!repayAmountValid.value || repayAmountCents.value === null || repayAmountCents.value <= 0) {
    repayError.value = '请输入有效的还款金额（大于 0）'
    return
  }
  try {
    const res = await b2b2cApi.repayMerchantDebt(props.merchant.merchantId, {
      idempotencyKey: repayIdempotencyKey.value,
      amountCents: repayAmountCents.value,
      remark: repayRemark.value.trim() || null,
    })
    if (res.idempotentReplay) {
      repayReplayNotice.value = `幂等重放命中：还款流水 ${res.log.refNo}`
      toast.info(repayReplayNotice.value)
    } else {
      toast.success(`线下还款登记成功，剩余欠款 ${(res.debtBalanceCents / 100).toFixed(2)} 元`)
      repayOpen.value = false
    }
    const [fresh, debtSummary] = await Promise.all([
      b2b2cApi.getMerchant(props.merchant.merchantId),
      b2b2cApi.getMerchantDebt(props.merchant.merchantId, { page: 1, pageSize: 10 }),
    ])
    merchantDebt.value = debtSummary
    emit('updated', fresh)
  } catch (error) {
    if (error instanceof ApiError) {
      repayError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    repayError.value = error instanceof Error ? error.message : '登记线下还款失败'
  }
}

async function handleUpdateCommission() {
  merchantActionError.value = ''
  if (commissionBpsInput.value === null || commissionBpsInput.value < 0 || commissionBpsInput.value > 5000) {
    merchantActionError.value = '默认抽佣费率需在 0 ~ 5000 bps 之间'
    return
  }
  if (minWithdrawCentsInput.value === null || minWithdrawCentsInput.value < 1) {
    merchantActionError.value = '最低提现门槛必须大于 0'
    return
  }
  try {
    const updated = await b2b2cApi.updateMerchantCommission(props.merchant.merchantId, {
      defaultCommissionBps: commissionBpsInput.value,
      minWithdrawCents: minWithdrawCentsInput.value,
      version: props.merchant.profileVersion ?? props.merchant.version,
    })
    toast.success('商户默认抽佣配置已更新')
    emit('updated', updated)
  } catch (error) {
    if (error instanceof ApiError) {
      merchantActionError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    merchantActionError.value = error instanceof Error ? error.message : '更新抽佣配置失败'
  }
}

async function handleUpdateGovernance() {
  governanceError.value = ''
  const rawDelay = settlementDelayInput.value.trim()
  let parsedDelay: number | null = null
  if (rawDelay !== '') {
    const n = Number.parseInt(rawDelay, 10)
    if (!Number.isFinite(n) || n < 0 || n > 90) {
      governanceError.value = 'T+N 结算延迟天数需在 0 ~ 90 之间（留空则使用平台默认）'
      return
    }
    parsedDelay = n
  }
  try {
    const updated = await b2b2cApi.updateMerchantGovernance(props.merchant.merchantId, {
      productAuditExempt: auditExemptInput.value,
      settlementDelayDays: parsedDelay,
      version: props.merchant.profileVersion ?? props.merchant.version,
    })
    toast.success('商户治理配置已更新')
    emit('updated', updated)
  } catch (error) {
    if (error instanceof ApiError) {
      governanceError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    governanceError.value = error instanceof Error ? error.message : '更新治理配置失败'
  }
}
</script>

<template>
  <div class="space-y-5">
    <!-- Clawback Debt & Offline Repayment Section -->
    <div v-if="canReadSettlement && merchantDebt" data-testid="merchant-debt-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div>
          <p class="text-xs font-semibold text-foreground">追偿欠款（MERCHANT_CLAWBACK_RECEIVABLE）</p>
          <p class="mt-0.5 text-[11px] text-muted-foreground">
            平台仲裁先行垫付形成应收追偿欠款；新订单结算将自动抵扣，亦支持平台财务登记线下现金还款。
          </p>
        </div>
        <Button
          v-if="canPayout"
          type="button"
          size="sm"
          variant="outline"
          :disabled="merchantDebt.debtBalanceCents <= 0"
          data-testid="open-repay-debt-btn"
          @click="openRepayModal"
        >
          登记线下还款
        </Button>
      </div>
      <div class="flex items-center justify-between rounded-lg border border-border bg-muted/30 px-3.5 py-2.5 text-xs">
        <span class="text-muted-foreground">当前待抵扣追偿欠款</span>
        <span class="text-base font-semibold" data-testid="admin-merchant-debt-balance">
          <MoneyText
            :cents="merchantDebt.debtBalanceCents"
            :tone="merchantDebt.debtBalanceCents > 0 ? 'negative' : 'positive'"
          />
        </span>
      </div>
      <div v-if="(merchantDebt.logs?.items?.length ?? 0) > 0" data-testid="admin-merchant-debt-logs" class="space-y-1.5">
        <p class="text-[11px] font-medium text-muted-foreground">近期欠款/抵扣流水（{{ merchantDebt.logs.total }} 笔）</p>
        <div
          v-for="log in merchantDebt.logs.items"
          :key="log.id"
          class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
        >
          <div class="flex items-center gap-2">
            <StatusBadge :status="log.changeType" />
            <span class="font-mono">{{ log.refNo }}</span>
          </div>
          <div class="flex items-center gap-3">
            <MoneyText :cents="log.deltaCents" show-plus tone="auto" />
            <span class="text-muted-foreground">余额 <MoneyText :cents="log.balanceAfterCents" /></span>
            <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
          </div>
        </div>
      </div>
    </div>

    <div v-if="canWrite" class="space-y-3 rounded-xl border border-border bg-card p-4">
      <div class="flex items-center gap-2 text-xs font-semibold text-foreground">
        <ShieldAlert class="size-4 text-primary" />
        调整默认抽佣与最低提现额
      </div>
      <div class="grid gap-3 sm:grid-cols-2">
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">默认抽佣费率 (bps)</label>
          <BpsInput v-model="commissionBpsInput" :min="0" :max="5000" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">最低提现门槛 (元)</label>
          <MoneyInput v-model="minWithdrawCentsInput" :min-cents="1" />
        </div>
      </div>
      <p
        v-if="merchantActionError"
        role="alert"
        class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
      >
        {{ merchantActionError }}
      </p>
      <div class="flex justify-end">
        <IdempotentButton size="sm" :action="handleUpdateCommission">
          保存抽佣配置
        </IdempotentButton>
      </div>
    </div>

    <!-- S2 Governance Config: Audit Exempt & T+N Settlement Delay -->
    <div v-if="canWrite" data-testid="merchant-governance-section" class="space-y-3 rounded-xl border border-border bg-card p-4">
      <div class="flex items-center justify-between gap-2">
        <span class="text-xs font-semibold text-foreground">单店治理开关与 T+N 延迟结转</span>
        <Badge v-if="merchant.productAuditExempt" variant="info">商品免审已开启</Badge>
      </div>
      <label class="flex items-center gap-2 text-xs text-foreground cursor-pointer">
        <input
          v-model="auditExemptInput"
          type="checkbox"
          class="size-4 rounded border-border"
          data-testid="merchant-audit-exempt-checkbox"
        />
        <span>开启单店商品免审（product_audit_exempt：发布即自动上架）</span>
      </label>
      <div class="space-y-1">
        <label class="text-xs font-medium text-foreground">结算延迟天数 T+N (0~90天，留空使用平台默认)</label>
        <Input
          v-model="settlementDelayInput"
          type="number"
          min="0"
          max="90"
          placeholder="例如 7"
          data-testid="merchant-settlement-delay-input"
        />
      </div>
      <p
        v-if="governanceError"
        role="alert"
        class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
      >
        {{ governanceError }}
      </p>
      <div class="flex justify-end">
        <IdempotentButton size="sm" data-testid="save-merchant-governance-btn" :action="handleUpdateGovernance">
          保存治理配置
        </IdempotentButton>
      </div>
    </div>

    <!-- Offline Debt Repayment Modal -->
    <Dialog v-model:open="repayOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>登记商户线下还款</DialogTitle>
          <DialogDescription>
            核销商户线下现金还款（Dr PLATFORM_CASH_CLEARING:1 / Cr MERCHANT_CLAWBACK_RECEIVABLE）。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4 py-1">
          <div class="rounded-lg border border-border bg-muted/30 p-3 text-xs">
            当前待抵扣欠款：
            <MoneyText :cents="merchantDebt?.debtBalanceCents ?? 0" tone="negative" class="font-semibold" />
          </div>

          <div class="space-y-1.5">
            <label for="repay-amount-input" class="text-xs font-medium text-foreground">还款金额（元）</label>
            <MoneyInput
              id="repay-amount-input"
              v-model="repayAmountCents"
              :min-cents="1"
              data-testid="repay-amount-input"
              @update:valid="repayAmountValid = $event"
            />
          </div>

          <div class="space-y-1.5">
            <label for="repay-remark-input" class="text-xs font-medium text-foreground">备注（可选）</label>
            <Textarea
              id="repay-remark-input"
              v-model="repayRemark"
              placeholder="如：对公转账回执号 TX-2026-001"
              data-testid="repay-remark-input"
            />
          </div>

          <div class="flex items-center justify-between gap-2 rounded-lg border border-border bg-muted/40 px-3 py-2 text-xs">
            <div class="flex items-center gap-2 min-w-0">
              <KeyRound class="size-3.5 shrink-0 text-muted-foreground" />
              <code class="truncate font-mono text-foreground">{{ repayIdempotencyKey }}</code>
            </div>
            <Button type="button" variant="ghost" size="sm" class="h-6 px-2 text-xs" @click="refreshRepayIdempotencyKey">
              换新键
            </Button>
          </div>

          <p
            v-if="repayReplayNotice"
            data-testid="repay-debt-replay-notice"
            class="rounded-md bg-info/10 px-3 py-2 text-xs text-info"
          >
            {{ repayReplayNotice }}
          </p>

          <p
            v-if="repayError"
            role="alert"
            data-testid="repay-debt-error"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ repayError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="repayOpen = false">取消</Button>
          <IdempotentButton data-testid="repay-debt-submit-btn" :action="handleRepayDebt">
            确认登记还款
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

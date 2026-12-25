<script setup lang="ts">
import { computed, type HTMLAttributes } from 'vue'
import { Badge } from '../ui/badge'
import { cn } from '../../lib/utils'

export type StatusVariant = 'default' | 'neutral' | 'success' | 'warning' | 'danger' | 'info' | 'outline'

interface StatusPreset {
  label: string
  variant: StatusVariant
}

const STATUS_MAP: Record<string, StatusPreset> = {
  BALANCED: { label: '账目平衡', variant: 'success' },
  UNBALANCED: { label: '存在差异', variant: 'danger' },
  ACTIVE: { label: '启用中', variant: 'success' },
  ENABLED: { label: '已启用', variant: 'success' },
  DISABLED: { label: '已停用', variant: 'neutral' },
  FROZEN: { label: '已冻结', variant: 'warning' },
  CLOSED: { label: '已关闭', variant: 'neutral' },
  PAUSED: { label: '已暂停', variant: 'warning' },
  EXPIRED: { label: '已过期', variant: 'neutral' },

  // Product / Audit
  DRAFT: { label: '草稿', variant: 'neutral' },
  ON_SALE: { label: '在售中', variant: 'success' },
  OFF_SALE: { label: '已下架', variant: 'neutral' },
  FORCE_OFF_SHELF: { label: '平台强制下架', variant: 'danger' },
  NOT_SUBMITTED: { label: '未提审', variant: 'neutral' },
  PENDING: { label: '待审核', variant: 'warning' },
  APPROVED: { label: '已通过', variant: 'success' },
  REJECTED: { label: '已驳回', variant: 'danger' },
  SUBMITTED: { label: '待审核', variant: 'warning' },

  // Orders & Shipments
  PENDING_PAYMENT: { label: '待支付', variant: 'warning' },
  PAID: { label: '已支付/已打款', variant: 'success' },
  PARTIALLY_SHIPPED: { label: '部分发货', variant: 'info' },
  SHIPPED: { label: '已发货', variant: 'info' },
  PICKUP_PENDING_VERIFY: { label: '待自提核销', variant: 'warning' },
  DELIVERED: { label: '已签收', variant: 'success' },
  COMPLETED: { label: '已完成', variant: 'success' },

  // After-sales
  MERCHANT_REVIEWING: { label: '待商户审核', variant: 'warning' },
  MERCHANT_REJECTED: { label: '商户已驳回', variant: 'danger' },
  PLATFORM_REVIEWING: { label: '平台审核中', variant: 'warning' },
  PLATFORM_ARBITRATING: { label: '平台仲裁中', variant: 'warning' },
  WAIT_BUYER_RETURN: { label: '待买家退货', variant: 'info' },
  BUYER_RETURNED: { label: '买家已寄回', variant: 'info' },
  REFUNDING: { label: '退款中', variant: 'info' },
  REFUNDED: { label: '已退款', variant: 'success' },
  CLOSED_REJECTED: { label: '已驳回关闭', variant: 'danger' },
  CANCELLED: { label: '已取消', variant: 'neutral' },

  // Settlement & Withdrawal
  GENERATED: { label: '已生成', variant: 'info' },
  CONFIRMED: { label: '商户已确认', variant: 'success' },
  PAYOUT_PENDING: { label: '待打款', variant: 'warning' },
  PENDING_APPROVAL: { label: '待审核', variant: 'warning' },
  PAYING: { label: '打款处理中', variant: 'info' },
  WAIT_USER_CONFIRM: { label: '待收款方确认', variant: 'warning' },
  PAYOUT_FAILED: { label: '打款通道失败', variant: 'danger' },

  // Payment Channels, Callbacks & T+1 Reconciliation
  SUCCEEDED: { label: '成功', variant: 'success' },
  UNKNOWN: { label: '结果未知', variant: 'warning' },
  UNPAID: { label: '待支付', variant: 'warning' },
  MATCHED: { label: '账目一致', variant: 'success' },
  RECONCILED: { label: '对账完成', variant: 'success' },
  DISCREPANCY: { label: '存在差异', variant: 'danger' },
  AMOUNT_MISMATCH: { label: '金额不符', variant: 'danger' },
  LOCAL_MISSING: { label: '本地缺失', variant: 'warning' },
  CHANNEL_MISSING: { label: '渠道缺失', variant: 'warning' },
  VERIFIED: { label: '验签通过', variant: 'success' },
  SIGNATURE_FAILED: { label: '验签失败', variant: 'danger' },
  DECRYPT_FAILED: { label: '解密失败', variant: 'danger' },
  PARSE_FAILED: { label: '解析失败', variant: 'danger' },
  PROCESSED: { label: '已处理', variant: 'success' },
  DUPLICATE_IGNORED: { label: '重复回调已忽略', variant: 'neutral' },

  // Merchant Debt
  ARBITRATION_ADVANCE: { label: '仲裁垫付欠款', variant: 'danger' },
  SETTLEMENT_AUTO_OFFSET: { label: '结算自动抵扣', variant: 'info' },
  OFFLINE_REPAY: { label: '线下现金还款', variant: 'success' },

  // Ops / Trigger
  MANUAL: { label: '手动触发', variant: 'info' },
  SCHEDULED: { label: '定时巡检', variant: 'neutral' },
  RUNNING: { label: '执行中', variant: 'info' },
  SUCCESS: { label: '成功', variant: 'success' },
  FAILED: { label: '失败', variant: 'danger' },
}

const props = defineProps<{
  status: string | boolean
  label?: string
  variant?: StatusVariant
  class?: HTMLAttributes['class']
}>()

const normalizedKey = computed(() => {
  if (typeof props.status === 'boolean') {
    return props.status ? 'BALANCED' : 'UNBALANCED'
  }
  return props.status.trim().toUpperCase()
})

const resolved = computed<StatusPreset>(() => {
  const preset = STATUS_MAP[normalizedKey.value]
  return {
    label: props.label ?? preset?.label ?? String(props.status),
    variant: props.variant ?? preset?.variant ?? 'neutral',
  }
})
</script>

<template>
  <Badge :variant="resolved.variant" :class="cn('whitespace-nowrap', props.class)">
    <span class="size-1.5 rounded-full bg-current opacity-75" aria-hidden="true" />
    {{ resolved.label }}
  </Badge>
</template>

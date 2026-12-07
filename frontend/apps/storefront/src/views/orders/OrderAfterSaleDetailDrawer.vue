<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import {
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  ErrorState,
  MoneyText,
  Skeleton,
  StatusBadge,
  UtcDateTime,
} from '@ledgermall/ui'
import { getStorefrontApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  afterSaleNo: string
}>()

const emit = defineEmits<{
  'update:open': [open: boolean]
}>()

const api = getStorefrontApi()

const loading = ref(false)
const errorMessage = ref('')
const activeAsDetail = shallowRef<Awaited<ReturnType<typeof api.getMyAfterSale>> | null>(null)

watch(
  () => [props.open, props.afterSaleNo] as const,
  async ([isOpen, asNo]) => {
    if (!isOpen || !asNo) return
    loading.value = true
    errorMessage.value = ''
    activeAsDetail.value = null
    try {
      activeAsDetail.value = await api.getMyAfterSale(asNo)
    } catch (error) {
      errorMessage.value = error instanceof Error ? error.message : '加载售后单明细失败'
    } finally {
      loading.value = false
    }
  },
)
</script>

<template>
  <Drawer :open="open" @update:open="emit('update:open', $event)">
    <DrawerContent>
      <DrawerHeader>
        <DrawerTitle>售后单进度与明细</DrawerTitle>
        <DrawerDescription>{{ activeAsDetail?.afterSale.afterSaleNo || '加载中...' }}</DrawerDescription>
      </DrawerHeader>
      <DrawerBody class="space-y-4 text-xs">
        <div v-if="loading" class="space-y-2">
          <Skeleton class="h-16 w-full" />
          <Skeleton class="h-24 w-full" />
        </div>
        <ErrorState v-else-if="errorMessage" :message="errorMessage" />
        <template v-else-if="activeAsDetail">
          <div class="grid grid-cols-2 gap-3 rounded-xl border border-border p-3.5">
            <div>
              <p class="text-muted-foreground">当前状态</p>
              <div class="mt-1"><StatusBadge :status="activeAsDetail.afterSale.status" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">应退买家实付</p>
              <p class="mt-1 font-semibold">
                <MoneyText :cents="activeAsDetail.afterSale.refundBuyerCents" />
              </p>
            </div>
            <div v-if="activeAsDetail.afterSale.returnTrackingNo" class="col-span-2">
              <p class="text-muted-foreground">退货物流</p>
              <p class="mt-0.5 text-foreground">
                {{ activeAsDetail.afterSale.returnCarrierCode || '—' }} · {{ activeAsDetail.afterSale.returnTrackingNo }}
              </p>
            </div>
          </div>

          <div v-if="activeAsDetail.items.length > 0" class="space-y-1.5">
            <h4 class="font-semibold text-foreground">退货商品项</h4>
            <div
              v-for="item in activeAsDetail.items"
              :key="item.id"
              class="flex items-center justify-between rounded-lg border border-border px-3 py-2"
            >
              <span>订单项 #{{ item.orderItemId }} × {{ item.quantity }}</span>
              <MoneyText :cents="item.refundBuyerCents" />
            </div>
          </div>

          <div v-if="activeAsDetail.logs.length > 0" class="space-y-1.5">
            <h4 class="font-semibold text-foreground">进度流转日志</h4>
            <div
              v-for="log in activeAsDetail.logs"
              :key="log.id"
              :data-testid="`storefront-as-log-${log.id}`"
              class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2"
            >
              <div class="flex items-center gap-2">
                <StatusBadge :status="log.toStatus" />
                <span class="font-medium">{{ log.action }}</span>
                <span v-if="log.remark" class="text-muted-foreground">· {{ log.remark }}</span>
              </div>
              <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
            </div>
          </div>
        </template>
      </DrawerBody>
    </DrawerContent>
  </Drawer>
</template>

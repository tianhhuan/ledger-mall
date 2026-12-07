<script setup lang="ts">
import { reactive } from 'vue'
import { RefreshCw, Truck } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  StatusBadge,
  UtcDateTime,
} from '@ledgermall/ui'
import type {
  LogisticsTrackResponse,
  OrderItemView,
  ShipmentDetailView,
} from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const props = defineProps<{
  orderNo: string
  shipments: ShipmentDetailView[]
  items: OrderItemView[]
}>()

const emit = defineEmits<{
  'update:shipments': [shipments: ShipmentDetailView[]]
}>()

const api = getStorefrontApi()

const trackByShipment = reactive<Record<string, LogisticsTrackResponse>>({})
const trackLoading = reactive<Record<string, boolean>>({})
const trackError = reactive<Record<string, string>>({})

function itemTitleById(orderItemId: string): string {
  const found = props.items.find((i) => i.id === orderItemId)
  return found ? `${found.spuTitle} · ${found.skuName}` : `明细 #${orderItemId}`
}

async function loadShipmentTracks(shipmentNo: string, refresh = false) {
  if (!props.orderNo) return
  trackLoading[shipmentNo] = true
  trackError[shipmentNo] = ''
  try {
    const res = await api.getMyShipmentTracks(props.orderNo, shipmentNo, refresh)
    trackByShipment[shipmentNo] = res
    if (res.delivered) {
      emit(
        'update:shipments',
        props.shipments.map((p) =>
          p.shipment.shipmentNo === shipmentNo
            ? { ...p, shipment: { ...p.shipment, status: res.shipmentStatus } }
            : p,
        ),
      )
    }
  } catch (error) {
    trackError[shipmentNo] = error instanceof Error ? error.message : '查询物流轨迹失败'
  } finally {
    trackLoading[shipmentNo] = false
  }
}
</script>

<template>
  <Card class="rounded-2xl border border-border shadow-panel" data-testid="shipments-section">
    <CardHeader>
      <CardTitle class="flex items-center gap-2 text-base">
        <Truck class="size-4 text-primary" />
        <span>多包裹物流轨迹 ({{ shipments.length }})</span>
      </CardTitle>
      <CardDescription>支持同一订单拆分为多个包裹独立追踪承运商与单号。</CardDescription>
    </CardHeader>
    <CardContent>
      <EmptyState
        v-if="shipments.length === 0"
        title="暂无发货记录"
        description="商户或平台发货后，物流单号与包裹明细将在此展示。"
      />
      <div v-else class="space-y-3">
        <div
          v-for="parcel in shipments"
          :key="parcel.shipment.id"
          :data-testid="`shipment-card-${parcel.shipment.trackingNo}`"
          class="rounded-xl border border-border bg-muted/30 p-4"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap items-center gap-2">
              <span class="text-sm font-semibold text-foreground">{{ parcel.shipment.carrierName }}</span>
              <Badge variant="outline" class="font-mono">{{ parcel.shipment.carrierCode }}</Badge>
              <span class="font-mono text-xs text-primary" data-testid="shipment-tracking-no">
                运单号：{{ parcel.shipment.trackingNo }}
              </span>
              <StatusBadge :status="parcel.shipment.status" />
            </div>
            <div class="flex items-center gap-2">
              <UtcDateTime :value="parcel.shipment.shippedAt" />
              <Button
                type="button"
                size="sm"
                variant="outline"
                :disabled="trackLoading[parcel.shipment.shipmentNo]"
                :data-testid="`query-tracks-${parcel.shipment.shipmentNo}`"
                @click="loadShipmentTracks(parcel.shipment.shipmentNo, !!trackByShipment[parcel.shipment.shipmentNo])"
              >
                <RefreshCw :class="['size-3.5', trackLoading[parcel.shipment.shipmentNo] && 'animate-spin']" />
                <span>{{ trackByShipment[parcel.shipment.shipmentNo] ? '刷新轨迹' : '查询轨迹' }}</span>
              </Button>
            </div>
          </div>
          <div class="mt-2.5 flex flex-wrap gap-2">
            <Badge
              v-for="si in parcel.items"
              :key="si.id"
              variant="neutral"
              class="tabular-nums"
            >
              {{ itemTitleById(si.orderItemId) }} × {{ si.quantity }}
            </Badge>
          </div>
          <p v-if="trackError[parcel.shipment.shipmentNo]" class="mt-2 text-xs text-danger">
            {{ trackError[parcel.shipment.shipmentNo] }}
          </p>
          <div
            v-else-if="trackByShipment[parcel.shipment.shipmentNo]"
            :data-testid="`shipment-tracks-${parcel.shipment.shipmentNo}`"
            class="mt-3 space-y-2 rounded-lg border border-border bg-card p-3 text-xs"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-muted-foreground">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-medium text-foreground">
                  实时节点（{{ trackByShipment[parcel.shipment.shipmentNo]!.tracks.length }}）
                </span>
                <Badge v-if="trackByShipment[parcel.shipment.shipmentNo]!.phoneTail4" variant="outline">
                  尾号验证：{{ trackByShipment[parcel.shipment.shipmentNo]!.phoneTail4 }}
                </Badge>
                <Badge v-if="trackByShipment[parcel.shipment.shipmentNo]!.cacheHit" variant="neutral">
                  Redis 缓存命中
                </Badge>
              </div>
              <UtcDateTime
                v-if="trackByShipment[parcel.shipment.shipmentNo]!.deliveredAt"
                :value="trackByShipment[parcel.shipment.shipmentNo]!.deliveredAt"
              />
            </div>
            <ol class="space-y-1.5 border-l-2 border-primary/30 pl-3">
              <li
                v-for="(node, idx) in trackByShipment[parcel.shipment.shipmentNo]!.tracks"
                :key="idx"
                class="space-y-0.5"
              >
                <p class="font-medium text-foreground">{{ node.context }}</p>
                <p class="text-[11px] text-muted-foreground">
                  {{ node.occurredAt }}<span v-if="node.statusCode"> · {{ node.statusCode }}</span>
                </p>
              </li>
            </ol>
          </div>
        </div>
      </div>
    </CardContent>
  </Card>
</template>

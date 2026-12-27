<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <view v-else-if="pageBusy && !detail" class="empty-tip">加载中...</view>
    <view v-else-if="error && !detail" class="empty-tip error" @tap="reload">{{ error }} · 重试</view>
    <template v-else-if="detail">
      <view class="card">
        <text class="status">{{ statusLabels[detail.order.status] || detail.order.status }}</text>
        <text class="meta">订单号：{{ detail.order.orderNo }}</text>
        <text class="meta">下单时间：{{ formatUtcDateTime(detail.order.createdAt) }}</text>
        <template v-if="detail.order.fulfillmentType === 'PICKUP' && detail.order.pickupStore">
          <text class="meta" data-testid="mini-order-pickup-store">自提门店：{{ detail.order.pickupStore.name }}（{{ detail.order.pickupStore.storeNo }}）</text>
          <text class="meta">门店地址：{{ detail.order.pickupStore.provinceName }} {{ detail.order.pickupStore.cityName }} {{ detail.order.pickupStore.districtName }} {{ detail.order.pickupStore.detailAddress }}</text>
          <text class="meta">联系人：{{ detail.order.pickupStore.contactName }} {{ detail.order.pickupStore.contactMobile }}</text>
          <text class="meta">营业时间：{{ detail.order.pickupStore.businessHours.map(h => `周${h.dayOfWeek} ${h.closed ? '休息' : h.openTime + '-' + h.closeTime}`).join('；') }}</text>
        </template>
        <template v-else>
          <text class="meta">收件人：{{ detail.order.receiverName }} {{ detail.order.receiverMobile }}</text>
          <text class="meta">地址：{{ detail.order.receiverAddress }}</text>
        </template>
        <text class="meta">实付：{{ formatCents(detail.order.payableAmountCents) }}</text>
        <view v-if="error" class="error" @tap="reload">{{ error }} · 刷新</view>
      </view>

      <view v-if="canIssue" class="card" data-testid="mini-pickup-credential-card">
        <view class="section-head">
          <text class="section-title">自提核销凭证</text>
          <button size="mini" class="link pickup-refresh" data-testid="mini-pickup-credential-refresh" :disabled="pickupBusy || pageBusy || actionBusy" @tap="loadPickupCredential">{{ pickupBusy ? '加载中' : '刷新' }}</button>
        </view>
        <view v-if="pickupCredentialError" class="error">{{ pickupCredentialError }}</view>
        <template v-else-if="pickupCredential">
          <canvas v-if="canvasId" :key="canvasId" :canvas-id="canvasId" :id="canvasId" class="pickup-qr" :style="{ width: qrSize + 'px', height: qrSize + 'px' }" data-testid="mini-pickup-qr" />
          <text v-else class="meta">二维码暂不可用，请使用短码</text>
          <text class="pickup-code" data-testid="mini-pickup-short-code">自提短码：{{ pickupCredential.shortCode }}</text>
          <text class="meta" data-testid="mini-pickup-countdown">剩余有效期 {{ countdown }} · 最多尝试 {{ pickupCredential.maxAttempts }} 次</text>
          <text class="meta">门店：{{ pickupCredential.storeName }} · {{ pickupCredential.storeAddress }}</text>
          <text class="meta">仅向门店核销员出示，刷新后原凭证失效。</text>
        </template>
        <text v-else class="meta">{{ pickupBusy || pageBusy ? '凭证加载中...' : '请刷新后出示凭证' }}</text>
      </view>

      <view class="card">
        <view class="section-head">
          <text class="section-title">商品明细</text>
          <text v-if="canApply" class="link apply-open" @tap="openApply">申请售后</text>
        </view>
        <view v-for="item in detail.items" :key="item.id" class="item-row" :data-order-item="item.id">
          <view>
            <text class="item-title">{{ item.spuTitle }} ({{ item.skuName }}) x{{ item.quantity }}</text>
            <text class="item-sub">实付 {{ formatCents(item.payableAmountCents) }} · 已退 {{ item.refundedQty }} 件</text>
          </view>
          <button v-if="canReview(item)" size="mini" class="review-open" :disabled="actionBusy" @tap="openReview(item)">评价</button>
          <text v-else-if="reviewByItem[item.id]" class="reviewed">已评价</text>
        </view>
      </view>

      <view class="card shipments">
        <text class="section-title">包裹物流</text>
        <view v-if="shipments.length === 0" class="meta">暂无发货记录</view>
        <view v-for="parcel in shipments" :key="parcel.shipment.shipmentNo" class="shipment" :data-shipment="parcel.shipment.trackingNo">
          <view class="row-between">
            <text>{{ parcel.shipment.carrierName }} · {{ parcel.shipment.trackingNo }}</text>
            <text class="status-small">{{ parcel.shipment.status }}</text>
          </view>
          <view class="parcel-items">
            <text v-for="si in parcel.items" :key="si.id" class="chip">{{ itemLabel(si.orderItemId) }} × {{ si.quantity }}</text>
          </view>
          <button size="mini" class="track-btn" :disabled="trackBusy === parcel.shipment.shipmentNo" @tap="loadTracks(parcel.shipment.shipmentNo)">查询轨迹</button>
          <view v-if="trackError[parcel.shipment.shipmentNo]" class="error">{{ trackError[parcel.shipment.shipmentNo] }}</view>
          <view v-if="tracks[parcel.shipment.shipmentNo]" class="tracks">
            <view v-for="(node, idx) in tracks[parcel.shipment.shipmentNo]!.tracks" :key="idx" class="track-node">
              <text>{{ node.context }}</text>
              <text class="meta">{{ node.occurredAt }}<text v-if="node.statusCode"> · {{ node.statusCode }}</text></text>
            </view>
          </view>
        </view>
      </view>

      <view class="card after-sales">
        <text class="section-title">售后服务</text>
        <view v-if="afterSales.length === 0" class="meta">暂无售后申请</view>
        <view v-for="as in afterSales" :key="as.afterSaleNo" class="after-sale" :data-after-sale="as.afterSaleNo">
          <view class="row-between">
            <text>{{ as.afterSaleNo }}</text>
            <text class="status-small">{{ as.status }}</text>
          </view>
          <view class="meta">{{ as.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }} · 申请退款 {{ formatCents(as.refundBuyerCents) }}</view>
          <view v-if="as.refundedAt" class="refund-result">已退款 {{ formatCents(as.refundBuyerCents) }} · {{ formatUtcDateTime(as.refundedAt) }}</view>
          <view v-if="as.refundFailedReason" class="error">{{ as.refundFailedReason }}</view>
          <view v-if="as.returnTrackingNo" class="meta">退货物流：{{ as.returnCarrierCode }} · {{ as.returnTrackingNo }}</view>
          <view class="row-actions">
            <button size="mini" class="as-detail-btn" :disabled="actionBusy" @tap="openAfterSale(as.afterSaleNo)">查看进度</button>
            <button v-if="canCancel(as.status)" size="mini" class="cancel-btn" :disabled="actionBusy" @tap="cancelAfterSale(as.afterSaleNo)">撤销</button>
            <button v-if="as.status === 'WAIT_BUYER_RETURN'" size="mini" class="return-btn" :disabled="actionBusy" @tap="openReturn(as.afterSaleNo)">填写退货物流</button>
          </view>
        </view>
      </view>

      <view class="card my-reviews">
        <text class="section-title">我的评价</text>
        <view v-if="reviews.length === 0" class="meta">暂无评价</view>
        <view v-for="r in reviews" :key="r.reviewNo" class="mine-review" :data-review="r.reviewNo">
          <view class="row-between">
            <text>{{ itemLabel(r.orderItemId) }} · {{ r.rating }} 星</text>
            <text class="meta">{{ r.status }}</text>
          </view>
          <text class="meta">{{ r.content || '无内容' }}</text>
          <text v-if="r.merchantReply" class="meta">商家回复：{{ r.merchantReply }}</text>
        </view>
      </view>

      <view v-if="panel === 'apply'" class="drawer">
        <view class="box">
          <view class="row-between">
            <text class="section-title">申请售后</text>
            <button size="mini" @tap="closePanel">关闭</button>
          </view>
          <picker :range="afterSaleTypes" range-key="label" :value="applyTypeIndex" @change="onApplyTypeChange($event)">
            <view class="field">{{ afterSaleTypes[applyTypeIndex]?.label }} ▾</view>
          </picker>
          <input class="field apply-reason" v-model="applyForm.reasonCode" placeholder="售后原因编码" maxlength="64" />
          <input class="field apply-desc" v-model="applyForm.description" placeholder="问题描述（选填）" maxlength="500" />
          <view v-for="item in eligibleItems" :key="item.id" class="qty-line">
            <text>{{ item.spuTitle }} ({{ item.skuName }}) 可退 {{ item.quantity - item.refundedQty }}</text>
            <input class="field apply-qty" type="number" :data-item="item.id"
              :value="String(applyForm.quantities[item.id] ?? 0)"
              @input="setQty(item, $event)" />
          </view>
          <view class="evidence-row">
            <button size="mini" class="evidence-pick" :disabled="uploading || actionBusy" @tap="pickEvidence('apply')">{{ uploading ? '上传中…' : '上传凭证' }}</button>
            <view v-for="url in applyForm.evidenceUrls" :key="url" class="evidence-item">
              <image :src="url" class="evidence-img" />
              <text class="link" @tap="removeEvidence('apply', url)">移除</text>
            </view>
          </view>
          <view v-if="formError" class="error">{{ formError }}</view>
          <button class="primary apply-submit" :disabled="actionBusy || uploading" @tap="submitApply">提交售后</button>
        </view>
      </view>

      <view v-if="panel === 'return'" class="drawer">
        <view class="box">
          <view class="row-between">
            <text class="section-title">填写退货物流</text>
            <button size="mini" @tap="closePanel">关闭</button>
          </view>
          <input class="field return-carrier" v-model="returnForm.returnCarrierCode" placeholder="承运商编码" maxlength="32" />
          <input class="field return-tracking" v-model="returnForm.returnTrackingNo" placeholder="退货运单号" maxlength="64" />
          <view v-if="formError" class="error">{{ formError }}</view>
          <button class="primary return-submit" :disabled="actionBusy" @tap="submitReturn">提交退货物流</button>
        </view>
      </view>

      <view v-if="panel === 'as-detail' && activeAs" class="drawer">
        <view class="box">
          <view class="row-between">
            <text class="section-title">{{ activeAs.afterSale.afterSaleNo }}</text>
            <button size="mini" @tap="closePanel">关闭</button>
          </view>
          <view class="meta">状态：{{ activeAs.afterSale.status }}</view>
          <view class="meta">退款金额：{{ formatCents(activeAs.afterSale.refundBuyerCents) }}</view>
          <view v-if="activeAs.afterSale.refundedAt" class="meta">退款完成：{{ formatUtcDateTime(activeAs.afterSale.refundedAt) }}</view>
          <view v-if="activeAs.afterSale.refundNo" class="meta">退款单号：{{ activeAs.afterSale.refundNo }}</view>
          <view v-for="url in activeAs.afterSale.evidenceUrls" :key="url" class="evidence-item">
            <image :src="url" class="evidence-img" />
          </view>
          <view v-for="log in activeAs.logs" :key="log.id" class="as-log">
            <text>{{ log.action }} · {{ log.toStatus }}</text>
            <text class="meta">{{ formatUtcDateTime(log.createdAt) }}<text v-if="log.remark"> · {{ log.remark }}</text></text>
          </view>
        </view>
      </view>

      <view v-if="panel === 'review' && reviewTarget" class="drawer">
        <view class="box">
          <view class="row-between">
            <text class="section-title">评价 {{ reviewTarget.spuTitle }}</text>
            <button size="mini" @tap="closePanel">关闭</button>
          </view>
          <picker :range="ratings" :value="Number(reviewForm.rating) - 1" @change="onReviewRatingChange($event)">
            <view class="field">评分：{{ reviewForm.rating }} 星 ▾</view>
          </picker>
          <input class="field review-content" v-model="reviewForm.content" placeholder="评价内容（选填）" maxlength="1000" />
          <view class="row-between">
            <text class="meta">匿名评价</text>
            <switch :checked="reviewForm.isAnonymous" @change="onAnonymousChange($event)" />
          </view>
          <view class="evidence-row">
            <button size="mini" class="review-image-pick" :disabled="uploading || actionBusy" @tap="pickEvidence('review')">{{ uploading ? '上传中…' : '上传图片' }}</button>
            <view v-for="url in reviewForm.images" :key="url" class="evidence-item">
              <image :src="url" class="evidence-img" />
              <text class="link" @tap="removeEvidence('review', url)">移除</text>
            </view>
          </view>
          <view v-if="formError" class="error">{{ formError }}</view>
          <button class="primary review-submit" :disabled="actionBusy || uploading" @tap="submitReview">提交评价</button>
        </view>
      </view>

      <view v-if="detail.order.status === 'SHIPPED'" class="footer-bar">
        <button class="primary" :disabled="actionBusy" @tap="confirmReceipt">确认收货</button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { createIdempotencyKey, formatCents, formatUtcDateTime } from '@ledgermall/api'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
import { qrSize, usePickupCredential } from '../../utils/pickupCredential'
import { chooseImageFile, uploadPickedImage } from '../../utils/mediaUpload'

type OrderDetail = Awaited<ReturnType<typeof api.getOrderDetail>>
type OrderItem = OrderDetail['items'][number]
type ShipmentDetail = Awaited<ReturnType<typeof api.listOrderShipments>>['items'][number]
type AfterSale = Awaited<ReturnType<typeof api.listAfterSales>>['items'][number]
type AfterSaleDetail = Awaited<ReturnType<typeof api.getAfterSale>>
type ProductReview = Awaited<ReturnType<typeof api.listMyReviews>>['items'][number]

const statusLabels: Record<string, string> = {
  PENDING_PAYMENT: '待支付', PAID: '待发货', PARTIALLY_SHIPPED: '部分发货', SHIPPED: '已发货',
  PICKUP_PENDING_VERIFY: '待自提核销', COMPLETED: '已完成', CLOSED: '已关闭',
}
const afterSaleTypes = [
  { value: 'REFUND_ONLY' as const, label: '仅退款' },
  { value: 'RETURN_REFUND' as const, label: '退货退款' },
]
const ratings = ['1 星', '2 星', '3 星', '4 星', '5 星']
const loading = ref(false)
const pageBusy = computed(() => loading.value)
const actionBusy = ref(false)
const uploading = ref(false)
const orderNo = ref('')
const detail = ref<OrderDetail | null>(null)
const shipments = ref<ShipmentDetail[]>([])
const afterSales = ref<AfterSale[]>([])
const reviews = ref<ProductReview[]>([])
const tracks = ref<Record<string, Awaited<ReturnType<typeof api.getShipmentTracks>>>>({})
const trackBusy = ref('')
const trackError = ref<Record<string, string>>({})
const panel = ref<'none' | 'apply' | 'return' | 'as-detail' | 'review'>('none')
const activeAs = ref<AfterSaleDetail | null>(null)
const returnTarget = ref('')
const returnForm = reactive({ returnCarrierCode: 'SF', returnTrackingNo: '' })
const applyForm = reactive({
  afterSaleType: 'REFUND_ONLY' as 'REFUND_ONLY' | 'RETURN_REFUND',
  reasonCode: 'QUALITY_ISSUE',
  description: '',
  quantities: {} as Record<string, number>,
  evidenceUrls: [] as string[],
})
const reviewTarget = ref<OrderItem | null>(null)
const reviewForm = reactive({
  rating: '5',
  content: '',
  images: [] as string[],
  isAnonymous: false,
})
const formError = ref('')
let applyKey = ''
let applySignature = ''

const applyTypeIndex = computed(() => afterSaleTypes.findIndex(t => t.value === applyForm.afterSaleType))
const canApply = computed(() => {
  const s = detail.value?.order.status
  return Boolean(s && ['PAID', 'PARTIALLY_SHIPPED', 'SHIPPED', 'PICKUP_PENDING_VERIFY', 'COMPLETED'].includes(s) &&
    detail.value!.items.some(item => item.quantity - item.refundedQty > 0))
})
const { credential: pickupCredential, error: pickupCredentialError, busy: pickupBusy,
  canvasId, countdown, issue, clear: clearPickup } = usePickupCredential()
const canIssue = computed(() => {
  const order = detail.value?.order
  return !error.value && order?.orderNo === orderNo.value && order.fulfillmentType === 'PICKUP' &&
    order.status === 'PICKUP_PENDING_VERIFY' && order.pickupStore &&
    order.payableAmountCents > order.refundedAmountCents &&
    !afterSales.value.some(a => !['CANCELLED', 'CLOSED_REJECTED', 'REFUNDED'].includes(a.status))
})
function loadPickupCredential() {
  const store = detail.value?.order.pickupStore
  if (canIssue.value && store) return issue(orderNo.value, store.storeId)
}
const eligibleItems = computed(() => (detail.value?.items ?? []).filter(item => item.quantity - item.refundedQty > 0))
const reviewByItem = computed<Record<string, ProductReview>>(() => {
  const map: Record<string, ProductReview> = {}
  for (const r of reviews.value) map[r.orderItemId] = r
  return map
})

function canReview(item: OrderItem) {
  return detail.value?.order.status === 'COMPLETED' && !reviewByItem.value[item.id] && item.quantity > item.refundedQty
}
function canCancel(status: AfterSale['status']) {
  return status === 'MERCHANT_REVIEWING' || status === 'PLATFORM_REVIEWING' || status === 'WAIT_BUYER_RETURN'
}
function itemLabel(orderItemId: string) {
  const item = detail.value?.items.find(i => i.id === orderItemId)
  return item ? `${item.spuTitle} · ${item.skuName}` : `订单项 #${orderItemId}`
}
function reset() {
  loading.value = false
  detail.value = null
  shipments.value = []
  afterSales.value = []
  reviews.value = []
  tracks.value = {}
  trackError.value = {}
  panel.value = 'none'
  activeAs.value = null
  clearPickup()
  formError.value = ''
}
async function load(current: () => boolean) {
  clearPickup()
  if (!orderNo.value) return
  loading.value = true
  try {
    const [orderDetail, shipmentRes, asRes, reviewRes] = await Promise.all([
      api.getOrderDetail(orderNo.value),
      api.listOrderShipments(orderNo.value),
      api.listAfterSales({ orderNo: orderNo.value, page: 1, pageSize: 50 }),
      api.listMyReviews({ orderNo: orderNo.value, page: 1, pageSize: 50 }),
    ])
    if (!current()) return
    detail.value = orderDetail
    shipments.value = shipmentRes.items
    afterSales.value = asRes.items
    reviews.value = reviewRes.items
    void loadPickupCredential()
  } finally {
    if (current()) loading.value = false
  }
}
const { signedIn, error, reload, run } = useMemberPage(load, reset, undefined, clearPickup)

function closePanel() {
  panel.value = 'none'
  activeAs.value = null
  formError.value = ''
}
function openApply() {
  applyForm.afterSaleType = 'REFUND_ONLY'
  applyForm.reasonCode = 'QUALITY_ISSUE'
  applyForm.description = ''
  applyForm.evidenceUrls = []
  applyForm.quantities = {}
  applyKey = ''
  applySignature = ''
  formError.value = ''
  panel.value = 'apply'
}
function eventValue(event: unknown): unknown {
  if (!event || typeof event !== 'object') return event
  const detail = (event as { detail?: unknown }).detail
  if (detail && typeof detail === 'object' && 'value' in detail) return (detail as { value?: unknown }).value
  if (detail !== undefined) return detail
  const target = (event as { target?: unknown }).target
  if (target && typeof target === 'object' && 'value' in target) return (target as { value?: unknown }).value
  return undefined
}
function pickAfterSaleType(index: number) {
  applyForm.afterSaleType = afterSaleTypes[index]?.value ?? 'REFUND_ONLY'
}
function onApplyTypeChange(event: unknown) {
  pickAfterSaleType(Number(eventValue(event) ?? 0))
}
function setQty(item: OrderItem, event: unknown) {
  const raw = Number(eventValue(event) ?? 0)
  const max = Math.max(0, item.quantity - item.refundedQty)
  applyForm.quantities[item.id] = Number.isFinite(raw) ? Math.min(max, Math.max(0, Math.trunc(raw))) : 0
}
function onReviewRatingChange(event: unknown) {
  const index = Number(eventValue(event) ?? 0)
  if (Number.isInteger(index) && index >= 0 && index < ratings.length) reviewForm.rating = String(index + 1)
}
function onAnonymousChange(event: unknown) {
  reviewForm.isAnonymous = Boolean(eventValue(event))
}
function removeEvidence(target: 'apply' | 'review', url: string) {
  if (target === 'apply') applyForm.evidenceUrls = applyForm.evidenceUrls.filter(u => u !== url)
  else reviewForm.images = reviewForm.images.filter(u => u !== url)
}
async function pickEvidence(target: 'apply' | 'review') {
  if (uploading.value || actionBusy.value) return
  uploading.value = true
  formError.value = ''
  try {
    const picked = await chooseImageFile()
    const asset = await uploadPickedImage(picked, target === 'review' ? 'reviews' : 'after-sales')
    if (target === 'apply') applyForm.evidenceUrls.push(asset.url)
    else reviewForm.images.push(asset.url)
  } catch (e) {
    formError.value = `上传失败：${e instanceof Error ? e.message : '请重试'}`
  } finally {
    uploading.value = false
  }
}
function apiError(e: unknown, fallback: string) {
  return e instanceof Error ? e.message : fallback
}
function submitApply() {
  if (actionBusy.value || uploading.value) return
  formError.value = ''
  const items = Object.entries(applyForm.quantities)
    .filter(([, qty]) => Number.isSafeInteger(qty) && qty > 0)
    .map(([orderItemId, quantity]) => ({ orderItemId, quantity }))
  if (items.length === 0) {
    formError.value = '请选择售后商品数量'
    return
  }
  const reasonCode = applyForm.reasonCode.trim()
  if (!reasonCode) {
    formError.value = '请填写售后原因'
    return
  }
  const base = {
    orderNo: orderNo.value,
    afterSaleType: applyForm.afterSaleType,
    reasonCode,
    description: applyForm.description.trim() || null,
    refundShippingCents: 0,
    evidenceUrls: applyForm.evidenceUrls.length ? [...applyForm.evidenceUrls] : undefined,
    items,
  }
  const signature = JSON.stringify(base)
  if (signature !== applySignature) {
    applySignature = signature
    applyKey = createIdempotencyKey('as')
  }
  actionBusy.value = true
  clearPickup()
  void run(async current => {
    try {
      await api.applyAfterSale({ ...base, idempotencyKey: applyKey })
      if (!current()) return
      panel.value = 'none'
      uni.showToast({ title: '售后申请已提交', icon: 'success' })
      await load(current)
    } catch (e) {
      if (current()) formError.value = apiError(e, '提交售后申请失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}
function openReturn(afterSaleNo: string) {
  returnTarget.value = afterSaleNo
  returnForm.returnCarrierCode = 'SF'
  returnForm.returnTrackingNo = ''
  formError.value = ''
  panel.value = 'return'
}
function submitReturn() {
  if (actionBusy.value) return
  const returnCarrierCode = returnForm.returnCarrierCode.trim()
  const returnTrackingNo = returnForm.returnTrackingNo.trim()
  if (!returnCarrierCode || !returnTrackingNo) {
    formError.value = '请填写退货承运商编码与退货运单号'
    return
  }
  formError.value = ''
  actionBusy.value = true
  void run(async current => {
    try {
      await api.submitReturnShipment(returnTarget.value, { returnCarrierCode, returnTrackingNo })
      if (!current()) return
      panel.value = 'none'
      uni.showToast({ title: '退货物流已提交', icon: 'success' })
      await load(current)
    } catch (e) {
      if (current()) formError.value = apiError(e, '提交退货物流失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}
function cancelAfterSale(afterSaleNo: string) {
  if (actionBusy.value) return
  actionBusy.value = true
  void run(async current => {
    try {
      await api.cancelAfterSale(afterSaleNo)
      if (!current()) return
      uni.showToast({ title: '售后已撤销', icon: 'success' })
      await load(current)
    } catch (e) {
      if (current()) error.value = apiError(e, '撤销售后失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}
function openAfterSale(afterSaleNo: string) {
  if (actionBusy.value) return
  actionBusy.value = true
  void run(async current => {
    try {
      const result = await api.getAfterSale(afterSaleNo)
      if (!current()) return
      activeAs.value = result
      panel.value = 'as-detail'
    } catch (e) {
      if (current()) error.value = apiError(e, '加载售后进度失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}
function loadTracks(shipmentNo: string) {
  if (trackBusy.value) return
  trackBusy.value = shipmentNo
  trackError.value = { ...trackError.value, [shipmentNo]: '' }
  void run(async current => {
    try {
      const result = await api.getShipmentTracks(orderNo.value, shipmentNo, Boolean(tracks.value[shipmentNo]))
      if (!current()) return
      tracks.value = { ...tracks.value, [shipmentNo]: result }
      if (result.delivered) {
        shipments.value = shipments.value.map(p =>
          p.shipment.shipmentNo === shipmentNo
            ? { ...p, shipment: { ...p.shipment, status: result.shipmentStatus } }
            : p,
        )
      }
    } catch (e) {
      if (current()) trackError.value = { ...trackError.value, [shipmentNo]: apiError(e, '查询物流轨迹失败') }
    } finally {
      trackBusy.value = ''
    }
  }, true)
}
function openReview(item: OrderItem) {
  reviewTarget.value = item
  reviewForm.rating = '5'
  reviewForm.content = ''
  reviewForm.images = []
  reviewForm.isAnonymous = false
  formError.value = ''
  panel.value = 'review'
}
function submitReview() {
  if (actionBusy.value || uploading.value || !reviewTarget.value) return
  const rating = Number(reviewForm.rating)
  if (!Number.isInteger(rating) || rating < 1 || rating > 5) {
    formError.value = '请选择 1-5 星评分'
    return
  }
  formError.value = ''
  actionBusy.value = true
  const target = reviewTarget.value
  void run(async current => {
    try {
      await api.createOrderReview(orderNo.value, {
        orderItemId: target.id,
        rating,
        content: reviewForm.content.trim() || null,
        images: reviewForm.images.length ? [...reviewForm.images] : null,
        isAnonymous: reviewForm.isAnonymous,
      })
      if (!current()) return
      panel.value = 'none'
      uni.showToast({ title: '评价已提交', icon: 'success' })
      await load(current)
    } catch (e) {
      if (current()) formError.value = apiError(e, '提交评价失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}
function confirmReceipt() {
  if (actionBusy.value) return
  actionBusy.value = true
  void run(async current => {
    try {
      await api.completeOrder(orderNo.value)
      if (!current()) return
      uni.showToast({ title: '已确认收货', icon: 'success' })
      await load(current)
    } catch (e) {
      if (current()) error.value = apiError(e, '确认收货失败')
    } finally {
      actionBusy.value = false
    }
  }, true)
}

onLoad(query => {
  const raw = typeof query?.orderNo === 'string' ? query.orderNo.trim() : ''
  orderNo.value = raw ? decodeURIComponent(raw) : ''
})
</script>

<style scoped>
.page { padding: 24rpx 24rpx 140rpx; }
.card, .box { background: #fff; border-radius: 16rpx; padding: 24rpx; margin-bottom: 20rpx; }
.status { display: block; font-size: 34rpx; font-weight: 700; color: #0f766e; margin-bottom: 12rpx; }
.status-small { color: #0f766e; font-size: 24rpx; }
.meta { display: block; color: #475569; font-size: 26rpx; margin-bottom: 6rpx; }
.section-head, .row-between, .row-actions, .item-row, .qty-line, .evidence-row { display: flex; justify-content: space-between; align-items: center; gap: 12rpx; flex-wrap: wrap; }
.section-title { display: block; font-weight: 600; margin-bottom: 14rpx; }
.link { color: #0f766e; }
.item-row { padding: 12rpx 0; border-bottom: 1px solid #f1f5f9; }
.item-sub { display: block; color: #64748b; font-size: 24rpx; }
.reviewed { color: #64748b; font-size: 24rpx; }
.shipment, .after-sale, .mine-review { border: 1px solid #e2e8f0; border-radius: 12rpx; padding: 16rpx; margin-bottom: 14rpx; }
.parcel-items { display: flex; gap: 8rpx; flex-wrap: wrap; margin: 10rpx 0; }
.chip { background: #f1f5f9; border-radius: 8rpx; padding: 6rpx 10rpx; font-size: 22rpx; }
.tracks { margin-top: 10rpx; border-left: 2px solid #99f6e4; padding-left: 12rpx; }
.track-node { display: block; padding: 6rpx 0; }
.refund-result { color: #0f766e; font-size: 26rpx; margin: 6rpx 0; }
.drawer { position: fixed; left: 0; right: 0; top: 0; bottom: 0; background: rgba(15, 23, 42, 0.35); padding: 60rpx 24rpx; overflow: auto; }
.field { padding: 20rpx 0; border-bottom: 1px solid #e2e8f0; margin-bottom: 16rpx; }
.evidence-row { justify-content: flex-start; margin: 16rpx 0; }
.evidence-item { display: flex; align-items: center; gap: 8rpx; }
.evidence-img { width: 100rpx; height: 100rpx; border-radius: 8rpx; background: #f1f5f9; }
.as-log { padding: 10rpx 0; border-bottom: 1px solid #f1f5f9; }
.primary { background: #0f766e; color: #fff; }
.error { color: #b91c1c; padding: 12rpx 0; }
.footer-bar { position: fixed; left: 0; right: 0; bottom: 0; padding: 16rpx 24rpx; background: #fff; border-top: 1px solid #e2e8f0; }
.empty-tip { text-align: center; padding: 60rpx 0; color: #64748b; }
.pickup-qr { display: block; margin: 10rpx auto 20rpx; }
.pickup-refresh { margin: 0; }
.pickup-code { display: block; font-size: 32rpx; font-weight: 700; color: #0f766e; letter-spacing: 4rpx; margin-bottom: 8rpx; }
</style>

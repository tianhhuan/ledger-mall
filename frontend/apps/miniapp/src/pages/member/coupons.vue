<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view class="box row">
        <button size="mini" :disabled="busy" :class="{primary: !mine}" @tap="mine = false">领券中心</button>
        <button size="mini" :disabled="busy" :class="{primary: mine}" @tap="mine = true">我的优惠券</button>
      </view>
      <view v-if="error" class="error" @tap="reload">{{ error }} · 重试</view>
      <view v-if="busy" class="note">处理中…</view>
      <template v-if="mine">
        <view v-for="coupon in owned" :key="coupon.id" class="box">
          <view>{{ coupon.templateName }} · {{ benefit(coupon) }} · {{ statuses[coupon.status] }}</view>
          <view class="note">满 {{ formatCents(coupon.thresholdCents) }} · 至 {{ formatUtcDateTime(coupon.validTo) }}</view>
          <button v-if="selecting && coupon.status === 'AVAILABLE'" size="mini" :disabled="busy" @tap="choose(coupon.couponNo)">用于结算</button>
        </view>
      </template>
      <template v-else>
        <view v-for="item in templates" :key="item.id" class="box" :data-template="item.id">
          <view>{{ item.name }} · {{ benefit(item) }} · 满 {{ formatCents(item.thresholdCents) }}</view>
          <view class="note">至 {{ formatUtcDateTime(item.validTo) }} · 每人限领 {{ item.perMemberLimit }} 张</view>
          <button class="claim" size="mini" :disabled="busy || blocked(item)" @tap="claim(item)">{{ blocked(item) ? '暂不可领' : '领取' }}</button>
        </view>
        <button v-if="more" :disabled="busy" @tap="loadMore">加载更多</button>
      </template>
      <view v-if="!busy && !error && !(mine ? owned.length : templates.length)" class="note">暂无优惠券</view>
    </template>
  </view>
</template>
<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { formatCents, formatUtcDateTime } from '@ledgermall/api'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
import { returnSelection } from './selection'
type Template = Awaited<ReturnType<typeof api.templates>>['items'][number]
const templates = ref<Template[]>([])
const owned = ref<Awaited<ReturnType<typeof api.coupons>>['items']>([])
const statuses = { AVAILABLE: '可使用', LOCKED: '已锁定', USED: '已使用', EXPIRED: '已过期' }
const mine = ref(false)
const more = ref(false)
const selecting = ref(false)
let page = 0
onLoad(q => { mine.value = q?.mine === '1'; selecting.value = q?.select === '1' })
function reset() { templates.value = []; owned.value = []; page = 0; more.value = false }
async function load(current: () => boolean, next = 1) {
  const [res, coupons] = await Promise.all([api.templates(next), api.coupons()])
  if (!current()) return
  owned.value = coupons.items
  const merged = next === 1 ? res.items : [...templates.value, ...res.items]
  templates.value = [...new Map(merged.map(t => [t.id, t])).values()]
  page = res.page
  more.value = page * res.pageSize < res.total
}
const { signedIn, busy, error, reload, run } = useMemberPage(load, reset)
function loadMore() { void run(current => load(current, page + 1)) }
function benefit(item: Pick<Template, 'discountType' | 'discountValue'>) {
  return item.discountType === 'FIXED_AMOUNT' ? `减${formatCents(item.discountValue)}` : `减${formatCents(item.discountValue, { symbol: '' })}%`
}
function blocked(item: Template) {
  return item.status !== 'ACTIVE' || item.issuedQty >= item.totalQuota ||
    owned.value.filter(c => c.templateId === item.id).length >= item.perMemberLimit
}
function claim(item: Template) {
  if (blocked(item)) return
  void run(async current => {
    const coupon = await api.claim(item.id)
    if (!current()) return
    owned.value.unshift(coupon)
    item.issuedQty++
    mine.value = true
    uni.showToast({ title: '已领取', icon: 'success' })
  })
}
function choose(couponNo: string) { returnSelection({ couponNo }) }
</script>
<style scoped src="./member.css"></style>

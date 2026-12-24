<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-if="busy && !status" class="note">加载中…</view>
      <view v-else-if="error && !status" class="error" @tap="reload">{{ error }} · 重试</view>
      <template v-else-if="status">
        <view class="box">
          <view class="heading">每日签到</view>
          <view class="note" v-if="status.configured">
            业务日 {{ status.todayBusinessDate }}（{{ status.timezone }}）· 连续签到
            <text class="streak">{{ status.currentStreakDays }}</text> 天 · 周期第 {{ status.nextCycleDay }} 天
          </view>
          <button class="primary checkin-btn" :disabled="checkingIn || !status.configured || status.checkedInToday" @tap="doCheckin">
            {{ !status.configured ? '签到规则未配置' : status.checkedInToday ? '今日已签到' : `立即签到 +${status.todayBasePoints + status.todayBonusPoints}` }}
          </button>
          <view v-if="checkinError" class="error">{{ checkinError }}</view>
        </view>
        <view v-if="status.configured" class="box">
          <view class="section-title">签到日历</view>
          <view class="calendar">
            <view v-for="day in status.calendar" :key="day.businessDate" class="day" :class="{ checked: day.checkedIn, today: day.isToday }"
              :data-day="day.businessDate">
              <text>{{ day.businessDate.slice(5) }}</text>
              <text class="points">{{ day.checkedIn ? `+${day.points}` : '—' }}</text>
              <text v-if="day.isToday" class="today-label">今日</text>
            </view>
          </view>
        </view>
        <view class="box">
          <view class="section-title">签到历史</view>
          <view v-if="history.length === 0" class="note">暂无签到记录</view>
          <view v-for="item in history" :key="item.id" class="history-row" :data-history="item.businessDate">
            <text>{{ item.businessDate }} · 连续 {{ item.streakDays }} 天（第 {{ item.cycleDay }} 天）</text>
            <text class="points">+{{ item.totalPoints }} 积分</text>
          </view>
        </view>
      </template>
    </template>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api, type MiniappCheckinRecord, type MiniappCheckinStatus } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'

const status = ref<MiniappCheckinStatus | null>(null)
const history = ref<MiniappCheckinRecord[]>([])
const checkingIn = ref(false)
const checkinError = ref('')

async function load(current: () => boolean) {
  const [statusRes, historyRes] = await Promise.all([api.checkinStatus(), api.checkinHistory(1, 10)])
  if (!current()) return
  status.value = statusRes
  history.value = historyRes.items
}
const { signedIn, busy, error, reload } = useMemberPage(load, () => {
  status.value = null
  history.value = []
  checkinError.value = ''
})

async function doCheckin() {
  if (checkingIn.value || !status.value || !status.value.configured || status.value.checkedInToday) return
  checkingIn.value = true
  checkinError.value = ''
  try {
    const res = await api.checkin()
    status.value = res.status
    if (!res.idempotentReplay) uni.showToast({ title: `获得 ${res.record.totalPoints} 积分`, icon: 'success' })
    const historyRes = await api.checkinHistory(1, 10)
    history.value = historyRes.items
  } catch (e) {
    checkinError.value = e instanceof Error ? e.message : '签到失败，请重试'
  } finally {
    checkingIn.value = false
  }
}
</script>
<style scoped src="./member.css"></style>
<style scoped>
.calendar { display: flex; flex-wrap: wrap; gap: 10rpx; }
.day { width: 88rpx; border-radius: 10rpx; border: 1px solid #e2e8f0; padding: 8rpx; text-align: center; font-size: 20rpx; color: #64748b; }
.day.checked { border-color: #0f766e; background: #f0fdfa; color: #0f766e; }
.day.today { font-weight: 600; }
.points { display: block; font-weight: 600; }
.today-label { color: #0f766e; }
.history-row { display: flex; justify-content: space-between; padding: 8rpx 0; border-bottom: 1px solid #f1f5f9; font-size: 24rpx; }
</style>

<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-if="member" class="box">
        <image v-if="member.avatarUrl" :src="member.avatarUrl" style="width:100rpx;height:100rpx;border-radius:50%" />
        <view class="heading">{{ member.nickname }}</view>
        <view class="note">会员 {{ member.memberNo }} · {{ masked }}</view>
      </view>
      <view v-if="busy" class="note">处理中…</view>
      <view v-if="error" class="error" @tap="reload">{{ error }} · 重试</view>
      <view v-for="entry in entries" :key="entry.path" class="box" @tap="open(entry.path)">{{ entry.label }} ›</view>
      <button :disabled="busy" @tap="logout">退出登录</button>
    </template>
  </view>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
const baseEntries = [
  { label: '我的拼团', path: '/pages/group-buy/mine' }, { label: '拼团专区', path: '/pages/group-buy/index' },
  { label: '收货地址', path: 'addresses' }, { label: '我的收藏', path: 'favorites' },
  { label: '领券中心', path: 'coupons' }, { label: '我的优惠券', path: 'coupons?mine=1' },
  { label: '我的评价', path: 'reviews' },
]
const checkinAvailable = ref(false)
const entries = computed(() => checkinAvailable.value
  ? [...baseEntries, { label: '每日签到', path: 'checkin' }]
  : baseEntries)
const member = ref<Awaited<ReturnType<typeof api.currentMember>>>()
const masked = computed(() => member.value?.mobile.replace(/^(\d{3})\d+(\d{4})$/, '$1****$2'))
const { signedIn, busy, error, reload, run } = useMemberPage(async current => {
  const result = await api.currentMember()
  if (current()) member.value = result
  api.checkinStatus().then(() => { if (current()) checkinAvailable.value = true })
    .catch(() => { if (current()) checkinAvailable.value = false })
}, () => { member.value = undefined; checkinAvailable.value = false })
function open(path: string) { uni.navigateTo({ url: path.startsWith('/') ? path : '/pages/member/' + path }) }
function logout() {
  void run(async current => {
    try { await api.logout() } finally { if (current()) api.tokenStore.clear() }
  })
}
</script>
<style scoped src="./member.css"></style>

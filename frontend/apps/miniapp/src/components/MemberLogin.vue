<template>
  <view class="box">
    <view v-if="ticket">
      <view>绑定微信到会员账号（未注册手机号将创建会员）</view>
      <input v-model="mobile" placeholder="手机号" type="number" maxlength="11" />
      <input v-model="password" password placeholder="会员密码，至少 8 位" />
      <button :disabled="pending || !mobile || !password" @tap="login(true)">确认绑定</button>
    </view>
    <button class="login" :loading="pending" :disabled="pending" @tap="login(false)">{{ ticket ? '重新授权' : '微信登录后继续' }}</button>
    <view v-if="error">{{ error }}</view>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { miniappApi as api } from '../api/uniClient'
import { loginWithWechatMiniapp } from '../utils/wechatAuth'
const emit = defineEmits<{ ready: [] }>()
const ticket = ref('')
const mobile = ref('')
const password = ref('')
const error = ref('')
const pending = ref(false)
async function login(bind: boolean) {
  if (pending.value) return
  pending.value = true
  error.value = ''
  try {
    if (bind) {
      const res = await api.quickBindWechat({ bindTicket: ticket.value, mobile: String(mobile.value).trim(), password: password.value, channel: 'WEAPP' })
      if (!res.bound || !res.accessToken) throw new Error('绑定失败，请重新授权')
      api.tokenStore.setSession({ accessToken: res.accessToken, expiresAt: res.expiresIn ? Date.now() + res.expiresIn * 1000 : undefined })
    } else {
      const res = await loginWithWechatMiniapp()
      if (!res.bound) {
        ticket.value = res.bindTicket ?? ''
        if (!ticket.value) throw new Error('授权失败，请重试')
        return
      }
    }
    if (!api.tokenStore.getAccessToken()) throw new Error('无法保存登录状态，请检查存储空间')
    emit('ready')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '登录失败，请重试'
  } finally {
    password.value = ''
    pending.value = false
  }
}
</script>
<style scoped>
.box { padding: 32rpx; background: white; border-radius: 20rpx; }
input { padding: 24rpx 0; }
.login { background: #0f766e; color: white; margin-top: 20rpx; }
</style>

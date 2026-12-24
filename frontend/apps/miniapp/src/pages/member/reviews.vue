<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-if="busy" class="note">加载中…</view>
      <view v-else-if="error" class="error" @tap="reload">{{ error }} · 重试</view>
      <view v-for="item in items" :key="item.reviewNo" class="box" :data-review="item.reviewNo">
        <view class="heading">{{ item.spuTitle || item.skuName }} · {{ item.rating }} 星</view>
        <view class="note">{{ item.content || '无内容' }} · {{ item.status }}</view>
        <view v-if="item.images.length" class="row">
          <image v-for="url in item.images" :key="url" :src="url" class="thumb" />
        </view>
        <view v-if="item.merchantReply" class="note">商家回复：{{ item.merchantReply }}</view>
      </view>
      <view v-if="!busy && !error && !items.length" class="note">暂无评价</view>
      <button v-if="more && !busy" @tap="loadMore">加载更多</button>
    </template>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
const items = ref<Awaited<ReturnType<typeof api.listMyReviews>>['items']>([])
const more = ref(false)
let page = 0
async function load(current: () => boolean, next = 1) {
  const res = await api.listMyReviews({ page: next, pageSize: 20 })
  if (!current()) return
  const merged = next === 1 ? res.items : [...items.value, ...res.items]
  items.value = [...new Map(merged.map(r => [r.reviewNo, r])).values()]
  page = res.page
  more.value = page * res.pageSize < res.total
}
const { signedIn, busy, error, reload, run } = useMemberPage(load, () => { items.value = []; more.value = false; page = 0 })
function loadMore() { void run(current => load(current, page + 1)) }
</script>
<style scoped src="./member.css"></style>
<style scoped>.thumb { width: 100rpx; height: 100rpx; border-radius: 8rpx; }</style>

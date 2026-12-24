<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-for="item in items" :key="item.id" class="box">
        <view @tap="open(item.id)">{{ item.title }} ›</view>
        <view class="row">
          <text>{{ formatCents(item.minPriceCents ?? 0) }}</text>
          <button size="mini" :disabled="busy" @tap="remove(item.id)">取消收藏</button>
        </view>
      </view>
      <view v-if="busy" class="note">加载中…</view>
      <view v-else-if="error" class="error" @tap="reload">{{ error }} · 重试</view>
      <view v-else-if="!items.length" class="note">暂无收藏</view>
      <button v-else-if="more" @tap="loadMore">加载更多</button>
    </template>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { formatCents } from '@ledgermall/api'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
const items = ref<Awaited<ReturnType<typeof api.favorites>>['items']>([])
const more = ref(false)
let page = 0
async function load(current: () => boolean, next = 1) {
  const res = await api.favorites(next)
  if (!current()) return
  const merged = next === 1 ? res.items : [...items.value, ...res.items]
  items.value = [...new Map(merged.map(item => [item.id, item])).values()]
  page = res.page
  more.value = res.page * res.pageSize < res.total
}
const { signedIn, busy, error, reload, run } = useMemberPage(load, () => { items.value = []; more.value = false; page = 0 })
function loadMore() { void run(current => load(current, page + 1)) }
function remove(id: string) {
  void run(async current => {
    await api.favorite(id, false)
    if (current()) await load(current)
  })
}
function open(id: string) { uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(id)}` }) }
</script>
<style scoped src="./member.css"></style>

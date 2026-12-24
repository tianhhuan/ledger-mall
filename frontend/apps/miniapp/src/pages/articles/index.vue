<template>
  <view class="content">
    <view class="tabs">
      <text v-for="tab in tabs" :key="tab.kind" :class="{ active: kind === tab.kind }" @tap="switchKind(tab.kind)">{{ tab.name }}</text>
    </view>
    <view v-if="error" @tap="refresh">内容不可用或已下架，点击重试</view>
    <view v-else-if="item">
      <view class="title">{{ item.title }}</view>
      <view v-for="(block,i) in item.blocks" :key="i" class="block">
        <image v-if="block.tag === 'img'" :src="api.articleImage(block.url!)" mode="widthFix" />
        <text v-else-if="block.tag === 'a'" class="active" @tap="copy(block.url)">{{ block.text }}（复制链接）</text>
        <text v-else :class="block.tag">{{ block.text }}</text>
      </view>
      <view v-if="item.productUnavailable">关联商品已失效</view>
      <button v-else-if="item.spuId" class="product" @tap="openProduct">查看关联商品</button>
    </view>
    <view v-else-if="list">
      <scroll-view scroll-x class="categories">
        <text :class="{ active: !category }" @tap="filter('')">全部分类</text>
        <text v-for="c in list.categories" :key="c.id" :class="{ active: category === c.id }" @tap="filter(c.id)">{{ c.name }}</text>
      </scroll-view>
      <view v-for="a in list.items" :key="a.id" class="row" @tap="openArticle(a.id)">{{ a.title }} ›</view>
      <view v-if="!list.items.length">暂无内容</view>
      <view class="tabs"><button size="mini" :disabled="page === 1" @tap="load(page-1)">上一页</button>{{ page }}<button size="mini" :disabled="!list.hasMore" @tap="load(page+1)">下一页</button></view>
    </view>
    <view v-else>加载中…</view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad, onShow, onHide, onUnload } from '@dcloudio/uni-app'
import { miniappApi as api, type B2b2cComponents } from '../../api/uniClient'

type Article = B2b2cComponents['schemas']['MallArticle']
const tabs = [{ kind: 'NOTICE', name: '商城公告' }, { kind: 'ARTICLE', name: '精选文章' }, { kind: 'HELP', name: '帮助中心' }] as const
const kind = ref<Article['kind']>('NOTICE')
const page = ref(1)
const category = ref('')
const error = ref(false)
const item = ref<Article>()
const list = ref<B2b2cComponents['schemas']['MallArticlePage']>()
let id = ''
let sequence = 0
function clear() {
  sequence++
  list.value = item.value = undefined
}
async function load(target = 1) {
  clear()
  error.value = false
  const current = sequence
  try {
    if (id) {
      const detail = await api.getArticle(id)
      if (current === sequence) item.value = detail
    } else {
      const result = await api.listArticles({ kind: kind.value, page: target, categoryId: category.value || undefined })
      if (current === sequence) { list.value = result; page.value = target }
    }
  } catch { if (current === sequence) error.value = true }
}
function switchKind(value: Article['kind']) {
  id = ''
  kind.value = value
  filter('')
}
function filter(value?: string) { category.value = value ?? ''; void load() }
function refresh() { return load(page.value) }
function openArticle(articleId: string) { uni.navigateTo({ url: `/pages/articles/index?id=${articleId}&kind=${kind.value}` }) }
function openProduct() { if (item.value?.spuId) uni.navigateTo({ url: `/pages/product/detail?id=${item.value.spuId}` }) }
function copy(url?: string) { if (url) uni.setClipboardData({ data: url }) }
onLoad(query => {
  id = query?.id ?? ''
  kind.value = tabs.find(tab => tab.kind === query?.kind)?.kind ?? 'NOTICE'
})
onShow(refresh)
onHide(clear)
onUnload(clear)
</script>

<style scoped>
.content { padding: 32rpx; color: #142235; background: #fff; min-height: 90vh; }
.tabs { display: flex; justify-content: space-between; align-items: center; padding: 24rpx 0; }
.categories { white-space: nowrap; padding: 24rpx 0; font-size: 26rpx; }
.categories text { margin-right: 28rpx; }
.active { color: #07694b; font-weight: bold; }
.row { padding: 28rpx 0; border-bottom: 1px solid #eee; }
.title { font-size: 40rpx; font-weight: bold; margin: 32rpx 0; }
.block { line-height: 1.75; white-space: pre-wrap; word-break: break-all; margin-bottom: 24rpx; }
.block image { width: 100%; }
.strong,.h2 { font-weight: bold; }
.h2 { font-size: 36rpx; }
</style>

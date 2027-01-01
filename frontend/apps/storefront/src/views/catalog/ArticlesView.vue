<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { safeHttpUrl, type B2b2cComponents } from '@ledgermall/api'
import { getStorefrontApi } from '@/stores/auth'

type Article = B2b2cComponents['schemas']['MallArticle']
const api = getStorefrontApi()
const route = useRoute()
const kinds = { NOTICE: '商城公告', ARTICLE: '精选文章', HELP: '帮助中心' }
const kind = ref<Article['kind']>('NOTICE')
const categoryId = ref('')
const page = ref(1)
const list = ref<B2b2cComponents['schemas']['MallArticlePage']>()
const detail = ref<Article>()
const error = ref(false)
let sequence = 0
function clear() {
  sequence++
  list.value = detail.value = undefined
}
async function load(target = 1) {
  clear()
  const seq = sequence
  error.value = false
  try {
    if (route.params.id) {
      const item = await api.getArticle(String(route.params.id))
      if (seq === sequence) detail.value = item
    } else {
      const result = await api.listArticles({ kind: kind.value, categoryId: categoryId.value || undefined, page: target })
      if (seq === sequence) { list.value = result; page.value = target }
    }
  } catch { if (seq === sequence) error.value = true }
}
watch(() => route.fullPath, () => {
  const k = String(route.query.kind)
  kind.value = k === 'HELP' || k === 'ARTICLE' ? k : 'NOTICE'
  categoryId.value = ''
  void load()
}, { immediate: true })
function refresh() { void load(page.value) }
onMounted(() => {
  window.addEventListener('pagehide', clear)
  window.addEventListener('pageshow', refresh)
})
onUnmounted(() => {
  clear()
  window.removeEventListener('pagehide', clear)
  window.removeEventListener('pageshow', refresh)
})
</script>

<template>
  <main class="mx-auto max-w-3xl space-y-5 rounded-2xl border bg-card p-5">
    <nav class="flex flex-wrap gap-5 text-sm">
      <RouterLink v-for="(label,key) in kinds" :key="key" :class="{ 'font-bold text-primary': kind === key }" :to="`/articles?kind=${key}`">{{ label }}</RouterLink>
    </nav>
    <div v-if="error" role="alert">内容不可用或已下架。<button @click="refresh">重试</button></div>
    <article v-else-if="detail" class="space-y-4 whitespace-pre-wrap break-words">
      <h1 class="text-2xl font-bold">{{ detail.title }}</h1>
      <template v-for="(b,i) in detail.blocks" :key="i">
        <img v-if="b.tag === 'img' && safeHttpUrl(b.url)" :src="safeHttpUrl(b.url)" :alt="b.text" class="max-w-full rounded-lg" />
        <a v-else-if="b.tag === 'a' && safeHttpUrl(b.url)" :href="safeHttpUrl(b.url)" target="_blank" rel="noopener noreferrer" class="block text-primary underline">{{ b.text }}</a>
        <p v-else-if="b.tag === 'a'">{{ b.text }}</p>
        <h2 v-else-if="b.tag === 'h2'" class="text-lg font-bold">{{ b.text }}</h2>
        <strong v-else-if="b.tag === 'strong'" class="block">{{ b.text }}</strong>
        <p v-else>{{ b.text }}</p>
      </template>
      <p v-if="detail.productUnavailable">关联商品已失效</p>
      <RouterLink v-else-if="detail.spuId" data-testid="article-product" class="block text-primary" :to="`/products/${detail.spuId}`">查看关联商品 →</RouterLink>
    </article>
    <section v-else-if="list" class="space-y-4">
      <select v-model="categoryId" class="rounded border p-2" aria-label="按分类筛选" @change="load()">
        <option value="">全部分类</option><option v-for="c in list.categories" :key="c.id" :value="c.id">{{ c.name }}</option>
      </select>
      <RouterLink v-for="a in list.items" :key="a.id" data-testid="article-link" class="block border-b py-3" :to="`/articles/${a.id}?kind=${kind}`">{{ a.title }}</RouterLink>
      <p v-if="!list.items.length">暂无内容</p>
      <div class="flex justify-between"><button :disabled="page === 1" @click="load(page-1)">上一页</button>{{ page }}<button :disabled="!list.hasMore" @click="load(page+1)">下一页</button></div>
    </section>
    <p v-else>加载中…</p>
  </main>
</template>

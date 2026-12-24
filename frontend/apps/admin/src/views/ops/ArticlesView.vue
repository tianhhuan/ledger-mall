<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Button, MediaPicker } from '@ledgermall/ui'
import type { B2b2cComponents } from '@ledgermall/api'
import { getAdminApi, useAuthStore } from '@/stores/auth'

type Schema = B2b2cComponents['schemas']
type Article = Schema['MallArticle']
const api = getAdminApi()
const auth = useAuthStore()
const kinds = { ARTICLE: '文章', NOTICE: '商城公告', HELP: '帮助中心' }
const statuses = { DRAFT: '草稿', PUBLISHED: '已发布', OFFLINE: '已下架' }
const tags = { p: '段落', h2: '标题', strong: '强调', a: '链接', img: '图片' }
const data = ref<Schema['MallArticlePage']>({ items: [], categories: [], hasMore: false })
const page = ref(1)
const busy = ref(false)
const error = ref('')
const category = ref<Schema['MallArticleCategory']>({ name: '' })
const draft = ref<Schema['MallArticleDraft']>(blank())
function blank(): Schema['MallArticleDraft'] {
  return { title: '', kind: 'ARTICLE', categoryId: data.value.categories[0]?.id ?? '', blocks: [{ tag: 'p', text: '' }] }
}
async function run(action?: () => Promise<unknown>, target = 1) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await action?.()
    data.value = await api.listArticles(target)
    page.value = target
    if (!data.value.categories.some(c => c.id === draft.value.categoryId)) draft.value.categoryId = data.value.categories[0]?.id ?? ''
  } catch (e) { error.value = e instanceof Error ? e.message : '操作失败，请刷新重试' }
  finally { busy.value = false }
}
function edit({ id, version, title, kind, categoryId, spuId, blocks }: Article) {
  draft.value = { id, version, title, kind, categoryId, spuId, blocks: blocks.map(b => ({ ...b })) }
}
function save() {
  void run(async () => {
    const d = draft.value
    await api.saveArticle({ ...d, spuId: d.spuId?.trim() || undefined })
    draft.value = blank()
  })
}
function saveCategory() {
  void run(async () => {
    await api.saveArticleCategory(category.value)
    category.value = { name: '' }
  })
}
function change(a: Article) {
  void run(() => api.changeArticleStatus(a.id, a.version, a.status === 'PUBLISHED' ? 'OFFLINE' : 'PUBLISHED'))
}
onMounted(() => run())
</script>

<template>
  <main class="space-y-5">
    <h1 class="text-xl font-semibold">文章、公告与帮助</h1>
    <p v-if="error" role="alert" class="text-danger">{{ error }}</p>
    <fieldset :disabled="busy" class="space-y-5">
      <template v-if="auth.hasPermission('mall:ops-config:write')">
        <section class="space-y-3 rounded-xl border bg-card p-4">
          <h2 class="font-medium">内容分类</h2>
          <div class="flex flex-wrap gap-2">
            <span v-for="c in data.categories" :key="c.id" class="rounded border px-2 py-1 text-sm">
              {{ c.name }} <button @click="category = { ...c }">改名</button>
              <button class="text-danger" @click="run(() => api.deleteArticleCategory(c.id!))">删除</button>
            </span>
          </div>
          <input v-model="category.name" placeholder="分类名称" maxlength="60" />
          <Button size="sm" :disabled="!category.name.trim()" data-testid="category-save" @click="saveCategory">{{ category.id ? '保存改名' : '新增分类' }}</Button>
          <button v-if="category.id" @click="category = { name: '' }">取消</button>
        </section>
        <section class="space-y-3 rounded-xl border bg-card p-4">
          <h2 class="font-medium">{{ draft.id ? `编辑 #${draft.id}` : '新建图文' }}</h2>
          <div class="flex flex-wrap gap-2">
            <input v-model="draft.title" placeholder="内容标题" maxlength="120" />
            <select v-model="draft.kind" aria-label="内容类型"><option v-for="(label,key) in kinds" :key="key" :value="key">{{ label }}</option></select>
            <select v-model="draft.categoryId" aria-label="分类"><option value="" disabled>请先添加分类</option><option v-for="c in data.categories" :key="c.id" :value="c.id">{{ c.name }}</option></select>
            <input v-model="draft.spuId" placeholder="关联商品 ID（可选）" />
          </div>
          <div v-for="(block,i) in draft.blocks" :key="i" class="space-y-2 rounded-lg border p-3">
            <select v-model="block.tag" aria-label="段落类型" @change="delete block.url"><option v-for="(label,key) in tags" :key="key" :value="key">{{ label }}</option></select>
            <button v-if="draft.blocks.length > 1" class="text-xs text-danger" @click="draft.blocks.splice(i,1)">移除本段</button>
            <textarea v-model="block.text" maxlength="2000" class="block w-full" :placeholder="block.tag === 'img' ? '图片说明' : '正文内容'" />
            <input v-if="block.tag === 'a'" v-model="block.url" placeholder="https://" />
            <MediaPicker v-if="block.tag === 'img'" :api="api" :model-value="block.url ?? ''" @update:model-value="block.url = $event" />
          </div>
          <div class="flex gap-2">
            <Button variant="outline" :disabled="draft.blocks.length >= 60" @click="draft.blocks.push({ tag: 'p', text: '' })">添加段落</Button>
            <Button data-testid="draft-save" :disabled="!draft.categoryId || !draft.title.trim()" @click="save">保存草稿</Button>
            <Button variant="ghost" @click="draft = blank()">清空</Button>
          </div>
        </section>
      </template>
      <div class="flex items-center gap-3"><h2 class="font-medium">全部内容</h2><button @click="run(undefined,page)">刷新</button></div>
      <div v-for="a in data.items" :key="a.id" class="flex flex-wrap items-center gap-3 border-b pb-3 text-sm">
        <span>{{ kinds[a.kind] }} · {{ statuses[a.status] }}</span><strong class="flex-1">{{ a.title }}</strong>
        <span v-if="a.productUnavailable">关联商品不可用</span>
        <template v-if="auth.hasPermission('mall:ops-config:write')">
          <Button v-if="a.status !== 'PUBLISHED'" size="sm" variant="outline" @click="edit(a)">编辑</Button>
          <Button size="sm" data-testid="article-change" @click="change(a)">{{ a.status === 'PUBLISHED' ? '下架' : '发布' }}</Button>
        </template>
      </div>
      <div class="flex gap-3"><button :disabled="page === 1" @click="run(undefined,page-1)">上一页</button>{{ page }}<button :disabled="!data.hasMore" @click="run(undefined,page+1)">下一页</button></div>
    </fieldset>
  </main>
</template>

<style scoped>
input,select,textarea { padding: .5rem; border: 1px solid var(--border, #ddd); border-radius:.5rem; font-size:.875rem; margin-right:.5rem; background:transparent }
button:disabled { opacity:.5 }
</style>

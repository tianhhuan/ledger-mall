<script setup lang="ts">
import { ref } from 'vue'
import type { MediaLibraryApi, MediaPage } from '@ledgermall/api'
import { Button } from '../ui/button'

const props = defineProps<{ api: MediaLibraryApi; modelValue: string }>()
const emit = defineEmits<{ 'update:modelValue': [url: string] }>()
type Asset = MediaPage['items'][number]
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const category = ref('')
const keyword = ref('')
const page = ref(1)
const results = ref<MediaPage>({ items: [], categories: [], hasMore: false })
const preview = ref<Asset>()
const editCategory = ref('')
const deleting = ref(false)

async function run(operation: () => Promise<void>) {
  if (busy.value) return
  error.value = ''
  busy.value = true
  try { await operation() }
  catch (e) { error.value = e instanceof Error ? e.message : '素材操作失败，请重试' }
  finally { busy.value = false }
}
function inspect(asset?: Asset) {
  preview.value = asset
  editCategory.value = asset?.category ?? ''
  deleting.value = false
}
async function load(target = 1) {
  inspect()
  const data = await props.api.listMedia({ page: target, category: category.value || undefined, keyword: keyword.value.trim() || undefined })
  results.value = data
  page.value = target
}
function toggle() {
  opened.value = !opened.value
  if (opened.value) void run(() => load())
}
function select(url: string) {
  emit('update:modelValue', url)
  opened.value = false
  inspect()
}
function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  void run(async () => {
    const confirmed = await props.api.uploadImage(file)
    category.value = keyword.value = ''
    await load()
    inspect(results.value.items.find(item => item.id === confirmed.id))
  })
}
function saveCategory(asset: Asset) {
  void run(async () => {
    await props.api.categorizeMedia(asset.id, editCategory.value.trim())
    category.value = ''
    await load()
  })
}
function remove(asset: Asset) {
  void run(async () => {
    await props.api.deleteMedia(asset.id)
    if (props.modelValue === asset.url) emit('update:modelValue', '')
    category.value = ''
    await load()
  })
}
</script>

<template>
  <section class="space-y-2 text-xs" aria-label="图片素材">
    <div class="flex items-center gap-2">
      <img v-if="modelValue" data-testid="media-current" :src="modelValue" alt="已选图片" class="size-12 rounded border object-contain" />
      <Button type="button" size="sm" variant="outline" data-testid="media-open" :disabled="busy" @click="toggle">
        {{ opened ? '收起素材库' : '从素材库选择图片' }}
      </Button>
      <Button v-if="modelValue" type="button" size="sm" variant="ghost" :disabled="busy" @click="select('')">清除</Button>
    </div>
    <fieldset v-if="opened" :disabled="busy" class="max-h-96 min-w-0 space-y-2 overflow-auto rounded-lg border bg-background p-3">
      <div class="flex flex-wrap gap-2">
        <input v-model="keyword" placeholder="搜索文件名" maxlength="100" class="w-32 rounded border p-1" @keydown.enter.prevent="run(() => load())" />
        <select v-model="category" aria-label="素材分类" class="max-w-36 rounded border" @change="run(() => load())">
          <option value="">全部分类</option>
          <option v-for="name in results.categories" :key="name">{{ name }}</option>
        </select>
        <Button type="button" size="sm" variant="outline" @click="run(() => load())">搜索</Button>
      </div>
      <label class="block text-muted-foreground">上传公开图片（最多 5 MB，勿上传私有附件）
        <input class="block w-full py-1" data-testid="media-upload" type="file" accept="image/jpeg,image/png,image/webp,image/gif" @change="upload" />
      </label>
      <p v-if="error" role="alert" class="text-danger">{{ error }}</p>
      <p v-if="busy">处理中…</p>
      <p v-else-if="!results.items.length && !error">暂无匹配素材</p>
      <div class="grid grid-cols-3 gap-2 sm:grid-cols-4">
        <button v-for="item in results.items" :key="item.id" type="button" data-testid="media-item" class="min-w-0 rounded border p-1 hover:border-primary" @click="inspect(item)">
          <img class="h-16 w-full object-contain" :src="item.url" :alt="item.fileName" />
          <span class="block truncate">{{ item.fileName }}</span>
        </button>
      </div>
      <div v-if="preview" class="space-y-2 rounded border p-2">
        <img class="max-h-44 w-full object-contain" :src="preview.url" :alt="preview.fileName" />
        <p class="break-all">#{{ preview.id }} · {{ preview.fileName }} · 已引用 {{ preview.references }} 次</p>
        <div class="flex flex-wrap gap-2">
          <input v-model="editCategory" aria-label="修改分类" maxlength="64" class="w-28 rounded border p-1" />
          <Button type="button" size="sm" variant="outline" :disabled="!editCategory.trim()" @click="saveCategory(preview)">保存分类</Button>
          <Button type="button" size="sm" data-testid="media-select" @click="select(preview.url)">选择图片</Button>
          <Button type="button" size="sm" variant="ghost" data-testid="media-delete" :disabled="preview.references > 0" @click="deleting ? remove(preview) : deleting = true">{{ deleting ? '确认删除' : '删除' }}</Button>
        </div>
      </div>
      <div v-if="page > 1 || results.hasMore" class="flex items-center justify-between">
        <button type="button" :disabled="page === 1" @click="run(() => load(page - 1))">上一页</button>
        {{ page }}
        <button type="button" :disabled="!results.hasMore" @click="run(() => load(page + 1))">下一页</button>
      </div>
    </fieldset>
  </section>
</template>

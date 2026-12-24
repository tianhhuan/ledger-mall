<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Button, MediaPicker } from '@ledgermall/ui'
import type { B2b2cComponents } from '@ledgermall/api'
import {
  LAYOUT_COMPONENT_META,
  LAYOUT_TARGET_LABELS,
  layoutComponentMeta,
  validateLayoutDocument,
  type MallLayoutComponent,
  type MallLayoutDocument,
  type MallLayoutItem,
  type MallLayoutState,
} from '@ledgermall/api'
import { getAdminApi, useAuthStore } from '@/stores/auth'

type Schema = B2b2cComponents['schemas']
type HistoryEntry = MallLayoutState['history'][number]
type MediaPage = Awaited<ReturnType<typeof api.listMedia>>

const api = getAdminApi()
const auth = useAuthStore()

const state = ref<MallLayoutState | null>(null)
const document = ref<MallLayoutDocument>({ schemaVersion: 1, components: [] })
const mediaMap = ref<Record<string, string>>({})
const pickerQuery = ref<{ page: number; keyword: string }>({ page: 1, keyword: '' })
const pickerResults = ref<MediaPage>({ items: [], categories: [], hasMore: false })
const pickerTarget = ref<{ component: number; item: number } | null>(null)
const pickerOpen = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const previewHtml = ref('')
let initialized = false

const canWrite = computed(() => auth.hasPermission('mall:ops-config:write'))
const draftVersion = computed(() => state.value?.draft.version ?? 0)
const liveVersion = computed(() => state.value?.liveVersion ?? 0)
const validationErrors = computed(() => validateLayoutDocument(document.value))

function blankComponent(type: MallLayoutComponent['type']): MallLayoutComponent {
  return {
    type,
    title: layoutComponentMeta(type).label,
    items: layoutComponentMeta(type).search ? [] : [{ label: '入口', target: 'PRODUCT', targetId: '1' }],
  }
}

function blankDocument(): MallLayoutDocument {
  return { schemaVersion: 1, components: [blankComponent('NAV'), blankComponent('SEARCH')] }
}

async function run(action?: () => Promise<unknown>, message?: string) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await action?.()
    state.value = await api.getHomeLayout()
    const draft = state.value.draft
    if (draft.document) {
      document.value = JSON.parse(JSON.stringify(draft.document)) as MallLayoutDocument
    } else if (!initialized) {
      document.value = blankDocument()
    }
    initialized = true
    mediaMap.value = { ...mediaMap.value, ...Object.fromEntries(Object.entries(draft.images ?? {})) }
    if (message) notice.value = message
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败，请刷新重试'
  } finally {
    busy.value = false
  }
}

function addComponent(type: MallLayoutComponent['type']) {
  if (document.value.components.length >= 30) return
  document.value.components.push(blankComponent(type))
}

function removeComponent(index: number) {
  document.value.components.splice(index, 1)
}

function moveComponent(index: number, delta: number) {
  const next = index + delta
  if (next < 0 || next >= document.value.components.length) return
  const components = document.value.components
  const [moved] = components.splice(index, 1)
  components.splice(next, 0, moved)
}

let dragIndex = -1
function onDragStart(index: number, event: DragEvent) {
  dragIndex = index
  event.dataTransfer?.setData('text/plain', String(index))
}
function onDrop(index: number, event: DragEvent) {
  event.preventDefault()
  if (dragIndex < 0 || dragIndex === index) return
  const components = document.value.components
  const [moved] = components.splice(dragIndex, 1)
  components.splice(index, 0, moved)
  dragIndex = -1
}
function onDragOver(event: DragEvent) {
  event.preventDefault()
}

function addItem(component: MallLayoutComponent) {
  if (!component.items || component.items.length >= 20) return
  component.items.push({ label: '入口', target: 'PRODUCT', targetId: '1' })
}

function removeItem(component: MallLayoutComponent, index: number) {
  component.items?.splice(index, 1)
}

function convertType(component: MallLayoutComponent, event: Event) {
  const type = (event.target as HTMLSelectElement).value as MallLayoutComponent['type']
  const meta = layoutComponentMeta(type)
  component.type = type
  if (meta.search) component.items = []
  else if (!component.items || component.items.length === 0) component.items = [{ label: '入口', target: 'PRODUCT', targetId: '1' }]
  if (!meta.image) {
    for (const item of component.items ?? []) delete item.assetId
  }
}

async function saveDraft() {
  if (validationErrors.value.length > 0) return
  await run(async () => {
    const saved = await api.saveHomeLayout({ version: draftVersion.value, document: document.value })
    mediaMap.value = { ...mediaMap.value, ...saved.images }
  }, '草稿已保存')
}

async function publish() {
  if (validationErrors.value.length > 0) return
  await run(async () => {
    // Saving bumps the draft version; publish the returned revision, not the stale one.
    const saved = await api.saveHomeLayout({ version: draftVersion.value, document: document.value })
    await api.publishHomeLayout({ version: saved.version, liveVersion: liveVersion.value })
  }, '已发布新版首页')
}

async function rollback(entry: HistoryEntry) {
  await run(
    () => api.publishHomeLayout({ version: draftVersion.value, liveVersion: liveVersion.value, restoreVersion: entry.version }),
    `已回滚到版本 ${entry.version}`,
  )
}

async function openPreview() {
  pickerOpen.value = false
  await run(async () => {
    const ticket = await api.issueLayoutTicket(draftVersion.value)
    previewHtml.value = ticket.ticket
  }, '预览凭证已签发（5 分钟内有效）')
}

async function openPicker(component: number, item: number) {
  pickerTarget.value = { component, item }
  pickerOpen.value = true
  await loadLibrary(1)
}

async function loadLibrary(target: number) {
  pickerQuery.value = { page: target, keyword: pickerQuery.value.keyword }
  pickerResults.value = await api.listMedia({
    page: target,
    keyword: pickerQuery.value.keyword.trim() || undefined,
  })
}

function chooseAsset(assetId: string, url: string) {
  const target = pickerTarget.value
  if (target) {
    const item = document.value.components[target.component]?.items?.[target.item]
    if (item) {
      item.assetId = assetId
      mediaMap.value[assetId] = url
    }
  }
  pickerOpen.value = false
  pickerTarget.value = null
}

function assetUrl(item: MallLayoutItem): string | undefined {
  return item.assetId ? mediaMap.value[item.assetId] : undefined
}

function itemTargetLabel(item: MallLayoutItem): string {
  return LAYOUT_TARGET_LABELS[item.target ?? 'SEARCH']
}

onMounted(() => run())
</script>

<template>
  <main class="space-y-5">
    <h1 class="text-xl font-semibold">首页装修</h1>
    <p v-if="error" role="alert" class="text-danger" data-testid="layout-error">{{ error }}</p>
    <p v-else-if="notice" class="text-sm text-muted-foreground" data-testid="layout-notice">{{ notice }}</p>

    <template v-if="state">
      <div class="flex flex-wrap items-center gap-3 text-sm" data-testid="layout-meta">
        <span>草稿版本 <strong>{{ draftVersion }}</strong></span>
        <span>线上版本 <strong>{{ liveVersion }}</strong></span>
        <span v-if="liveVersion === 0" class="text-muted-foreground">未发布，线上沿用运营位回退</span>
      </div>

      <fieldset v-if="canWrite" :disabled="busy" class="space-y-5">
        <section class="space-y-3 rounded-xl border bg-card p-4">
          <div class="flex flex-wrap items-center gap-2">
            <h2 class="font-medium">组件编排（拖拽或按钮排序）</h2>
            <select aria-label="新增组件" data-testid="layout-add-select" @change="addComponent(($event.target as HTMLSelectElement).value as MallLayoutComponent['type']); ($event.target as HTMLSelectElement).value = ''">
              <option value="" disabled>添加组件…</option>
              <option v-for="meta in LAYOUT_COMPONENT_META" :key="meta.type" :value="meta.type">{{ meta.label }}</option>
            </select>
          </div>
          <p v-if="validationErrors.length > 0" role="alert" class="text-sm text-danger" data-testid="layout-validation">
            {{ validationErrors[0] }}<template v-if="validationErrors.length > 1"> 等 {{ validationErrors.length }} 个问题</template>
          </p>
          <div
            v-for="(component, ci) in document.components"
            :key="ci"
            class="space-y-2 rounded-lg border p-3"
            draggable="true"
            data-testid="layout-component"
            @dragstart="onDragStart(ci, $event)"
            @drop="onDrop(ci, $event)"
            @dragover="onDragOver"
          >
            <div class="flex flex-wrap items-center gap-2">
              <span class="cursor-grab select-none text-muted-foreground" title="拖拽排序">⠿</span>
              <select :aria-label="`组件 ${ci + 1} 类型`" :value="component.type" @change="convertType(component, $event)">
                <option v-for="meta in LAYOUT_COMPONENT_META" :key="meta.type" :value="meta.type">{{ meta.label }}</option>
              </select>
              <input v-model="component.title" placeholder="组件标题" maxlength="120" :aria-label="`组件 ${ci + 1} 标题`" />
              <button type="button" :aria-label="`上移组件 ${ci + 1}`" @click="moveComponent(ci, -1)">↑</button>
              <button type="button" :aria-label="`下移组件 ${ci + 1}`" @click="moveComponent(ci, 1)">↓</button>
              <button type="button" class="text-danger" :data-testid="`layout-remove-${ci}`" @click="removeComponent(ci)">移除组件</button>
            </div>
            <div v-if="!layoutComponentMeta(component.type).search" class="space-y-2">
              <div v-for="(item, ii) in component.items" :key="ii" class="flex flex-wrap items-center gap-2 rounded border p-2 text-sm">
                <input v-model="item.label" placeholder="名称" maxlength="120" :aria-label="`组件 ${ci + 1} 项 ${ii + 1} 名称`" />
                <select v-model="item.target" :aria-label="`组件 ${ci + 1} 项 ${ii + 1} 跳转`">
                  <option v-for="(label, key) in LAYOUT_TARGET_LABELS" :key="key" :value="key">{{ label }}</option>
                </select>
                <input
                  v-if="item.target !== 'SEARCH'"
                  v-model="item.targetId"
                  placeholder="目标 ID"
                  :aria-label="`组件 ${ci + 1} 项 ${ii + 1} 目标ID`"
                />
                <template v-if="layoutComponentMeta(component.type).image">
                  <MediaPicker :api="api" :model-value="assetUrl(item) ?? ''" @update:model-value="(url: string) => { const found = Object.entries(mediaMap).find(([, u]) => u === url); if (found) item.assetId = found[0]; else void openPicker(ci, ii) }" />
                  <button type="button" :data-testid="`layout-pick-${ci}-${ii}`" @click="openPicker(ci, ii)">选素材ID</button>
                </template>
                <button type="button" class="text-xs text-danger" @click="removeItem(component, ii)">移除</button>
              </div>
              <Button type="button" size="sm" variant="outline" :data-testid="`layout-add-item-${ci}`" @click="addItem(component)">添加跳转项</Button>
            </div>
            <p v-else class="text-xs text-muted-foreground">搜索组件提供站内搜索入口，不包含跳转项。</p>
          </div>
          <div class="flex flex-wrap gap-2">
            <Button data-testid="layout-save" :disabled="validationErrors.length > 0" @click="saveDraft">保存草稿</Button>
            <Button variant="outline" data-testid="layout-preview" :disabled="validationErrors.length > 0 || draftVersion === 0" @click="openPreview">签发预览凭证</Button>
            <Button variant="default" data-testid="layout-publish" :disabled="validationErrors.length > 0" @click="publish">发布线上</Button>
          </div>
        </section>
      </fieldset>

      <section v-if="canWrite" class="space-y-2 rounded-xl border bg-card p-4">
        <h2 class="font-medium">发布与回滚历史</h2>
        <p v-if="(state.history ?? []).length === 0" class="text-sm text-muted-foreground">暂无发布记录</p>
        <div v-for="entry in state.history" :key="entry.version" class="flex flex-wrap items-center gap-3 border-b pb-2 text-sm" data-testid="layout-history-entry">
          <strong>v{{ entry.version }}</strong>
          <span>{{ entry.action === 'PUBLISH' ? '发布' : '回滚' }}</span>
          <span class="text-muted-foreground">来源 v{{ entry.sourceVersion }} · 操作者 {{ entry.operatorId }} · {{ entry.createdAt }}</span>
          <Button size="sm" variant="outline" :data-testid="`layout-rollback-${entry.version}`" @click="rollback(entry)">回滚到此版本</Button>
        </div>
      </section>

      <section v-if="canWrite && previewHtml" class="space-y-2 rounded-xl border bg-card p-4">
        <h2 class="font-medium">草稿预览凭证</h2>
        <p class="text-sm text-muted-foreground">
          在「首页装修预览」中提交以下凭证即可查看草稿（{{ draftVersion ? `当前草稿 v${draftVersion}` : '' }}，5 分钟有效）：
          <code class="mx-1 rounded bg-muted px-2 py-0.5" data-testid="layout-preview-ticket">{{ previewHtml }}</code>
        </p>
      </section>
    </template>

    <section v-if="pickerOpen" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50" @click.self="pickerOpen = false">
      <div class="max-h-[80vh] w-[640px] max-w-[92vw] overflow-auto rounded-xl border bg-card p-4" data-testid="layout-asset-picker">
        <div class="mb-3 flex items-center justify-between">
          <h2 class="font-medium">选择素材库图片</h2>
          <button type="button" @click="pickerOpen = false">关闭</button>
        </div>
        <div class="mb-3 flex gap-2">
          <input v-model="pickerQuery.keyword" placeholder="文件名搜索" @keyup.enter="loadLibrary(1)" />
          <Button size="sm" variant="outline" @click="loadLibrary(1)">搜索</Button>
        </div>
        <div class="grid grid-cols-3 gap-2">
          <button
            v-for="asset in pickerResults.items"
            :key="asset.id"
            type="button"
            class="rounded border p-2 text-left text-xs"
            :data-testid="`layout-asset-${asset.id}`"
            @click="chooseAsset(asset.id, asset.url)"
          >
            <img :src="asset.url" :alt="asset.fileName" class="mb-1 h-20 w-full object-cover" />
            <span class="block truncate">#{{ asset.id }} {{ asset.fileName }}</span>
          </button>
        </div>
        <p v-if="pickerResults.items.length === 0" class="py-4 text-center text-sm text-muted-foreground">素材库暂无图片，请先在素材库上传</p>
        <div class="mt-3 flex items-center justify-between text-xs">
          <button type="button" :disabled="pickerQuery.page <= 1" @click="loadLibrary(pickerQuery.page - 1)">上一页</button>
          <span>第 {{ pickerQuery.page }} 页</span>
          <button type="button" :disabled="!pickerResults.hasMore" @click="loadLibrary(pickerQuery.page + 1)">下一页</button>
        </div>
      </div>
    </section>
  </main>
</template>

<style scoped>
input,select { padding: .4rem .5rem; border: 1px solid var(--border, #ddd); border-radius: .5rem; font-size: .875rem; background: transparent }
button:disabled { opacity: .5 }
</style>

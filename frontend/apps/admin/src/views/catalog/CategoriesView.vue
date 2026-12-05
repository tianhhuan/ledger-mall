<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { FolderTree, Pencil, Plus, Power, RefreshCw } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  Select,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { CategoryView } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

interface FlattenedCategoryRow extends CategoryView {
  depth: number
  childCount: number
}

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const categories = shallowRef<CategoryView[]>([])

const canWrite = computed(() => auth.hasPermission('mall:category:write'))

const createOpen = ref(false)
const createError = ref('')
const createForm = reactive({
  parentId: '0',
  categoryCode: '',
  name: '',
  sortOrder: '0',
})

const editOpen = ref(false)
const editError = ref('')
const editingCategory = ref<CategoryView | null>(null)
const editForm = reactive({
  name: '',
  sortOrder: '0',
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
})

const treeRows = computed<FlattenedCategoryRow[]>(() => {
  const byParent = new Map<string, CategoryView[]>()
  for (const item of categories.value) {
    const bucket = byParent.get(item.parentId) ?? []
    bucket.push(item)
    byParent.set(item.parentId, bucket)
  }
  for (const bucket of byParent.values()) {
    bucket.sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))
  }

  const flattened: FlattenedCategoryRow[] = []
  const visited = new Set<string>()

  function walk(parentId: string, depth: number) {
    const children = byParent.get(parentId) ?? []
    for (const node of children) {
      if (visited.has(node.id)) continue
      visited.add(node.id)
      const directChildren = byParent.get(node.id) ?? []
      flattened.push({
        ...node,
        depth,
        childCount: directChildren.length,
      })
      walk(node.id, depth + 1)
    }
  }

  walk('0', 0)

  for (const node of categories.value) {
    if (!visited.has(node.id)) {
      flattened.push({
        ...node,
        depth: Math.max(0, node.level - 1),
        childCount: (byParent.get(node.id) ?? []).length,
      })
    }
  }

  return flattened
})

const parentOptions = computed(() => {
  const opts = [{ label: '顶级类目（一级类目）', value: '0' }]
  for (const row of treeRows.value) {
    if (row.level < 3) {
      const prefix = row.level === 2 ? '└─ ' : ''
      opts.push({
        label: `${prefix}${row.name} (${row.categoryCode} · L${row.level})`,
        value: row.id,
      })
    }
  }
  return opts
})

async function fetchCategories() {
  loading.value = true
  errorMessage.value = ''
  try {
    categories.value = await api.listCategories()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载商品类目失败'
  } finally {
    loading.value = false
  }
}

function openCreate(parentId = '0') {
  createError.value = ''
  createForm.parentId = parentId
  createForm.categoryCode = ''
  createForm.name = ''
  createForm.sortOrder = '0'
  createOpen.value = true
}

async function handleCreate() {
  createError.value = ''
  const code = createForm.categoryCode.trim()
  const name = createForm.name.trim()
  const sortOrder = Number.parseInt(String(createForm.sortOrder ?? '0').trim() || '0', 10)
  if (!code || !name) {
    createError.value = '请填写类目编码和类目名称'
    return
  }
  if (!Number.isFinite(sortOrder)) {
    createError.value = '排序值必须为整数'
    return
  }
  try {
    await api.createCategory({
      parentId: createForm.parentId || '0',
      categoryCode: code,
      name,
      sortOrder,
    })
    toast.success(`类目「${name}」创建成功`)
    createOpen.value = false
    await fetchCategories()
  } catch (error) {
    if (error instanceof ApiError) {
      createError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    createError.value = error instanceof Error ? error.message : '创建类目失败'
  }
}

function openEdit(item: CategoryView) {
  editError.value = ''
  editingCategory.value = item
  editForm.name = item.name
  editForm.sortOrder = String(item.sortOrder)
  editForm.status = item.status
  editOpen.value = true
}

async function handleEdit() {
  if (!editingCategory.value) return
  editError.value = ''
  const name = editForm.name.trim()
  const sortOrder = Number.parseInt(String(editForm.sortOrder ?? '0').trim() || '0', 10)
  if (!name) {
    editError.value = '类目名称不能为空'
    return
  }
  if (!Number.isFinite(sortOrder)) {
    editError.value = '排序值必须为整数'
    return
  }
  try {
    await api.updateCategory(editingCategory.value.id, {
      name,
      sortOrder,
      status: editForm.status,
      version: editingCategory.value.version,
    })
    toast.success(`类目「${name}」已更新`)
    editOpen.value = false
    await fetchCategories()
  } catch (error) {
    if (error instanceof ApiError) {
      editError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    editError.value = error instanceof Error ? error.message : '更新类目失败'
  }
}

async function toggleStatus(item: CategoryView) {
  const nextStatus = item.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await api.updateCategory(item.id, {
      name: item.name,
      sortOrder: item.sortOrder,
      status: nextStatus,
      version: item.version,
    })
    toast.success(`类目「${item.name}」已${nextStatus === 'ACTIVE' ? '启用' : '停用'}`)
    await fetchCategories()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '切换类目状态失败')
  }
}

onMounted(() => {
  void fetchCategories()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商品类目管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          管理商城 1~3 级商品类目树结构、排序与启停状态。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchCategories">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新类目
        </Button>
        <Button
          v-if="canWrite"
          type="button"
          size="sm"
          data-testid="create-category-btn"
          @click="openCreate('0')"
        >
          <Plus class="size-4" />
          新建类目
        </Button>
      </div>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchCategories" />

    <Card v-else>
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <div>
            <CardTitle>类目层级视图</CardTitle>
            <CardDescription>共 {{ categories.length }} 个类目节点（最多支持三级类目）</CardDescription>
          </div>
          <Badge variant="neutral">L1 ~ L3</Badge>
        </div>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-11 w-full" />
        </div>

        <div v-else-if="treeRows.length === 0" class="p-5">
          <EmptyState
            title="暂无商品类目"
            description="点击右上角「新建类目」创建首个一级类目。"
          >
            <template #icon>
              <FolderTree class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>类目名称</TableHead>
                <TableHead>类目编码</TableHead>
                <TableHead>层级</TableHead>
                <TableHead>路径</TableHead>
                <TableHead class="text-right">排序</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead v-if="canWrite" class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in treeRows" :key="item.id">
                <TableCell>
                  <div class="flex items-center gap-2" :style="{ paddingLeft: `${item.depth * 1.25}rem` }">
                    <span
                      v-if="item.depth > 0"
                      class="h-3 w-2.5 shrink-0 border-b border-l border-border/80"
                      aria-hidden="true"
                    />
                    <span class="font-medium text-foreground">{{ item.name }}</span>
                    <span v-if="item.childCount > 0" class="text-xs text-muted-foreground">
                      ({{ item.childCount }})
                    </span>
                  </div>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">{{ item.categoryCode }}</TableCell>
                <TableCell>
                  <Badge variant="outline">L{{ item.level }}</Badge>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">{{ item.path }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ item.sortOrder }}</TableCell>
                <TableCell>
                  <StatusBadge :status="item.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="item.updatedAt" />
                </TableCell>
                <TableCell v-if="canWrite" class="text-right">
                  <div class="inline-flex items-center justify-end gap-1.5">
                    <Button
                      v-if="item.level < 3"
                      type="button"
                      variant="ghost"
                      size="sm"
                      class="h-8 px-2 text-xs"
                      @click="openCreate(item.id)"
                    >
                      <Plus class="size-3.5" />
                      子类目
                    </Button>
                    <Button
                      type="button"
                      variant="ghost"
                      size="sm"
                      class="h-8 px-2 text-xs"
                      @click="openEdit(item)"
                    >
                      <Pencil class="size-3.5" />
                      编辑
                    </Button>
                    <IdempotentButton
                      variant="ghost"
                      size="sm"
                      class="h-8 px-2 text-xs"
                      :action="() => toggleStatus(item)"
                    >
                      <Power class="size-3.5" />
                      {{ item.status === 'ACTIVE' ? '停用' : '启用' }}
                    </IdempotentButton>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>

    <!-- Create Dialog -->
    <Dialog v-model:open="createOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">新建商品类目</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            选择父级类目并填写唯一类目编码，支持最多 3 级类目结构。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">父级类目</label>
            <Select v-model="createForm.parentId" :options="parentOptions" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">类目编码 <span class="text-danger">*</span></label>
            <Input v-model="createForm.categoryCode" placeholder="例如 DIGITAL_AUDIO" data-testid="category-code-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">类目名称 <span class="text-danger">*</span></label>
            <Input v-model="createForm.name" placeholder="例如 数码音频" data-testid="category-name-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">排序值</label>
            <Input v-model="createForm.sortOrder" type="number" placeholder="0" />
          </div>

          <p
            v-if="createError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ createError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="createOpen = false">取消</Button>
          <IdempotentButton data-testid="category-create-submit" :action="handleCreate">
            创建类目
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Edit Dialog -->
    <Dialog v-model:open="editOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">编辑商品类目</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            类目编码 {{ editingCategory?.categoryCode }}（L{{ editingCategory?.level }}）
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">类目名称 <span class="text-danger">*</span></label>
            <Input v-model="editForm.name" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">排序值</label>
            <Input v-model="editForm.sortOrder" type="number" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">状态</label>
            <Select
              v-model="editForm.status"
              :options="[
                { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
                { label: '已停用 (DISABLED)', value: 'DISABLED' },
              ]"
            />
          </div>

          <p
            v-if="editError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ editError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="editOpen = false">取消</Button>
          <IdempotentButton :action="handleEdit">保存修改</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

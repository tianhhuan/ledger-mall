<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  Select,
  StatusBadge,
  toast,
} from '@ledgermall/ui'
import type { ShopCategoryTreeNode } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

defineProps<{
  open: boolean
  shopCategoryTree: readonly ShopCategoryTreeNode[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  'update:shopCategoryTree': [tree: ShopCategoryTreeNode[]]
}>()

const api = getMerchantApi()
const shopCatError = ref('')
const shopCatForm = reactive({
  parentId: '',
  name: '',
  sortOrder: '0',
})

async function handleCreateShopCategory() {
  shopCatError.value = ''
  const name = shopCatForm.name.trim()
  if (!name) {
    shopCatError.value = '请输入分类名称'
    return
  }
  const sortOrder = Number.parseInt(shopCatForm.sortOrder || '0', 10) || 0
  try {
    await api.createShopCategory({
      parentId: shopCatForm.parentId || null,
      name,
      sortOrder,
    })
    toast.success('店铺自定义分类创建成功')
    shopCatForm.name = ''
    shopCatForm.parentId = ''
    emit('update:shopCategoryTree', await api.listShopCategories())
  } catch (error) {
    shopCatError.value = error instanceof ApiError ? error.message : '创建分类失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="max-w-lg">
      <DialogHeader>
        <DialogTitle>店铺两级自定义分类管理</DialogTitle>
        <DialogDescription>创建一级或二级店铺自定义分类，支持在店铺主页按分类筛选在架商品。</DialogDescription>
      </DialogHeader>
      <div class="space-y-4">
        <div class="grid gap-2 sm:grid-cols-3">
          <Select v-model="shopCatForm.parentId">
            <option value="">作为一级分类</option>
            <option v-for="root in shopCategoryTree" :key="root.id" :value="root.id">
              挂在「{{ root.name }}」下（二级）
            </option>
          </Select>
          <Input v-model="shopCatForm.name" placeholder="分类名称" data-testid="shop-cat-name-input" />
          <Button type="button" data-testid="shop-cat-create-btn" @click="handleCreateShopCategory">
            添加分类
          </Button>
        </div>
        <p v-if="shopCatError" class="text-xs text-danger">{{ shopCatError }}</p>
        <div v-if="shopCategoryTree.length === 0" class="text-xs text-muted-foreground">暂无店铺自定义分类</div>
        <div v-else class="max-h-60 space-y-2 overflow-y-auto rounded-lg border border-border p-3 text-xs">
          <div v-for="root in shopCategoryTree" :key="root.id" class="space-y-1">
            <div class="flex items-center justify-between font-semibold">
              <span>L1 · {{ root.name }}</span>
              <StatusBadge :status="root.status" />
            </div>
            <div
              v-for="child in root.children"
              :key="child.id"
              class="ml-4 flex items-center justify-between text-muted-foreground"
            >
              <span>└ L2 · {{ child.name }}</span>
              <StatusBadge :status="child.status" />
            </div>
          </div>
        </div>
      </div>
      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">关闭</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>

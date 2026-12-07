<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { FileText, Plus, Star, Trash2 } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  Dialog,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  ErrorState,
  Input,
  MoneyText,
  Skeleton,
  StatusBadge,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { InvoiceRequestView, InvoiceTitleType, InvoiceTitleView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const api = getStorefrontApi()

const loading = ref(true)
const errorMessage = ref('')
const titles = shallowRef<InvoiceTitleView[]>([])
const myInvoices = shallowRef<InvoiceRequestView[]>([])

const dialogOpen = ref(false)
const saving = ref(false)
const editing = shallowRef<InvoiceTitleView | null>(null)
const deleteTarget = shallowRef<InvoiceTitleView | null>(null)

const form = reactive<{
  titleType: InvoiceTitleType
  titleName: string
  taxNo: string
  registerAddress: string
  registerPhone: string
  bankName: string
  bankAccount: string
  isDefault: boolean
}>({
  titleType: 'ENTERPRISE',
  titleName: '',
  taxNo: '',
  registerAddress: '',
  registerPhone: '',
  bankName: '',
  bankAccount: '',
  isDefault: false,
})

async function fetchData() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [titleList, invPage] = await Promise.all([
      api.listInvoiceTitles(),
      api.listMyInvoices({ page: 1, pageSize: 20 }),
    ])
    titles.value = titleList
    myInvoices.value = invPage.items
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载发票信息失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.titleType = 'ENTERPRISE'
  form.titleName = ''
  form.taxNo = ''
  form.registerAddress = ''
  form.registerPhone = ''
  form.bankName = ''
  form.bankAccount = ''
  form.isDefault = titles.value.length === 0
  dialogOpen.value = true
}

function openEdit(item: InvoiceTitleView) {
  editing.value = item
  form.titleType = item.titleType
  form.titleName = item.titleName
  form.taxNo = item.taxNo ?? ''
  form.registerAddress = item.registerAddress ?? ''
  form.registerPhone = item.registerPhone ?? ''
  form.bankName = item.bankName ?? ''
  form.bankAccount = item.bankAccount ?? ''
  form.isDefault = item.isDefault
  dialogOpen.value = true
}

async function handleSave() {
  if (!form.titleName.trim()) {
    toast.error('请填写抬头名称')
    return
  }
  if (form.titleType === 'ENTERPRISE' && !form.taxNo.trim()) {
    toast.error('企业抬头必须填写税号 / 统一社会信用代码')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await api.updateInvoiceTitle(editing.value.id, {
        titleType: form.titleType,
        titleName: form.titleName.trim(),
        taxNo: form.taxNo.trim() || undefined,
        registerAddress: form.registerAddress.trim() || undefined,
        registerPhone: form.registerPhone.trim() || undefined,
        bankName: form.bankName.trim() || undefined,
        bankAccount: form.bankAccount.trim() || undefined,
        isDefault: form.isDefault,
        version: editing.value.version,
      })
      toast.success('抬头已更新')
    } else {
      await api.createInvoiceTitle({
        titleType: form.titleType,
        titleName: form.titleName.trim(),
        taxNo: form.taxNo.trim() || undefined,
        registerAddress: form.registerAddress.trim() || undefined,
        registerPhone: form.registerPhone.trim() || undefined,
        bankName: form.bankName.trim() || undefined,
        bankAccount: form.bankAccount.trim() || undefined,
        isDefault: form.isDefault,
      })
      toast.success('抬头已新增')
    }
    dialogOpen.value = false
    await fetchData()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存抬头失败')
  } finally {
    saving.value = false
  }
}

async function handleSetDefault(item: InvoiceTitleView) {
  try {
    await api.setDefaultInvoiceTitle(item.id)
    toast.success('已设为默认抬头')
    await fetchData()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '设置默认抬头失败')
  }
}

async function handleDelete() {
  if (!deleteTarget.value) return
  try {
    await api.deleteInvoiceTitle(deleteTarget.value.id)
    toast.success('抬头已删除')
    deleteTarget.value = null
    await fetchData()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '删除抬头失败')
  }
}

onMounted(fetchData)
</script>

<template>
  <div class="mx-auto max-w-5xl space-y-6 px-4 py-6">
    <div class="flex items-center justify-between gap-4">
      <div>
        <h1 class="text-xl font-semibold tracking-tight">发票抬头簿与开票记录</h1>
        <p class="text-sm text-muted-foreground">管理个人/企业发票抬头，并在订单详情中一键申请或下载电子发票。</p>
      </div>
      <Button @click="openCreate">
        <Plus class="mr-1.5 h-4 w-4" />
        新增抬头
      </Button>
    </div>

    <div v-if="loading" class="space-y-3">
      <Skeleton class="h-24 w-full" />
      <Skeleton class="h-24 w-full" />
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchData" />

    <template v-else>
      <Card>
        <CardHeader>
          <CardTitle class="text-base">我的发票抬头 ({{ titles.length }})</CardTitle>
        </CardHeader>
        <CardContent>
          <div v-if="titles.length === 0" class="py-6 text-center text-sm text-muted-foreground">
            暂无发票抬头，请点击右上角「新增抬头」。
          </div>
          <div v-else class="grid gap-3 md:grid-cols-2">
            <div
              v-for="item in titles"
              :key="item.id"
              class="flex flex-col justify-between rounded-lg border p-4"
            >
              <div class="space-y-1.5">
                <div class="flex items-center justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <Badge variant="outline">
                      {{ item.titleType === 'ENTERPRISE' ? '企业' : '个人' }}
                    </Badge>
                    <span class="font-medium">{{ item.titleName }}</span>
                  </div>
                  <Badge v-if="item.isDefault" variant="success">默认</Badge>
                </div>
                <p v-if="item.taxNo" class="text-xs text-muted-foreground">税号：{{ item.taxNo }}</p>
                <p v-if="item.bankName || item.bankAccount" class="text-xs text-muted-foreground">
                  开户行：{{ item.bankName || '-' }} {{ item.bankAccount || '' }}
                </p>
              </div>
              <div class="mt-3 flex items-center justify-end gap-2 border-t pt-2">
                <Button
                  v-if="!item.isDefault"
                  size="sm"
                  variant="ghost"
                  @click="handleSetDefault(item)"
                >
                  <Star class="mr-1 h-3.5 w-3.5" />
                  设为默认
                </Button>
                <Button size="sm" variant="outline" @click="openEdit(item)">编辑</Button>
                <Button size="sm" variant="ghost" @click="deleteTarget = item">
                  <Trash2 class="h-3.5 w-3.5 text-destructive" />
                </Button>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle class="text-base">我的电子发票申请 ({{ myInvoices.length }})</CardTitle>
        </CardHeader>
        <CardContent>
          <div v-if="myInvoices.length === 0" class="py-6 text-center text-sm text-muted-foreground">
            暂无开票申请记录。
          </div>
          <div v-else class="space-y-3">
            <div
              v-for="inv in myInvoices"
              :key="inv.invoiceNo"
              class="flex flex-wrap items-center justify-between gap-3 rounded-lg border p-3.5"
            >
              <div class="space-y-1">
                <div class="flex items-center gap-2">
                  <FileText class="h-4 w-4 text-muted-foreground" />
                  <span class="font-mono text-sm font-medium">{{ inv.invoiceNo }}</span>
                  <StatusBadge :status="inv.status" />
                </div>
                <p class="text-xs text-muted-foreground">
                  订单号：{{ inv.orderNo }} · 抬头：{{ inv.titleName }} · 申请时间：
                  <UtcDateTime :value="inv.createdAt" />
                </p>
                <p v-if="inv.rejectReason" class="text-xs text-destructive">
                  驳回原因：{{ inv.rejectReason }}
                </p>
              </div>
              <div class="flex items-center gap-3">
                <MoneyText :cents="inv.amountCents" class="font-medium" />
                <a
                  v-if="inv.pdfUrl"
                  :href="inv.pdfUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="text-xs font-medium text-primary underline"
                >
                  下载电子发票
                </a>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>
    </template>

    <Dialog v-model:open="dialogOpen">
      <DialogContent class="sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>{{ editing ? '编辑发票抬头' : '新增发票抬头' }}</DialogTitle>
        </DialogHeader>
        <div class="space-y-3 py-2">
          <div class="space-y-1.5">
            <label class="block text-sm font-medium">抬头类型</label>
            <div class="flex gap-2">
              <Button
                type="button"
                size="sm"
                :variant="form.titleType === 'ENTERPRISE' ? 'default' : 'outline'"
                @click="form.titleType = 'ENTERPRISE'"
              >
                企业单位
              </Button>
              <Button
                type="button"
                size="sm"
                :variant="form.titleType === 'PERSONAL' ? 'default' : 'outline'"
                @click="form.titleType = 'PERSONAL'"
              >
                个人/非企业
              </Button>
            </div>
          </div>
          <div class="space-y-1.5">
            <label class="block text-sm font-medium">抬头名称 *</label>
            <Input v-model="form.titleName" placeholder="请输入姓名或企业全称" />
          </div>
          <div v-if="form.titleType === 'ENTERPRISE'" class="space-y-3">
            <div class="space-y-1.5">
              <label class="block text-sm font-medium">税号 / 统一社会信用代码 *</label>
              <Input v-model="form.taxNo" placeholder="请输入15/18/20位税号" />
            </div>
            <div class="grid gap-3 sm:grid-cols-2">
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">注册地址</label>
                <Input v-model="form.registerAddress" placeholder="选填" />
              </div>
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">注册电话</label>
                <Input v-model="form.registerPhone" placeholder="选填" />
              </div>
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">开户银行</label>
                <Input v-model="form.bankName" placeholder="选填" />
              </div>
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">银行账号</label>
                <Input v-model="form.bankAccount" placeholder="选填" />
              </div>
            </div>
          </div>
          <label class="flex items-center gap-2 text-sm">
            <input v-model="form.isDefault" type="checkbox" class="rounded border" />
            设为默认发票抬头
          </label>
        </div>
        <DialogFooter>
          <Button variant="outline" @click="dialogOpen = false">取消</Button>
          <Button :disabled="saving" @click="handleSave">保存</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除发票抬头"
      :description="`确定要删除抬头「${deleteTarget?.titleName ?? ''}」吗？`"
      confirm-text="确认删除"
      @update:open="(val) => { if (!val) deleteTarget = null }"
      @confirm="handleDelete"
    />
  </div>
</template>

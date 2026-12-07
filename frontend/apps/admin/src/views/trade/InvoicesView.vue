<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { FileText, RefreshCw, Upload } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardHeader,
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
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { AdminInvoiceRequestView, AdminInvoiceStatus } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const items = shallowRef<AdminInvoiceRequestView[]>([])
const total = ref(0)
const statusFilter = ref<AdminInvoiceStatus | ''>('')
const searchOrderNo = ref('')

const issueDialogOpen = ref(false)
const redFlushDialogOpen = ref(false)
const rejectDialogOpen = ref(false)
const activeInvoice = shallowRef<AdminInvoiceRequestView | null>(null)
const submitting = ref(false)
const uploadingPdf = ref(false)

const issueForm = reactive({
  gatewayCode: 'MANUAL_UPLOAD',
  invoiceCode: '',
  invoiceNumber: '',
  pdfObjectKey: '',
  pdfUrl: '',
})

const redForm = reactive({
  redInvoiceCode: '',
  redInvoiceNumber: '',
  redPdfObjectKey: '',
  redPdfUrl: '',
})

const rejectReason = ref('')

async function fetchList() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listInvoices({
      status: statusFilter.value || undefined,
      orderNo: searchOrderNo.value.trim() || undefined,
      page: 1,
      pageSize: 50,
    })
    items.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载电子发票列表失败'
  } finally {
    loading.value = false
  }
}

function canOperateInvoice(inv: AdminInvoiceRequestView): boolean {
  return auth.hasPermission('mall:invoice:write') && inv.merchantId === '1'
}

function openIssue(inv: AdminInvoiceRequestView) {
  activeInvoice.value = inv
  issueForm.gatewayCode = 'MANUAL_UPLOAD'
  issueForm.invoiceCode = ''
  issueForm.invoiceNumber = ''
  issueForm.pdfObjectKey = ''
  issueForm.pdfUrl = ''
  issueDialogOpen.value = true
}

function openRedFlush(inv: AdminInvoiceRequestView) {
  activeInvoice.value = inv
  redForm.redInvoiceCode = inv.invoiceCode ?? ''
  redForm.redInvoiceNumber = ''
  redForm.redPdfObjectKey = ''
  redForm.redPdfUrl = ''
  redFlushDialogOpen.value = true
}

function openReject(inv: AdminInvoiceRequestView) {
  activeInvoice.value = inv
  rejectReason.value = ''
  rejectDialogOpen.value = true
}

async function handleUploadPdf(event: Event, target: 'issue' | 'red') {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  uploadingPdf.value = true
  try {
    const asset = await api.streamUploadMedia(file, file.name, file.type || 'application/pdf', 'invoices')
    if (target === 'issue') {
      issueForm.pdfObjectKey = asset.objectKey
      issueForm.pdfUrl = asset.url
    } else {
      redForm.redPdfObjectKey = asset.objectKey
      redForm.redPdfUrl = asset.url
    }
    toast.success('电子发票 PDF 上传成功')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : 'PDF 上传失败')
  } finally {
    uploadingPdf.value = false
    input.value = ''
  }
}

async function submitIssue() {
  if (!activeInvoice.value) return
  if (issueForm.gatewayCode === 'MANUAL_UPLOAD' && (!issueForm.pdfUrl.trim() || !issueForm.invoiceNumber.trim())) {
    toast.error('人工上传开票需上传 PDF 并填写发票号码')
    return
  }
  submitting.value = true
  try {
    await api.issueInvoice(activeInvoice.value.invoiceNo, {
      gatewayCode: issueForm.gatewayCode,
      invoiceCode: issueForm.invoiceCode.trim() || undefined,
      invoiceNumber: issueForm.invoiceNumber.trim() || undefined,
      pdfObjectKey: issueForm.pdfObjectKey.trim() || undefined,
      pdfUrl: issueForm.pdfUrl.trim() || undefined,
      version: activeInvoice.value.version,
    })
    toast.success('电子发票已开具')
    issueDialogOpen.value = false
    await fetchList()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '开具发票失败')
  } finally {
    submitting.value = false
  }
}

async function submitRedFlush() {
  if (!activeInvoice.value) return
  submitting.value = true
  try {
    await api.redFlushInvoice(activeInvoice.value.invoiceNo, {
      redInvoiceCode: redForm.redInvoiceCode.trim() || undefined,
      redInvoiceNumber: redForm.redInvoiceNumber.trim() || undefined,
      redPdfObjectKey: redForm.redPdfObjectKey.trim() || undefined,
      redPdfUrl: redForm.redPdfUrl.trim() || undefined,
      version: activeInvoice.value.version,
    })
    toast.success('发票红冲已登记')
    redFlushDialogOpen.value = false
    await fetchList()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '红冲登记失败')
  } finally {
    submitting.value = false
  }
}

async function submitReject() {
  if (!activeInvoice.value) return
  if (!rejectReason.value.trim()) {
    toast.error('请填写驳回原因')
    return
  }
  submitting.value = true
  try {
    await api.rejectInvoice(activeInvoice.value.invoiceNo, {
      reason: rejectReason.value.trim(),
      version: activeInvoice.value.version,
    })
    toast.success('已驳回开票申请')
    rejectDialogOpen.value = false
    await fetchList()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '驳回失败')
  } finally {
    submitting.value = false
  }
}

onMounted(fetchList)
</script>

<template>
  <div class="space-y-4 p-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold">平台电子发票监管与自营开票</h1>
        <p class="text-sm text-muted-foreground">查看全平台电子发票状态；平台自营（merchantId=1）发票支持上传 PDF 开具、红冲登记与驳回。</p>
      </div>
      <Button variant="outline" size="sm" @click="fetchList">
        <RefreshCw class="mr-1.5 h-4 w-4" />
        刷新
      </Button>
    </div>

    <Card>
      <CardHeader class="pb-3">
        <div class="flex flex-wrap items-center gap-3">
          <select
            v-model="statusFilter"
            class="rounded-md border bg-background px-3 py-1.5 text-sm"
            @change="fetchList"
          >
            <option value="">全部状态</option>
            <option value="PENDING">待开票 (PENDING)</option>
            <option value="RED_FLUSH_REQUIRED">待红冲 (RED_FLUSH_REQUIRED)</option>
            <option value="ISSUED">已开具 (ISSUED)</option>
            <option value="RED_FLUSHED">已红冲 (RED_FLUSHED)</option>
            <option value="REJECTED">已驳回 (REJECTED)</option>
          </select>
          <Input
            v-model="searchOrderNo"
            placeholder="按订单号查询..."
            class="max-w-xs"
            @keyup.enter="fetchList"
          />
          <Button size="sm" variant="secondary" @click="fetchList">查询</Button>
          <span class="ml-auto text-xs text-muted-foreground">共 {{ total }} 条</span>
        </div>
      </CardHeader>
      <CardContent>
        <Skeleton v-if="loading" class="h-40 w-full" />
        <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchList" />
        <div v-else-if="items.length === 0" class="py-10 text-center text-sm text-muted-foreground">
          暂无匹配的电子发票记录。
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>发票申请单号</TableHead>
              <TableHead>订单号</TableHead>
              <TableHead>商户ID</TableHead>
              <TableHead>抬头信息</TableHead>
              <TableHead>金额</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>申请时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="inv in items" :key="inv.invoiceNo">
              <TableCell class="font-mono text-xs">{{ inv.invoiceNo }}</TableCell>
              <TableCell class="font-mono text-xs">{{ inv.orderNo }}</TableCell>
              <TableCell class="font-mono text-xs">#{{ inv.merchantId }}</TableCell>
              <TableCell>
                <div class="flex items-center gap-1.5">
                  <Badge variant="outline">{{ inv.titleType === 'ENTERPRISE' ? '企业' : '个人' }}</Badge>
                  <span class="text-sm font-medium">{{ inv.titleName }}</span>
                </div>
                <p v-if="inv.taxNo" class="text-xs text-muted-foreground">{{ inv.taxNo }}</p>
              </TableCell>
              <TableCell><MoneyText :cents="inv.amountCents" /></TableCell>
              <TableCell><StatusBadge :status="inv.status" /></TableCell>
              <TableCell class="text-xs"><UtcDateTime :value="inv.createdAt" /></TableCell>
              <TableCell class="text-right">
                <div class="flex justify-end gap-2">
                  <Button v-if="inv.status === 'PENDING' && canOperateInvoice(inv)" size="sm" @click="openIssue(inv)">
                    开具发票
                  </Button>
                  <Button
                    v-if="inv.status === 'PENDING' && canOperateInvoice(inv)"
                    size="sm"
                    variant="outline"
                    @click="openReject(inv)"
                  >
                    驳回
                  </Button>
                  <Button
                    v-if="(inv.status === 'RED_FLUSH_REQUIRED' || inv.status === 'ISSUED') && canOperateInvoice(inv)"
                    size="sm"
                    variant="destructive"
                    @click="openRedFlush(inv)"
                  >
                    红冲登记
                  </Button>
                  <a
                    v-if="inv.pdfUrl"
                    :href="inv.pdfUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="inline-flex items-center text-xs text-primary underline"
                  >
                    <FileText class="mr-1 h-3.5 w-3.5" />
                    PDF
                  </a>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Dialog v-model:open="issueDialogOpen">
      <DialogContent class="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>开具电子发票 ({{ activeInvoice?.invoiceNo }})</DialogTitle>
        </DialogHeader>
        <div class="space-y-3 py-2">
          <div class="space-y-1.5">
            <label class="block text-sm font-medium">开票方式</label>
            <select v-model="issueForm.gatewayCode" class="w-full rounded-md border bg-background px-3 py-2 text-sm">
              <option value="MANUAL_UPLOAD">人工上传电子发票 PDF</option>
              <option value="MOCK_E_INVOICE">Mock 数电票自动开具</option>
            </select>
          </div>
          <template v-if="issueForm.gatewayCode === 'MANUAL_UPLOAD'">
            <div class="space-y-1.5">
              <label class="block text-sm font-medium">上传电子发票 PDF *</label>
              <label class="flex cursor-pointer items-center gap-2 rounded-md border border-dashed px-3 py-2 text-sm">
                <Upload class="h-4 w-4" />
                <span>{{ uploadingPdf ? '上传中...' : issueForm.pdfUrl ? '已上传（点击替换）' : '选择 PDF 文件' }}</span>
                <input type="file" accept="application/pdf" class="hidden" @change="handleUploadPdf($event, 'issue')" />
              </label>
              <p v-if="issueForm.pdfUrl" class="truncate text-xs text-muted-foreground">{{ issueForm.pdfUrl }}</p>
            </div>
            <div class="grid gap-3 sm:grid-cols-2">
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">发票代码</label>
                <Input v-model="issueForm.invoiceCode" placeholder="选填" />
              </div>
              <div class="space-y-1.5">
                <label class="block text-sm font-medium">发票号码 *</label>
                <Input v-model="issueForm.invoiceNumber" placeholder="必填" />
              </div>
            </div>
          </template>
        </div>
        <DialogFooter>
          <Button variant="outline" @click="issueDialogOpen = false">取消</Button>
          <Button :disabled="submitting || uploadingPdf" @click="submitIssue">确认开具</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog v-model:open="redFlushDialogOpen">
      <DialogContent class="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>电子发票红冲登记 ({{ activeInvoice?.invoiceNo }})</DialogTitle>
        </DialogHeader>
        <div class="space-y-3 py-2">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="block text-sm font-medium">红字发票代码</label>
              <Input v-model="redForm.redInvoiceCode" placeholder="选填" />
            </div>
            <div class="space-y-1.5">
              <label class="block text-sm font-medium">红字发票号码</label>
              <Input v-model="redForm.redInvoiceNumber" placeholder="选填" />
            </div>
          </div>
          <div class="space-y-1.5">
            <label class="block text-sm font-medium">红字发票 PDF（选填）</label>
            <label class="flex cursor-pointer items-center gap-2 rounded-md border border-dashed px-3 py-2 text-sm">
              <Upload class="h-4 w-4" />
              <span>{{ uploadingPdf ? '上传中...' : redForm.redPdfUrl ? '已上传' : '选择 PDF 文件' }}</span>
              <input type="file" accept="application/pdf" class="hidden" @change="handleUploadPdf($event, 'red')" />
            </label>
          </div>
        </div>
        <DialogFooter>
          <Button variant="outline" @click="redFlushDialogOpen = false">取消</Button>
          <Button variant="destructive" :disabled="submitting || uploadingPdf" @click="submitRedFlush">
            确认已红冲
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog v-model:open="rejectDialogOpen">
      <DialogContent class="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>驳回开票申请 ({{ activeInvoice?.invoiceNo }})</DialogTitle>
        </DialogHeader>
        <div class="space-y-2 py-2">
          <label class="block text-sm font-medium">驳回原因 *</label>
          <Input v-model="rejectReason" placeholder="例如：税号或抬头信息有误，请核对后重申" />
        </div>
        <DialogFooter>
          <Button variant="outline" @click="rejectDialogOpen = false">取消</Button>
          <Button variant="destructive" :disabled="submitting" @click="submitReject">确认驳回</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>

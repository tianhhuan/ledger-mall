<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Bell, CheckCircle2, Edit3, RefreshCw, RotateCcw, Send, XCircle } from '@lucide/vue'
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
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  Skeleton,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  NotificationChannel,
  NotificationChannelStatusView,
  NotificationDeliveryLogView,
  NotificationDeliveryStatus,
  NotificationTemplateView,
  TestNotificationTemplateResponse,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:notification:write'))

const channelsLoading = ref(true)
const channelsError = ref('')
const channels = shallowRef<NotificationChannelStatusView[]>([])

const templatesLoading = ref(true)
const templatesError = ref('')
const templates = shallowRef<NotificationTemplateView[]>([])
const templateEventFilter = ref('')
const templateChannelFilter = ref<'' | NotificationChannel>('')

const logsLoading = ref(true)
const logsError = ref('')
const logs = shallowRef<NotificationDeliveryLogView[]>([])
const logsTotal = ref(0)
const logsPage = ref(1)
const logsPageSize = 20
const logChannelFilter = ref<'' | NotificationChannel>('')
const logStatusFilter = ref<'' | NotificationDeliveryStatus>('')
const logEventFilter = ref('')
const logBizNoFilter = ref('')

// Edit template modal
const editOpen = ref(false)
const editSaving = ref(false)
const editForm = reactive<{
  eventType: string
  channel: NotificationChannel
  enabled: boolean
  titleTemplate: string
  contentTemplate: string
  smsTemplateCode: string
  signName: string
  webhookTarget: string
  remark: string
}>({
  eventType: 'ORDER_PAID',
  channel: 'SMS',
  enabled: false,
  titleTemplate: '',
  contentTemplate: '',
  smsTemplateCode: '',
  signName: '',
  webhookTarget: '',
  remark: '',
})

// Test send modal
const testOpen = ref(false)
const testSending = ref(false)
const testResult = shallowRef<TestNotificationTemplateResponse | null>(null)
const testForm = reactive<{
  eventType: string
  channel: NotificationChannel
  target: string
  bizNo: string
  variablesJson: string
}>({
  eventType: 'ORDER_PAID',
  channel: 'SMS',
  target: '',
  bizNo: '',
  variablesJson: '{"orderNo":"ORD-TEST-001","amountYuan":"99.00"}',
})

async function loadChannels() {
  channelsLoading.value = true
  channelsError.value = ''
  try {
    channels.value = await api.listNotificationChannels()
  } catch (err) {
    channelsError.value = err instanceof ApiError ? err.message : '加载通道状态失败'
  } finally {
    channelsLoading.value = false
  }
}

async function loadTemplates() {
  templatesLoading.value = true
  templatesError.value = ''
  try {
    templates.value = await api.listNotificationTemplates({
      eventType: templateEventFilter.value.trim() || undefined,
      channel: templateChannelFilter.value || undefined,
    })
  } catch (err) {
    templatesError.value = err instanceof ApiError ? err.message : '加载通知模板失败'
  } finally {
    templatesLoading.value = false
  }
}

async function loadDeliveryLogs(targetPage = logsPage.value) {
  logsLoading.value = true
  logsError.value = ''
  logsPage.value = targetPage
  try {
    const res = await api.listNotificationDeliveryLogs({
      page: targetPage,
      pageSize: logsPageSize,
      channel: logChannelFilter.value || undefined,
      status: logStatusFilter.value || undefined,
      eventType: logEventFilter.value.trim() || undefined,
      bizNo: logBizNoFilter.value.trim() || undefined,
    })
    logs.value = res.items
    logsTotal.value = res.total
  } catch (err) {
    logsError.value = err instanceof ApiError ? err.message : '加载投递日志失败'
  } finally {
    logsLoading.value = false
  }
}

function openEditTemplate(tpl: NotificationTemplateView) {
  editForm.eventType = tpl.eventType
  editForm.channel = tpl.channel
  editForm.enabled = tpl.enabled
  editForm.titleTemplate = tpl.titleTemplate
  editForm.contentTemplate = tpl.contentTemplate
  editForm.smsTemplateCode = tpl.smsTemplateCode ?? ''
  editForm.signName = tpl.signName ?? ''
  editForm.webhookTarget = tpl.webhookTarget ?? ''
  editForm.remark = tpl.remark ?? ''
  editOpen.value = true
}

async function toggleTemplateEnabled(tpl: NotificationTemplateView) {
  try {
    await api.upsertNotificationTemplate(tpl.eventType, tpl.channel, {
      enabled: !tpl.enabled,
      titleTemplate: tpl.titleTemplate,
      contentTemplate: tpl.contentTemplate,
      smsTemplateCode: tpl.smsTemplateCode,
      signName: tpl.signName,
      webhookTarget: tpl.webhookTarget,
      remark: tpl.remark,
    })
    toast.success(`${tpl.eventType} / ${tpl.channel} 已${!tpl.enabled ? '启用' : '停用'}`)
    await loadTemplates()
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '更新模板开关失败')
  }
}

async function saveTemplate() {
  editSaving.value = true
  try {
    await api.upsertNotificationTemplate(editForm.eventType, editForm.channel, {
      enabled: editForm.enabled,
      titleTemplate: editForm.titleTemplate.trim(),
      contentTemplate: editForm.contentTemplate.trim(),
      smsTemplateCode: editForm.smsTemplateCode.trim() || null,
      signName: editForm.signName.trim() || null,
      webhookTarget: editForm.webhookTarget.trim() || null,
      remark: editForm.remark.trim() || null,
    })
    toast.success('通知模板已保存')
    editOpen.value = false
    await loadTemplates()
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '保存通知模板失败')
  } finally {
    editSaving.value = false
  }
}

function openTestSend(tpl: NotificationTemplateView) {
  testForm.eventType = tpl.eventType
  testForm.channel = tpl.channel
  testForm.target = ''
  testForm.bizNo = `TEST-${Date.now()}`
  testForm.variablesJson = '{"orderNo":"ORD-TEST-001","amountYuan":"99.00","runNo":"REC-001","discrepancyCount":1}'
  testResult.value = null
  testOpen.value = true
}

async function runTestSend() {
  testSending.value = true
  testResult.value = null
  try {
    let variables: Record<string, unknown> | undefined
    const raw = testForm.variablesJson.trim()
    if (raw) {
      variables = JSON.parse(raw) as Record<string, unknown>
    }
    const res = await api.testNotificationTemplate(testForm.eventType, testForm.channel, {
      target: testForm.target.trim() || null,
      bizNo: testForm.bizNo.trim() || null,
      variables,
    })
    testResult.value = res
    if (res.success) {
      toast.success('测试发送成功')
    } else {
      toast.error(`测试发送失败：${res.errorCode ?? 'FAILED'}`)
    }
    await loadDeliveryLogs(1)
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : err instanceof Error ? err.message : '测试发送失败')
  } finally {
    testSending.value = false
  }
}

async function retryDeliveryLog(log: NotificationDeliveryLogView) {
  try {
    const updated = await api.retryNotificationDeliveryLog(log.id)
    if (updated.status === 'SENT') {
      toast.success(`投递记录 #${log.id} 重发成功`)
    } else {
      toast.error(`投递记录 #${log.id} 重发仍失败：${updated.errorCode ?? 'FAILED'}`)
    }
    await loadDeliveryLogs()
  } catch (err) {
    toast.error(err instanceof ApiError ? err.message : '重发失败')
  }
}

function refreshAll() {
  void loadChannels()
  void loadTemplates()
  void loadDeliveryLogs()
}

onMounted(() => {
  refreshAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold text-foreground">多渠道通知模板与投递日志</h1>
        <p class="text-sm text-muted-foreground">
          配置站内信 / 短信 / 邮件 / Webhook 渠道模板，密钥与 Webhook URL 仅从环境变量或只读文件加载并脱敏展示。
        </p>
      </div>
      <Button variant="outline" size="sm" @click="refreshAll">
        <RefreshCw class="mr-1.5 h-4 w-4" />
        刷新全部
      </Button>
    </div>

    <!-- Channel Runtime Status -->
    <Card>
      <CardHeader>
        <CardTitle class="text-base">渠道适配器运行状态（密钥脱敏）</CardTitle>
        <CardDescription>外部通道异常仅记录投递失败并支持退避重试，绝不影响站内信与其他渠道投递。</CardDescription>
      </CardHeader>
      <CardContent>
        <ErrorState v-if="channelsError" :message="channelsError" @retry="loadChannels" />
        <div v-else-if="channelsLoading" class="grid grid-cols-1 gap-3 md:grid-cols-4">
          <Skeleton v-for="i in 4" :key="i" class="h-24 w-full" />
        </div>
        <div v-else class="grid grid-cols-1 gap-3 md:grid-cols-4">
          <div
            v-for="ch in channels"
            :key="ch.channel"
            class="rounded-lg border border-border bg-card p-3.5 shadow-xs"
          >
            <div class="flex items-center justify-between">
              <span class="font-medium text-foreground">{{ ch.channel }}</span>
              <Badge :variant="ch.sandboxMode ? 'info' : ch.configured ? 'success' : 'danger'">
                {{ ch.sandboxMode ? 'MOCK 沙箱' : ch.configured ? '已配置' : '未配置' }}
              </Badge>
            </div>
            <div class="mt-2 text-xs text-muted-foreground">Provider: {{ ch.provider }}</div>
            <div class="mt-1 truncate font-mono text-xs text-muted-foreground">
              {{ ch.maskedEndpoint ?? 'internal://mall_notification_message' }}
            </div>
          </div>
        </div>
      </CardContent>
    </Card>

    <!-- Templates Table -->
    <Card>
      <CardHeader>
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <CardTitle class="text-base">通知模板配置</CardTitle>
            <CardDescription>按事件类型与渠道控制开关、占位符变量（如 &#123;&#123;bizNo&#125;&#125;）与外部短信模板编码。</CardDescription>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <Input
              v-model="templateEventFilter"
              placeholder="事件类型筛选 (如 ORDER_PAID)"
              class="w-48"
              @keyup.enter="loadTemplates"
            />
            <select
              v-model="templateChannelFilter"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="loadTemplates"
            >
              <option value="">全部渠道</option>
              <option value="IN_APP">IN_APP</option>
              <option value="SMS">SMS</option>
              <option value="EMAIL">EMAIL</option>
              <option value="WEBHOOK">WEBHOOK</option>
            </select>
            <Button size="sm" variant="outline" @click="loadTemplates">查询</Button>
          </div>
        </div>
      </CardHeader>
      <CardContent>
        <ErrorState v-if="templatesError" :message="templatesError" @retry="loadTemplates" />
        <Skeleton v-else-if="templatesLoading" class="h-40 w-full" />
        <EmptyState v-else-if="templates.length === 0" title="暂无通知模板" description="请检查筛选条件" />
        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>事件类型</TableHead>
                <TableHead>渠道</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>标题模板</TableHead>
                <TableHead>短信模板编码 / 目标</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="tpl in templates" :key="tpl.id">
                <TableCell class="font-mono text-xs">{{ tpl.eventType }}</TableCell>
                <TableCell>
                  <Badge variant="outline">{{ tpl.channel }}</Badge>
                </TableCell>
                <TableCell>
                  <Badge :variant="tpl.enabled ? 'success' : 'neutral'">
                    {{ tpl.enabled ? '已启用' : '已停用' }}
                  </Badge>
                </TableCell>
                <TableCell class="max-w-xs truncate text-sm">{{ tpl.titleTemplate }}</TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">
                  {{ tpl.smsTemplateCode || tpl.webhookTarget || tpl.signName || '-' }}
                </TableCell>
                <TableCell class="text-xs text-muted-foreground">
                  <UtcDateTime :value="tpl.updatedAt" />
                </TableCell>
                <TableCell class="text-right">
                  <div class="flex justify-end gap-1.5">
                    <Button
                      v-if="canWrite"
                      size="sm"
                      variant="ghost"
                      @click="toggleTemplateEnabled(tpl)"
                    >
                      {{ tpl.enabled ? '停用' : '启用' }}
                    </Button>
                    <Button
                      v-if="canWrite"
                      size="sm"
                      variant="outline"
                      @click="openEditTemplate(tpl)"
                    >
                      <Edit3 class="mr-1 h-3.5 w-3.5" />
                      编辑
                    </Button>
                    <Button
                      v-if="canWrite"
                      size="sm"
                      variant="outline"
                      @click="openTestSend(tpl)"
                    >
                      <Send class="mr-1 h-3.5 w-3.5" />
                      测试
                    </Button>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>

    <!-- Delivery Logs Table -->
    <Card>
      <CardHeader>
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <CardTitle class="text-base">外部投递日志与失败重发</CardTitle>
            <CardDescription>记录每次外部通道投递状态、耗时、错误码及指数退避重试次数。</CardDescription>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <select
              v-model="logChannelFilter"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="loadDeliveryLogs(1)"
            >
              <option value="">全部渠道</option>
              <option value="SMS">SMS</option>
              <option value="EMAIL">EMAIL</option>
              <option value="WEBHOOK">WEBHOOK</option>
            </select>
            <select
              v-model="logStatusFilter"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="loadDeliveryLogs(1)"
            >
              <option value="">全部状态</option>
              <option value="SENT">SENT</option>
              <option value="FAILED">FAILED</option>
              <option value="PENDING">PENDING</option>
            </select>
            <Input
              v-model="logEventFilter"
              placeholder="事件类型"
              class="w-36"
              @keyup.enter="loadDeliveryLogs(1)"
            />
            <Input
              v-model="logBizNoFilter"
              placeholder="业务单号"
              class="w-40"
              @keyup.enter="loadDeliveryLogs(1)"
            />
            <Button size="sm" variant="outline" @click="loadDeliveryLogs(1)">筛选</Button>
          </div>
        </div>
      </CardHeader>
      <CardContent>
        <ErrorState v-if="logsError" :message="logsError" @retry="loadDeliveryLogs(logsPage)" />
        <Skeleton v-else-if="logsLoading" class="h-40 w-full" />
        <EmptyState v-else-if="logs.length === 0" title="暂无投递日志" description="触发外部通知或执行测试发送后将在此显示记录" />
        <div v-else class="space-y-3">
          <div class="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>ID</TableHead>
                  <TableHead>渠道 / 提供商</TableHead>
                  <TableHead>事件 / 业务单号</TableHead>
                  <TableHead>脱敏目标</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>耗时 / 重试</TableHead>
                  <TableHead>错误摘要</TableHead>
                  <TableHead>时间</TableHead>
                  <TableHead class="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="log in logs" :key="log.id">
                  <TableCell class="font-mono text-xs">{{ log.id }}</TableCell>
                  <TableCell>
                    <div class="flex items-center gap-1.5">
                      <Badge variant="outline">{{ log.channel }}</Badge>
                      <span class="text-xs text-muted-foreground">{{ log.provider }}</span>
                    </div>
                  </TableCell>
                  <TableCell>
                    <div class="font-mono text-xs">{{ log.eventType }}</div>
                    <div class="text-xs text-muted-foreground">{{ log.bizNo }}</div>
                  </TableCell>
                  <TableCell class="font-mono text-xs">{{ log.recipientTarget ?? '-' }}</TableCell>
                  <TableCell>
                    <Badge
                      :variant="
                        log.status === 'SENT'
                          ? 'success'
                          : log.status === 'FAILED'
                            ? 'danger'
                            : 'neutral'
                      "
                    >
                      {{ log.status }}
                    </Badge>
                  </TableCell>
                  <TableCell class="text-xs text-muted-foreground">
                    {{ log.latencyMs }} ms · {{ log.retryCount }}/{{ log.maxRetries }}
                  </TableCell>
                  <TableCell class="max-w-xs truncate text-xs text-destructive">
                    {{ log.errorCode ? `${log.errorCode}: ${log.errorMessage ?? ''}` : '-' }}
                  </TableCell>
                  <TableCell class="text-xs text-muted-foreground">
                    <UtcDateTime :value="log.createdAt" />
                  </TableCell>
                  <TableCell class="text-right">
                    <IdempotentButton
                      v-if="canWrite && log.status === 'FAILED'"
                      size="sm"
                      variant="outline"
                      @click="retryDeliveryLog(log)"
                    >
                      <RotateCcw class="mr-1 h-3.5 w-3.5" />
                      重发
                    </IdempotentButton>
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>共 {{ logsTotal }} 条记录，第 {{ logsPage }} 页</span>
            <div class="flex gap-2">
              <Button
                size="sm"
                variant="outline"
                :disabled="logsPage <= 1"
                @click="loadDeliveryLogs(logsPage - 1)"
              >
                上一页
              </Button>
              <Button
                size="sm"
                variant="outline"
                :disabled="logsPage * logsPageSize >= logsTotal"
                @click="loadDeliveryLogs(logsPage + 1)"
              >
                下一页
              </Button>
            </div>
          </div>
        </div>
      </CardContent>
    </Card>

    <!-- Edit Template Dialog -->
    <Dialog v-model:open="editOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>编辑通知模板：{{ editForm.eventType }} / {{ editForm.channel }}</DialogTitle>
          <DialogDescription>支持 &#123;&#123;bizNo&#125;&#125;、&#123;&#123;orderNo&#125;&#125;、&#123;&#123;amountYuan&#125;&#125; 等占位符变量。</DialogDescription>
        </DialogHeader>
        <div class="space-y-3 py-2">
          <label class="flex items-center gap-2 text-sm">
            <input v-model="editForm.enabled" type="checkbox" class="h-4 w-4" />
            启用该渠道通知
          </label>
          <div>
            <label class="mb-1 block text-xs font-medium">标题模板</label>
            <Input v-model="editForm.titleTemplate" />
          </div>
          <div>
            <label class="mb-1 block text-xs font-medium">正文模板</label>
            <textarea
              v-model="editForm.contentTemplate"
              rows="3"
              class="w-full rounded-md border border-input bg-background px-3 py-2 text-sm"
            />
          </div>
          <div v-if="editForm.channel === 'SMS'">
            <label class="mb-1 block text-xs font-medium">外部短信模板编码 (smsTemplateCode)</label>
            <Input v-model="editForm.smsTemplateCode" placeholder="如 SMS_ORDER_PAID" />
          </div>
          <div v-if="editForm.channel === 'SMS' || editForm.channel === 'EMAIL'">
            <label class="mb-1 block text-xs font-medium">签名 / 发件别名 (signName)</label>
            <Input v-model="editForm.signName" placeholder="如 LedgerMall" />
          </div>
          <div v-if="editForm.channel === 'WEBHOOK'">
            <label class="mb-1 block text-xs font-medium">Webhook 目标格式 (DINGTALK / WECOM / FEISHU / GENERIC)</label>
            <Input v-model="editForm.webhookTarget" placeholder="GENERIC" />
          </div>
          <div>
            <label class="mb-1 block text-xs font-medium">备注</label>
            <Input v-model="editForm.remark" />
          </div>
          <div class="flex justify-end gap-2 pt-2">
            <Button variant="outline" @click="editOpen = false">取消</Button>
            <Button :disabled="editSaving" @click="saveTemplate">保存</Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>

    <!-- Test Send Dialog -->
    <Dialog v-model:open="testOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>测试发送：{{ testForm.eventType }} / {{ testForm.channel }}</DialogTitle>
          <DialogDescription>渲染模板并触发一次测试投递。</DialogDescription>
        </DialogHeader>
        <div class="space-y-3 py-2">
          <div>
            <label class="mb-1 block text-xs font-medium">目标手机号 / 邮箱（可选）</label>
            <Input v-model="testForm.target" placeholder="如 13800138000 或 ops@example.com" />
          </div>
          <div>
            <label class="mb-1 block text-xs font-medium">业务单号</label>
            <Input v-model="testForm.bizNo" />
          </div>
          <div>
            <label class="mb-1 block text-xs font-medium">模板变量 (JSON)</label>
            <textarea
              v-model="testForm.variablesJson"
              rows="3"
              class="w-full rounded-md border border-input bg-background px-3 py-2 font-mono text-xs"
            />
          </div>
          <div v-if="testResult" class="rounded-md border border-border bg-muted/40 p-3 text-xs">
            <div class="flex items-center gap-1.5 font-medium">
              <CheckCircle2 v-if="testResult.success" class="h-4 w-4 text-emerald-600" />
              <XCircle v-else class="h-4 w-4 text-destructive" />
              <span>{{ testResult.success ? '发送成功' : `发送失败 (${testResult.errorCode})` }}</span>
              <span class="text-muted-foreground">({{ testResult.provider }}, {{ testResult.latencyMs }} ms)</span>
            </div>
            <div class="mt-1.5 text-muted-foreground">渲染标题：{{ testResult.renderedTitle }}</div>
            <div class="mt-0.5 text-muted-foreground">渲染正文：{{ testResult.renderedContent }}</div>
            <div v-if="testResult.errorMessage" class="mt-1 text-destructive">{{ testResult.errorMessage }}</div>
          </div>
          <div class="flex justify-end gap-2 pt-2">
            <Button variant="outline" @click="testOpen = false">关闭</Button>
            <Button :disabled="testSending" @click="runTestSend">
              <Bell class="mr-1.5 h-3.5 w-3.5" />
              立即测试发送
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { Landmark, Pencil, Plus, RefreshCw, ShieldCheck, Star, Trash2 } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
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
  toast,
} from '@ledgermall/ui'
import type { PayoutAccountView, PayoutChannelType } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const accounts = shallowRef<PayoutAccountView[]>([])

const dialogOpen = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const formError = ref('')
const editingAccount = shallowRef<PayoutAccountView | null>(null)
const form = reactive({
  channelType: 'BANK_CARD' as PayoutChannelType,
  accountName: '',
  accountHolder: '',
  accountIdentifier: '',
  alipayIdentityType: 'ALIPAY_LOGON_ID',
  isDefault: true,
})

const disableOpen = ref(false)
const disableTarget = shallowRef<PayoutAccountView | null>(null)

function channelLabel(ct: PayoutChannelType): string {
  switch (ct) {
    case 'WECHAT_TRANSFER':
      return '微信商家转账 (OpenID)'
    case 'ALIPAY_TRANSFER':
      return '支付宝单笔转账'
    default:
      return '对公/结算银行卡'
  }
}

function identifierLabel(ct: PayoutChannelType): string {
  switch (ct) {
    case 'WECHAT_TRANSFER':
      return '商户收款微信 OpenID'
    case 'ALIPAY_TRANSFER':
      return '支付宝登录账号 / PID (identity)'
    default:
      return '银行卡号'
  }
}

async function fetchAccounts() {
  loading.value = true
  errorMessage.value = ''
  try {
    accounts.value = await api.listPayoutAccounts()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载收款账户失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  dialogMode.value = 'create'
  editingAccount.value = null
  formError.value = ''
  form.channelType = 'BANK_CARD'
  form.accountName = ''
  form.accountHolder = ''
  form.accountIdentifier = ''
  form.alipayIdentityType = 'ALIPAY_LOGON_ID'
  form.isDefault = accounts.value.length === 0
  dialogOpen.value = true
}

function openEdit(item: PayoutAccountView) {
  dialogMode.value = 'edit'
  editingAccount.value = item
  formError.value = ''
  form.channelType = item.channelType
  form.accountName = item.accountName
  form.accountHolder = item.accountHolder
  form.accountIdentifier = ''
  const meta = item.extraMeta as Record<string, unknown> | null | undefined
  form.alipayIdentityType =
    typeof meta?.identityType === 'string' ? meta.identityType : 'ALIPAY_LOGON_ID'
  form.isDefault = item.isDefault
  dialogOpen.value = true
}

async function submitForm() {
  formError.value = ''
  if (!form.accountName.trim() || !form.accountHolder.trim()) {
    formError.value = '请填写账户显示名称与真实户名/姓名'
    return
  }
  const extraMeta =
    form.channelType === 'ALIPAY_TRANSFER'
      ? { identityType: form.alipayIdentityType }
      : undefined

  try {
    if (dialogMode.value === 'create') {
      if (!form.accountIdentifier.trim()) {
        formError.value = `请填写${identifierLabel(form.channelType)}`
        return
      }
      await api.createPayoutAccount({
        channelType: form.channelType,
        accountName: form.accountName.trim(),
        accountHolder: form.accountHolder.trim(),
        accountIdentifier: form.accountIdentifier.trim(),
        ...(extraMeta ? { extraMeta } : {}),
        isDefault: form.isDefault,
      })
      toast.success('新增收款账户成功（敏感标识已 AES-256-GCM 加密存储）')
    } else if (editingAccount.value) {
      await api.updatePayoutAccount(editingAccount.value.accountNo, {
        accountName: form.accountName.trim(),
        accountHolder: form.accountHolder.trim(),
        ...(form.accountIdentifier.trim()
          ? { accountIdentifier: form.accountIdentifier.trim() }
          : {}),
        ...(extraMeta ? { extraMeta } : {}),
        version: editingAccount.value.version,
      })
      toast.success('收款账户更新成功')
    }
    dialogOpen.value = false
    await fetchAccounts()
  } catch (error) {
    if (error instanceof ApiError) {
      formError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    formError.value = error instanceof Error ? error.message : '保存收款账户失败'
  }
}

async function handleSetDefault(item: PayoutAccountView) {
  try {
    await api.setDefaultPayoutAccount(item.accountNo)
    toast.success(`已将 ${item.accountName} 设为默认打款账户`)
    await fetchAccounts()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '设置默认账户失败')
  }
}

function triggerDisable(item: PayoutAccountView) {
  disableTarget.value = item
  disableOpen.value = true
}

async function confirmDisable() {
  if (!disableTarget.value) return
  await api.disablePayoutAccount(disableTarget.value.accountNo)
  toast.success(`已停用收款账户 ${disableTarget.value.accountNo}`)
  await fetchAccounts()
}

onMounted(() => {
  void fetchAccounts()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">多渠道收款账户管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          支持银行卡、微信零钱（OpenID）及支付宝账号；敏感账号全程 AES-256-GCM 密文落库并仅返回脱敏摘要。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchAccounts">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新
        </Button>
        <Button type="button" data-testid="open-create-payout-account-btn" @click="openCreate">
          <Plus />
          新增收款账户
        </Button>
      </div>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchAccounts" />

    <Card v-else>
      <CardHeader>
        <CardTitle class="flex items-center gap-2 text-base">
          <ShieldCheck class="size-4 text-primary" />
          <span>已绑定收款账户列表（{{ accounts.length }}）</span>
        </CardTitle>
        <CardDescription>
          发起结算提现时可指定任一 ACTIVE 账户，或自动使用默认账户进行打款。
        </CardDescription>
      </CardHeader>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 3" :key="i" class="h-12 w-full" />
        </div>
        <div v-else-if="accounts.length === 0" class="p-6">
          <EmptyState
            title="暂未配置自定义收款账户"
            description="点击右上角新增银行卡、微信零钱或支付宝收款账户；未配置时提现将回退到入驻默认结算银行卡。"
            :icon="Landmark"
          />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>账户编号</TableHead>
              <TableHead>通道类型</TableHead>
              <TableHead>账户名称 / 户名</TableHead>
              <TableHead>脱敏标识</TableHead>
              <TableHead>状态</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="item in accounts"
              :key="item.accountNo"
              :data-testid="`payout-account-row-${item.accountNo}`"
            >
              <TableCell class="font-mono text-xs">
                <div class="font-semibold">{{ item.accountNo }}</div>
                <Badge v-if="item.isDefault" variant="success" class="mt-1">默认账户</Badge>
              </TableCell>
              <TableCell>
                <Badge variant="outline">{{ channelLabel(item.channelType) }}</Badge>
              </TableCell>
              <TableCell class="text-xs">
                <div class="font-medium text-foreground">{{ item.accountName }}</div>
                <div class="text-muted-foreground">{{ item.accountHolder }}</div>
              </TableCell>
              <TableCell class="font-mono text-xs" :data-testid="`payout-account-masked-${item.accountNo}`">
                {{ item.accountIdentifierMasked }}
              </TableCell>
              <TableCell>
                <StatusBadge :status="item.status" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-1.5">
                  <Button
                    v-if="item.status === 'ACTIVE' && !item.isDefault"
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`set-default-acc-${item.accountNo}`"
                    @click="handleSetDefault(item)"
                  >
                    <Star class="size-3.5" />
                    设为默认
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`edit-acc-${item.accountNo}`"
                    @click="openEdit(item)"
                  >
                    <Pencil class="size-3.5" />
                    编辑
                  </Button>
                  <Button
                    v-if="item.status === 'ACTIVE'"
                    type="button"
                    variant="destructive"
                    size="sm"
                    :data-testid="`disable-acc-${item.accountNo}`"
                    @click="triggerDisable(item)"
                  >
                    <Trash2 class="size-3.5" />
                    停用
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Dialog v-model:open="dialogOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>{{ dialogMode === 'create' ? '新增多渠道收款账户' : '编辑收款账户' }}</DialogTitle>
          <DialogDescription>
            系统使用后端 KMS/环境密钥加密保存真实收款标识，前端界面仅保留脱敏展示。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">打款通道类型</label>
            <Select
              v-model="form.channelType"
              :disabled="dialogMode === 'edit'"
              data-testid="payout-acc-channel-select"
              :options="[
                { label: '对公/个人银行卡 (BANK_CARD)', value: 'BANK_CARD' },
                { label: '微信商家转账 (WECHAT_TRANSFER)', value: 'WECHAT_TRANSFER' },
                { label: '支付宝单笔转账 (ALIPAY_TRANSFER)', value: 'ALIPAY_TRANSFER' },
              ]"
            />
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">账户名称 / 银行名 *</label>
              <Input v-model="form.accountName" placeholder="例如：招商银行 / 店主微信" data-testid="payout-acc-name" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">收款户名 / 实名姓名 *</label>
              <Input v-model="form.accountHolder" placeholder="与通道实名一致" data-testid="payout-acc-holder" />
            </div>
          </div>

          <div v-if="form.channelType === 'ALIPAY_TRANSFER'" class="space-y-1">
            <label class="text-xs font-medium text-foreground">支付宝收款账号类型 (identityType)</label>
            <Select
              v-model="form.alipayIdentityType"
              :options="[
                { label: '支付宝登录号（邮箱/手机）ALIPAY_LOGON_ID', value: 'ALIPAY_LOGON_ID' },
                { label: '支付宝会员 UID ALIPAY_USER_ID', value: 'ALIPAY_USER_ID' },
              ]"
            />
          </div>

          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">
              {{ identifierLabel(form.channelType) }} {{ dialogMode === 'create' ? '*' : '（留空表示不修改）' }}
            </label>
            <Input
              v-model="form.accountIdentifier"
              placeholder="明文提交后即刻密文加密落库"
              data-testid="payout-acc-identifier"
            />
          </div>

          <label v-if="dialogMode === 'create'" class="flex items-center gap-2 text-xs text-foreground">
            <input v-model="form.isDefault" type="checkbox" class="rounded border-border" />
            <span>设为默认收款账户</span>
          </label>

          <p
            v-if="formError"
            role="alert"
            class="rounded-xl border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ formError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="dialogOpen = false">取消</Button>
          <IdempotentButton data-testid="payout-acc-submit-btn" :action="submitForm">
            保存收款账户
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <ConfirmDialog
      v-model:open="disableOpen"
      title="确认停用该收款账户？"
      :description="`停用 ${disableTarget?.accountNo ?? ''} 后将不可用于新发起的提现申请，已有在途提现不受影响。`"
      tone="danger"
      confirm-text="确认停用"
      :on-confirm="confirmDisable"
    />
  </div>
</template>

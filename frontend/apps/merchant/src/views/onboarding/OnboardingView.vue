<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { ArrowLeft, CheckCircle2, KeyRound, Moon, RefreshCw, ShieldCheck, Store, Sun } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  IdempotentButton,
  Input,
  StatusBadge,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { ApplicationResult } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'

const api = getMerchantApi()
const { preferences } = useSettingsStore()

const idempotencyKey = ref(createIdempotencyKey('onboard'))
const commissionValid = ref(true)
const formError = ref('')
const receipt = shallowRef<ApplicationResult | null>(null)

const form = reactive({
  merchantCode: '',
  merchantName: '',
  businessLicenseNo: '',
  contactName: '',
  contactMobile: '',
  requestedCommissionBps: 500 as number | null,
  settlementBankName: '',
  settlementBankAccountHolder: '',
  settlementBankAccountNo: '',
  ownerUsername: '',
  ownerPassword: '',
})

function refreshIdempotencyKey() {
  idempotencyKey.value = createIdempotencyKey('onboard')
}

function validateForm(): string | null {
  if (!form.merchantCode.trim()) return '请输入商户编码'
  if (!form.merchantName.trim()) return '请输入商户名称'
  if (!form.businessLicenseNo.trim()) return '请输入统一社会信用代码 / 营业执照号'
  if (!form.contactName.trim()) return '请输入联系人姓名'
  if (!form.contactMobile.trim()) return '请输入联系电话'
  if (!commissionValid.value) return '请修正期望抽佣基点（0 ~ 5000 bps）'
  if (!form.settlementBankName.trim()) return '请输入结算开户行'
  if (!form.settlementBankAccountHolder.trim()) return '请输入结算户名'
  const cleanCard = form.settlementBankAccountNo.replace(/\s+/g, '')
  if (!/^\d{8,32}$/.test(cleanCard)) {
    return '结算银行卡号格式不正确，请输入 8~32 位数字卡号'
  }
  if (form.ownerUsername.trim().length < 3) {
    return '主管理员（OWNER）账号至少需要 3 个字符'
  }
  if (form.ownerPassword.length < 6) {
    return '主管理员（OWNER）密码至少需要 6 个字符'
  }
  return null
}

async function submitApplication() {
  formError.value = ''
  const validationErr = validateForm()
  if (validationErr) {
    formError.value = validationErr
    return
  }

  try {
    const cleanCard = form.settlementBankAccountNo.replace(/\s+/g, '')
    const result = await api.submitOnboardingApplication({
      idempotencyKey: idempotencyKey.value,
      merchantCode: form.merchantCode.trim(),
      merchantName: form.merchantName.trim(),
      businessLicenseNo: form.businessLicenseNo.trim(),
      contactName: form.contactName.trim(),
      contactMobile: form.contactMobile.trim(),
      settlementBankName: form.settlementBankName.trim(),
      settlementBankAccountHolder: form.settlementBankAccountHolder.trim(),
      settlementBankAccountNo: cleanCard,
      ownerUsername: form.ownerUsername.trim(),
      ownerPassword: form.ownerPassword,
      requestedCommissionBps: form.requestedCommissionBps ?? null,
    })
    receipt.value = result
    if (result.idempotentReplay) {
      toast.info(`幂等重放命中：返回既有申请单 ${result.application.applicationNo}`)
    } else {
      toast.success(`入驻申请 ${result.application.applicationNo} 提交成功`)
    }
  } catch (error) {
    if (error instanceof ApiError) {
      formError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    formError.value = error instanceof Error ? error.message : '提交入驻申请失败'
  }
}

onMounted(() => {
  document.title = '商户入驻申请 · LedgerMall Merchant'
})
</script>

<template>
  <main class="min-h-dvh bg-background px-4 py-10 sm:px-6">
    <div class="mx-auto max-w-3xl space-y-6">
      <div class="flex flex-wrap items-center justify-between gap-4">
        <div class="flex items-center gap-3">
          <span class="grid size-10 place-items-center rounded-xl bg-primary text-primary-foreground shadow-sm">
            <Store class="size-5" />
          </span>
          <div>
            <h1 class="text-2xl font-semibold tracking-tight text-foreground">B2B2C 平台商户公开入驻</h1>
            <p class="text-sm text-muted-foreground">
              免登提交入驻资料；银行卡号由后端 AES-GCM 加密存储并仅回显脱敏卡号。
            </p>
          </div>
        </div>

        <div class="flex items-center gap-2">
          <Button
            type="button"
            variant="outline"
            size="icon"
            :aria-label="preferences.dark ? '切换到浅色模式' : '切换到深色模式'"
            @click="preferences.dark = !preferences.dark"
          >
            <Sun v-if="preferences.dark" />
            <Moon v-else />
          </Button>
          <RouterLink to="/login">
            <Button type="button" variant="outline" size="sm">
              <ArrowLeft />
              返回商户登录
            </Button>
          </RouterLink>
        </div>
      </div>

      <!-- Receipt Card -->
      <Card
        v-if="receipt"
        data-testid="onboarding-receipt-card"
        class="border-success/35 bg-success/5"
      >
        <CardHeader>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <CheckCircle2 class="size-5 text-success" />
              <CardTitle class="text-lg">入驻申请已受理</CardTitle>
            </div>
            <div class="flex items-center gap-2">
              <Badge
                v-if="receipt.idempotentReplay"
                variant="info"
                data-testid="onboarding-replay-badge"
              >
                幂等重放命中（idempotentReplay）
              </Badge>
              <StatusBadge :status="receipt.application.status" data-testid="onboarding-receipt-status" />
            </div>
          </div>
          <CardDescription>
            请妥善保存申请单号，等待平台审核通过后即可使用设置的 OWNER 主管理员账号登录。
          </CardDescription>
        </CardHeader>
        <CardContent class="grid gap-3 text-sm sm:grid-cols-2">
          <div class="rounded-lg border border-border bg-card p-3">
            <p class="text-xs text-muted-foreground">入驻申请单号</p>
            <p class="mt-1 font-mono font-semibold text-foreground" data-testid="onboarding-receipt-no">
              {{ receipt.application.applicationNo }}
            </p>
          </div>
          <div class="rounded-lg border border-border bg-card p-3">
            <p class="text-xs text-muted-foreground">商户编码 / 名称</p>
            <p class="mt-1 font-medium text-foreground">
              {{ receipt.application.merchantCode }} · {{ receipt.application.merchantName }}
            </p>
          </div>
          <div class="rounded-lg border border-border bg-card p-3">
            <p class="text-xs text-muted-foreground">脱敏结算银行卡号（服务端脱敏回显）</p>
            <p class="mt-1 font-mono font-semibold text-foreground" data-testid="onboarding-receipt-masked-bank">
              {{ receipt.application.settlementBankAccountMasked }}
            </p>
            <p class="mt-0.5 text-xs text-muted-foreground">
              {{ receipt.application.settlementBankName }} · {{ receipt.application.settlementBankAccountHolder }}
            </p>
          </div>
          <div class="rounded-lg border border-border bg-card p-3">
            <p class="text-xs text-muted-foreground">提交时间（UTC）</p>
            <p class="mt-1 text-foreground">
              <UtcDateTime :value="receipt.application.createdAt" />
            </p>
          </div>
        </CardContent>
      </Card>

      <!-- Step 1: Subject Info -->
      <Card>
        <CardHeader>
          <CardTitle class="text-base">1. 商户主体信息</CardTitle>
          <CardDescription>填写店铺基础资质与联系人信息</CardDescription>
        </CardHeader>
        <CardContent class="grid gap-4 sm:grid-cols-2">
          <div class="space-y-1.5">
            <label for="ob-merchant-code" class="text-xs font-medium text-foreground">商户编码 *</label>
            <Input
              id="ob-merchant-code"
              v-model="form.merchantCode"
              data-testid="ob-merchant-code"
              placeholder="如 MCH_ALPHA"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-merchant-name" class="text-xs font-medium text-foreground">商户名称 *</label>
            <Input
              id="ob-merchant-name"
              v-model="form.merchantName"
              data-testid="ob-merchant-name"
              placeholder="如 阿尔法旗舰严选"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-license-no" class="text-xs font-medium text-foreground">统一社会信用代码 / 证照号 *</label>
            <Input
              id="ob-license-no"
              v-model="form.businessLicenseNo"
              data-testid="ob-license-no"
              placeholder="如 91330100MA2XXXXX"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-contact-name" class="text-xs font-medium text-foreground">联系人姓名 *</label>
            <Input
              id="ob-contact-name"
              v-model="form.contactName"
              data-testid="ob-contact-name"
              placeholder="如 张三"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-contact-mobile" class="text-xs font-medium text-foreground">联系电话 *</label>
            <Input
              id="ob-contact-mobile"
              v-model="form.contactMobile"
              data-testid="ob-contact-mobile"
              placeholder="如 13800138000"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-commission-bps" class="text-xs font-medium text-foreground">期望抽佣率（bps，可选）</label>
            <BpsInput
              id="ob-commission-bps"
              v-model="form.requestedCommissionBps"
              data-testid="ob-commission-bps"
              :min="0"
              :max="5000"
              @update:valid="commissionValid = $event"
            />
          </div>
        </CardContent>
      </Card>

      <!-- Step 2: Settlement Bank -->
      <Card>
        <CardHeader>
          <div class="flex items-center justify-between gap-2">
            <div>
              <CardTitle class="text-base">2. 结算银行账户信息</CardTitle>
              <CardDescription>用于后续提现打款清算，明文卡号仅加密传输与存储</CardDescription>
            </div>
            <Badge variant="neutral" class="gap-1">
              <ShieldCheck class="size-3.5" />
              AES-GCM 脱敏保护
            </Badge>
          </div>
        </CardHeader>
        <CardContent class="grid gap-4 sm:grid-cols-2">
          <div class="space-y-1.5">
            <label for="ob-bank-name" class="text-xs font-medium text-foreground">开户行名称 *</label>
            <Input
              id="ob-bank-name"
              v-model="form.settlementBankName"
              data-testid="ob-bank-name"
              placeholder="如 招商银行杭州分行"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-bank-holder" class="text-xs font-medium text-foreground">账户户名 *</label>
            <Input
              id="ob-bank-holder"
              v-model="form.settlementBankAccountHolder"
              data-testid="ob-bank-holder"
              placeholder="如 阿尔法电子商务有限公司"
            />
          </div>
          <div class="space-y-1.5 sm:col-span-2">
            <label for="ob-bank-no" class="text-xs font-medium text-foreground">结算银行卡号（8~32 位数字）*</label>
            <Input
              id="ob-bank-no"
              v-model="form.settlementBankAccountNo"
              data-testid="ob-bank-no"
              inputmode="numeric"
              placeholder="请输入结算银行卡号，提交后仅回显脱敏卡号"
            />
          </div>
        </CardContent>
      </Card>

      <!-- Step 3: OWNER Account -->
      <Card>
        <CardHeader>
          <CardTitle class="text-base">3. 初始主管理员（OWNER）账号</CardTitle>
          <CardDescription>审核通过后用于登录商户工作台并创建子操作员</CardDescription>
        </CardHeader>
        <CardContent class="grid gap-4 sm:grid-cols-2">
          <div class="space-y-1.5">
            <label for="ob-owner-username" class="text-xs font-medium text-foreground">OWNER 登录账号 *</label>
            <Input
              id="ob-owner-username"
              v-model="form.ownerUsername"
              data-testid="ob-owner-username"
              placeholder="至少 3 个字符，如 alpha_owner"
            />
          </div>
          <div class="space-y-1.5">
            <label for="ob-owner-password" class="text-xs font-medium text-foreground">OWNER 登录密码 *</label>
            <Input
              id="ob-owner-password"
              v-model="form.ownerPassword"
              data-testid="ob-owner-password"
              type="password"
              placeholder="至少 6 位密码"
            />
          </div>
        </CardContent>
      </Card>

      <!-- Submit & Idempotency Bar -->
      <Card>
        <CardContent class="space-y-4 p-5">
          <div class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border bg-muted/40 px-3 py-2 text-xs">
            <div class="flex items-center gap-2 min-w-0">
              <KeyRound class="size-3.5 shrink-0 text-muted-foreground" />
              <span class="text-muted-foreground">当前幂等键：</span>
              <code class="truncate font-mono text-foreground" data-testid="ob-idempotency-key">{{ idempotencyKey }}</code>
            </div>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              class="h-7 px-2 text-xs"
              data-testid="ob-refresh-idem-btn"
              @click="refreshIdempotencyKey"
            >
              <RefreshCw class="size-3" />
              换新幂等键
            </Button>
          </div>

          <p
            v-if="formError"
            role="alert"
            data-testid="onboarding-error-alert"
            class="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger"
          >
            {{ formError }}
          </p>

          <div class="flex flex-wrap items-center justify-end gap-3">
            <IdempotentButton
              data-testid="ob-submit-btn"
              :action="submitApplication"
            >
              提交商户入驻申请
            </IdempotentButton>
          </div>
        </CardContent>
      </Card>
    </div>
  </main>
</template>

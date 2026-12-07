<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Lock, Phone, ShoppingBag, User } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  IdempotentButton,
  Input,
  toast,
} from '@ledgermall/ui'
import type { PlatformAgreementView } from '@/api/storefrontClient'
import { safeRedirect } from '@/router'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { bindPendingInviteCodeIfAny, captureInviteCodeFromQuery, getPendingInviteCode } from '@/utils/inviteCode'
import CaptchaModal from '@/components/CaptchaModal.vue'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const cart = useCartStore()

const agreements = shallowRef<PlatformAgreementView[]>([])

const form = reactive({
  mobile: '',
  nickname: '',
  password: '',
  confirmPassword: '',
})
const errorMessage = ref('')
const submitting = ref(false)
const registerCaptchaEnabled = ref(false)
const captchaOpen = ref(false)
const captchaHint = ref('')

const pendingInviteCode = ref('')

async function handleRegister(captcha?: { captchaId: string; captchaCode: string }) {
  if (submitting.value) return
  errorMessage.value = ''
  captchaHint.value = ''
  const mobile = form.mobile.trim()
  const nickname = form.nickname.trim()

  if (!/^1[3-9][0-9]{9}$/.test(mobile)) {
    errorMessage.value = '请输入有效的 11 位中国大陆手机号'
    return
  }
  if (form.password.length < 6) {
    errorMessage.value = '密码长度至少为 6 位'
    return
  }
  if (form.password !== form.confirmPassword) {
    errorMessage.value = '两次输入的密码不一致'
    return
  }
  if (registerCaptchaEnabled.value && !captcha) {
    captchaOpen.value = true
    return
  }

  submitting.value = true
  try {
    await auth.register({
      mobile,
      password: form.password,
      ...(nickname ? { nickname } : {}),
      ...(captcha ?? {}),
    })
    captchaOpen.value = false
    await auth.login({
      mobile,
      password: form.password,
    })
    void cart.fetchCart().catch(() => {})
    await bindPendingInviteCodeIfAny(api)
    toast.success('注册并登录成功')
    await router.replace(safeRedirect(route.query.redirect))
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_CAPTCHA_REQUIRED' || error.errorCode === 'MALL_CAPTCHA_INVALID') {
        captchaHint.value = error.errorCode === 'MALL_CAPTCHA_INVALID' ? '验证码错误或已过期，请重试' : ''
        captchaOpen.value = true
      }
      errorMessage.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    errorMessage.value = error instanceof Error ? error.message : '注册失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  captureInviteCodeFromQuery(route.query)
  pendingInviteCode.value = getPendingInviteCode()
  void api
    .listStoreAgreements()
    .then((res) => {
      agreements.value = res.items
    })
    .catch(() => {})
  void api
    .getCaptchaPolicy()
    .then((policy) => {
      registerCaptchaEnabled.value = policy.registerCaptchaEnabled
    })
    .catch(() => {})
})
</script>

<template>
  <div class="flex min-h-dvh items-center justify-center bg-background px-4 py-10">
    <div class="w-full max-w-md space-y-5">
      <div class="flex items-center justify-between">
        <RouterLink to="/" class="inline-flex items-center gap-1.5 text-xs font-medium text-muted-foreground hover:text-foreground">
          <ArrowLeft class="size-3.5" />
          返回商城首页
        </RouterLink>
        <div class="flex items-center gap-2 text-xs text-muted-foreground">
          <ShoppingBag class="size-3.5 text-primary" />
          <span>LedgerMall 会员注册</span>
        </div>
      </div>

      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader class="space-y-1.5">
          <CardTitle class="text-xl font-semibold tracking-tight">注册会员账号</CardTitle>
          <CardDescription>
            注册后即可下单购物、领取优惠券及追踪物流售后进度。
          </CardDescription>
        </CardHeader>
        <CardContent>
          <form class="space-y-4" @submit.prevent="() => handleRegister()">
            <div class="space-y-1.5">
              <label for="reg-mobile" class="block text-xs font-medium text-foreground">
                手机号 <span class="text-danger">*</span>
              </label>
              <div class="relative">
                <Phone class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="reg-mobile"
                  v-model="form.mobile"
                  type="tel"
                  placeholder="1[3-9]xxxxxxxxx"
                  class="pl-9"
                  data-testid="reg-mobile"
                />
              </div>
            </div>

            <div class="space-y-1.5">
              <label for="reg-nickname" class="block text-xs font-medium text-foreground">
                昵称（选填）
              </label>
              <div class="relative">
                <User class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="reg-nickname"
                  v-model="form.nickname"
                  type="text"
                  placeholder="例如：极简买家"
                  class="pl-9"
                  data-testid="reg-nickname"
                />
              </div>
            </div>

            <div class="space-y-1.5">
              <label for="reg-password" class="block text-xs font-medium text-foreground">
                登录密码 <span class="text-danger">*</span>
              </label>
              <div class="relative">
                <Lock class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="reg-password"
                  v-model="form.password"
                  type="password"
                  placeholder="至少 6 位字符"
                  class="pl-9"
                  data-testid="reg-password"
                />
              </div>
            </div>

            <div class="space-y-1.5">
              <label for="reg-confirm" class="block text-xs font-medium text-foreground">
                确认密码 <span class="text-danger">*</span>
              </label>
              <div class="relative">
                <Lock class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="reg-confirm"
                  v-model="form.confirmPassword"
                  type="password"
                  placeholder="再次输入登录密码"
                  class="pl-9"
                  data-testid="reg-confirm"
                />
              </div>
            </div>

            <p
              v-if="errorMessage"
              role="alert"
              data-testid="register-error"
              class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
            >
              {{ errorMessage }}
            </p>

            <IdempotentButton
              type="button"
              class="w-full"
              :loading="submitting"
              :action="() => handleRegister()"
              data-testid="reg-submit"
            >
              注册并自动登录
            </IdempotentButton>

            <CaptchaModal
              v-model:open="captchaOpen"
              title="注册安全验证"
              description="请输入图形验证码以完成新会员注册。"
              :error-hint="captchaHint"
              @confirm="handleRegister"
            />

            <div v-if="agreements.length > 0" class="text-center text-[11px] text-muted-foreground" data-testid="register-agreements">
              注册即表示您已阅读并同意
              <template v-for="(ag, idx) in agreements" :key="ag.agreementCode">
                <span v-if="idx > 0">、</span>
                <RouterLink :to="`/agreements/${ag.agreementCode}`" class="text-primary hover:underline">
                  《{{ ag.title }}》
                </RouterLink>
              </template>
            </div>
          </form>

          <div class="mt-5 flex items-center justify-between border-t border-border pt-4 text-xs text-muted-foreground">
            <span>已有账号？</span>
            <RouterLink
              :to="{ name: 'login', query: route.query.redirect ? { redirect: route.query.redirect } : undefined }"
              class="font-medium text-primary hover:underline"
            >
              前往登录
            </RouterLink>
          </div>
        </CardContent>
      </Card>
    </div>
  </div>
</template>

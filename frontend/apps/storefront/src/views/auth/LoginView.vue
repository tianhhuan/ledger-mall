<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Lock, Phone, ShoppingBag } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  IdempotentButton,
  Input,
  toast,
} from '@ledgermall/ui'
import { safeRedirect } from '@/router'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { bindPendingInviteCodeIfAny, captureInviteCodeFromQuery, getPendingInviteCode } from '@/utils/inviteCode'
import CaptchaModal from '@/components/CaptchaModal.vue'

const route = useRoute()
const router = useRouter()
const auth = useMemberAuthStore()
const cart = useCartStore()

const form = reactive({
  mobile: typeof route.query.mobile === 'string' ? route.query.mobile : '',
  password: '',
})
const errorMessage = ref('')
const submitting = ref(false)
const captchaOpen = ref(false)
const captchaHint = ref('')

const kickedNotice = computed(() =>
  route.query.kicked === '1'
    ? auth.kickedMessage || '登录会话已失效，请重新登录'
    : '',
)
const pendingInviteCode = computed(() => {
  captureInviteCodeFromQuery(route.query)
  return getPendingInviteCode()
})

async function handleLogin(captcha?: { captchaId: string; captchaCode: string }) {
  if (submitting.value) return
  errorMessage.value = ''
  captchaHint.value = ''
  const mobile = form.mobile.trim()
  if (!mobile || !form.password) {
    errorMessage.value = '请输入手机号和密码'
    return
  }
  submitting.value = true
  try {
    await auth.login({
      mobile,
      password: form.password,
      ...(captcha ?? {}),
    })
    captchaOpen.value = false
    void cart.fetchCart().catch(() => {})
    await bindPendingInviteCodeIfAny(getStorefrontApi())
    toast.success('登录成功')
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
    errorMessage.value = error instanceof Error ? error.message : '登录失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}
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
          <span>LedgerMall 会员通行证</span>
        </div>
      </div>

      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader class="space-y-1.5">
          <CardTitle class="text-xl font-semibold tracking-tight">登录 LedgerMall</CardTitle>
          <CardDescription>
            使用注册手机号登录，同步购物车、优惠券与订单售后状态。
          </CardDescription>
        </CardHeader>
        <CardContent>
          <form class="space-y-4" @submit.prevent="() => handleLogin()">
            <div
              v-if="pendingInviteCode"
              role="status"
              data-testid="pending-invite-notice"
              class="rounded-xl border border-primary/30 bg-primary/5 px-3.5 py-2.5 text-xs text-primary"
            >
              检测到推荐邀请码 <span class="font-mono font-semibold">{{ pendingInviteCode }}</span>，登录后将自动绑定推荐关系。
            </div>

            <div
              v-if="kickedNotice"
              role="status"
              data-testid="kicked-notice"
              class="rounded-xl border border-warning/30 bg-warning/10 px-3.5 py-2.5 text-xs text-warning"
            >
              {{ kickedNotice }}
            </div>

            <div class="space-y-1.5">
              <label for="login-mobile" class="block text-xs font-medium text-foreground">
                手机号
              </label>
              <div class="relative">
                <Phone class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="login-mobile"
                  v-model="form.mobile"
                  type="tel"
                  autocomplete="tel"
                  placeholder="请输入 11 位手机号"
                  class="pl-9"
                  data-testid="login-mobile"
                />
              </div>
            </div>

            <div class="space-y-1.5">
              <label for="login-password" class="block text-xs font-medium text-foreground">
                密码
              </label>
              <div class="relative">
                <Lock class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
                <Input
                  id="login-password"
                  v-model="form.password"
                  type="password"
                  autocomplete="current-password"
                  placeholder="请输入登录密码"
                  class="pl-9"
                  data-testid="login-password"
                />
              </div>
            </div>

            <p
              v-if="errorMessage"
              role="alert"
              data-testid="login-error"
              class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
            >
              {{ errorMessage }}
            </p>

            <IdempotentButton
              type="button"
              class="w-full"
              :loading="submitting"
              :action="() => handleLogin()"
              data-testid="login-submit"
            >
              登录
            </IdempotentButton>
          </form>

          <CaptchaModal
            v-model:open="captchaOpen"
            title="登录安全验证"
            description="检测到连续登录失败或风控要求，请输入图形验证码继续登录。"
            :error-hint="captchaHint"
            @confirm="handleLogin"
          />

          <div class="mt-5 flex items-center justify-between border-t border-border pt-4 text-xs text-muted-foreground">
            <span>还没有会员账号？</span>
            <RouterLink
              :to="{ name: 'register', query: route.query.redirect ? { redirect: route.query.redirect } : undefined }"
              class="font-medium text-primary hover:underline"
              data-testid="to-register-link"
            >
              立即注册
            </RouterLink>
          </div>
        </CardContent>
      </Card>
    </div>
  </div>
</template>

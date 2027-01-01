<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Lock, MessageCircle, Phone, ShoppingBag } from '@lucide/vue'
import { ApiError, safeHttpUrl } from '@ledgermall/api'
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
import { isWechatBrowser } from '@/utils/wechat'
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
const wechatLoading = ref(false)
const captchaOpen = ref(false)
const captchaHint = ref('')
const inWechatBrowser = computed(() => isWechatBrowser())
const pendingWechatBindTicket = ref('')
const pendingWechatNickname = ref('')
const quickBindForm = reactive({
  mobile: '',
  password: '',
})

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

async function finishLoginRedirect() {
  void cart.fetchCart().catch(() => {})
  await bindPendingInviteCodeIfAny(getStorefrontApi())
  toast.success('登录成功')
  await router.replace(safeRedirect(route.query.redirect))
}

async function handleWechatOneClickLogin() {
  if (wechatLoading.value) return
  errorMessage.value = ''
  wechatLoading.value = true
  try {
    const api = getStorefrontApi()
    const redirectUri = typeof window !== 'undefined' ? window.location.href : '/login'
    const res = await api.getWechatAuthorizeUrl({
      redirectUri,
      scope: 'snsapi_userinfo',
      state: 'login',
    })
    const safeUrl = safeHttpUrl(res.authorizeUrl)
    if (!res.configured || !safeUrl) {
      errorMessage.value = '当前环境未配置有效的微信公众号 OAuth 授权地址（APP_MODULE_MALL_WECHAT_MP_APP_ID）'
      return
    }
    if (typeof window !== 'undefined') {
      window.location.href = safeUrl
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '发起微信授权失败'
  } finally {
    wechatLoading.value = false
  }
}

async function exchangeWechatCode(code: string) {
  wechatLoading.value = true
  errorMessage.value = ''
  try {
    const res = await getStorefrontApi().wechatMpLogin(code, 'H5')
    auth.applyWechatOAuthLogin(res)
    if (res.bound) {
      await finishLoginRedirect()
      return
    }
    pendingWechatBindTicket.value = res.bindTicket ?? ''
    pendingWechatNickname.value = res.oauth.nickname ?? ''
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '微信授权登录失败'
  } finally {
    wechatLoading.value = false
  }
}

async function handleWechatQuickBind() {
  if (!pendingWechatBindTicket.value) return
  const mobile = quickBindForm.mobile.trim()
  if (!mobile) {
    errorMessage.value = '请输入手机号以完成微信绑定'
    return
  }
  wechatLoading.value = true
  errorMessage.value = ''
  try {
    const res = await getStorefrontApi().wechatQuickBind({
      bindTicket: pendingWechatBindTicket.value,
      mobile,
      password: quickBindForm.password || undefined,
      nickname: pendingWechatNickname.value || undefined,
      channel: 'H5',
    })
    auth.applyWechatOAuthLogin(res)
    pendingWechatBindTicket.value = ''
    await finishLoginRedirect()
  } catch (error) {
    if (error instanceof ApiError) {
      errorMessage.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    errorMessage.value = error instanceof Error ? error.message : '手机号快捷绑定失败'
  } finally {
    wechatLoading.value = false
  }
}

onMounted(() => {
  const code = typeof route.query.code === 'string' ? route.query.code.trim() : ''
  if (code) {
    void exchangeWechatCode(code)
  }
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

            <Button
              v-if="inWechatBrowser && !pendingWechatBindTicket"
              type="button"
              variant="outline"
              class="w-full border-success/40 text-success hover:bg-success/10"
              :disabled="wechatLoading"
              data-testid="wechat-one-click-login-btn"
              @click="handleWechatOneClickLogin"
            >
              <MessageCircle class="size-4" />
              {{ wechatLoading ? '正在微信授权...' : '微信一键登录' }}
            </Button>
          </form>

          <form
            v-if="pendingWechatBindTicket"
            class="mt-4 space-y-3 rounded-xl border border-primary/30 bg-primary/5 p-4"
            data-testid="wechat-quick-bind-form"
            @submit.prevent="handleWechatQuickBind"
          >
            <p class="text-xs font-medium text-foreground">
              微信授权成功{{ pendingWechatNickname ? `（${pendingWechatNickname}）` : '' }}，请绑定手机号完成登录
            </p>
            <Input
              v-model="quickBindForm.mobile"
              type="tel"
              placeholder="请输入 11 位手机号"
              data-testid="wechat-quick-bind-mobile"
            />
            <Input
              v-model="quickBindForm.password"
              type="password"
              placeholder="老用户请输入原密码（新用户可留空或设置密码）"
              data-testid="wechat-quick-bind-password"
            />
            <Button type="submit" class="w-full" :disabled="wechatLoading" data-testid="wechat-quick-bind-submit">
              确认绑定并登录
            </Button>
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

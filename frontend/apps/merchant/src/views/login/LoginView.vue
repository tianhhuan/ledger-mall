<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Eye, EyeOff, Moon, ShieldAlert, Store, Sun } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import { Button, Input } from '@ledgermall/ui'
import { safeRedirect } from '@/router'
import { useMerchantAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'

const route = useRoute()
const router = useRouter()
const auth = useMerchantAuthStore()
const { preferences } = useSettingsStore()

const username = ref('')
const password = ref('')
const showPassword = ref(false)
const submitting = ref(false)
const formError = ref('')
const isFrozenError = ref(false)

const kickedNotice = computed(() => {
  if (auth.kickedMessage) return auth.kickedMessage
  if (route.query.kicked === '1') {
    return '会话已失效或账号/商户已被冻结，请重新登录'
  }
  return ''
})

const canSubmit = computed(
  () => !submitting.value && username.value.trim().length > 0 && password.value.length > 0,
)

async function handleSubmit() {
  if (!canSubmit.value) return
  submitting.value = true
  formError.value = ''
  isFrozenError.value = false
  try {
    await auth.login({
      username: username.value.trim(),
      password: password.value,
    })
    await router.replace(safeRedirect(route.query.redirect))
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.status === 403 || error.errorCode === 'MALL_MERCHANT_FROZEN') {
        isFrozenError.value = true
        formError.value = `账号或商户已被冻结/停用（${error.errorCode ?? '403'}）：${error.message}`
      } else {
        formError.value = error.message
      }
    } else {
      formError.value = error instanceof Error ? error.message : '登录失败，请检查账号和密码'
    }
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  document.title = '商户登录 · LedgerMall Merchant'
})
</script>

<template>
  <main class="relative grid min-h-dvh place-items-center overflow-hidden bg-background px-4 py-16">
    <div
      aria-hidden="true"
      class="pointer-events-none absolute inset-x-0 top-0 h-2/3 bg-[radial-gradient(ellipse_at_top,var(--accent),transparent_72%)]"
    />

    <Button
      type="button"
      variant="outline"
      size="icon"
      class="absolute top-5 right-5"
      :aria-label="preferences.dark ? '切换到浅色模式' : '切换到深色模式'"
      @click="preferences.dark = !preferences.dark"
    >
      <Sun v-if="preferences.dark" />
      <Moon v-else />
    </Button>

    <section class="glass relative w-full max-w-[27rem] rounded-2xl border border-border p-7 shadow-floating sm:p-9">
      <div class="mb-7">
        <span class="mb-5 grid size-11 place-items-center rounded-xl bg-primary text-primary-foreground shadow-sm">
          <Store class="size-5" />
        </span>
        <p class="mb-1 text-sm font-medium text-muted-foreground">LedgerMall Merchant Portal</p>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">登录商户工作台</h1>
      </div>

      <div
        v-if="kickedNotice"
        data-testid="merchant-login-kicked"
        role="status"
        class="mb-4 flex items-start gap-2 rounded-lg border border-warning/30 bg-warning/10 px-3 py-2.5 text-xs text-warning"
      >
        <ShieldAlert class="mt-0.5 size-4 shrink-0" />
        <span>{{ kickedNotice }}</span>
      </div>

      <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
        <div class="grid gap-1.5">
          <label for="merchant-username" class="text-sm font-medium text-foreground">操作员账号</label>
          <Input
            id="merchant-username"
            v-model="username"
            name="username"
            data-testid="merchant-login-username"
            autocomplete="username"
            placeholder="请输入 OWNER / OPERATOR / FINANCE 账号"
          />
        </div>

        <div class="grid gap-1.5">
          <label for="merchant-password" class="text-sm font-medium text-foreground">登录密码</label>
          <div class="relative">
            <Input
              id="merchant-password"
              v-model="password"
              name="password"
              data-testid="merchant-login-password"
              :type="showPassword ? 'text' : 'password'"
              class="w-full pr-11"
              autocomplete="current-password"
              placeholder="请输入密码"
            />
            <Button
              type="button"
              variant="ghost"
              size="icon"
              class="absolute top-0.5 right-0.5"
              :aria-label="showPassword ? '隐藏密码' : '显示密码'"
              @click="showPassword = !showPassword"
            >
              <EyeOff v-if="showPassword" />
              <Eye v-else />
            </Button>
          </div>
        </div>

        <p
          v-if="formError"
          role="alert"
          data-testid="merchant-login-error"
          :class="[
            'rounded-md px-3 py-2 text-sm',
            isFrozenError ? 'border border-danger/30 bg-danger/12 text-danger font-medium' : 'bg-danger/10 text-danger',
          ]"
        >
          {{ formError }}
        </p>

        <Button
          type="submit"
          class="mt-2 w-full"
          data-testid="merchant-login-submit"
          :disabled="!canSubmit"
        >
          <span>{{ submitting ? '登录中…' : '登录工作台' }}</span>
          <ArrowRight />
        </Button>
      </form>

      <div class="mt-6 border-t border-border pt-4 text-center text-sm text-muted-foreground">
        还没有平台商户账号？
        <RouterLink
          to="/onboarding"
          data-testid="goto-onboarding-link"
          class="font-medium text-primary hover:underline"
        >
          申请入驻成为平台商户
        </RouterLink>
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Eye, EyeOff, Landmark, Moon, RefreshCw, Sun } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import { Button, Input } from '@ledgermall/ui'
import type { CaptchaResponse } from '@/api/adminClient'
import { safeRedirect } from '@/router'
import { getAdminApi, useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const api = getAdminApi()
const { preferences } = useSettingsStore()

const username = ref('')
const password = ref('')
const captchaCode = ref('')
const showPassword = ref(false)
const submitting = ref(false)
const formError = ref('')

const captcha = shallowRef<CaptchaResponse | null>(null)
const captchaBusy = ref(false)
const captchaError = ref('')
const captchaExpired = ref(false)
let captchaTimer: ReturnType<typeof setTimeout> | undefined

const captchaEnabled = computed(() => captcha.value?.enabled === true)
const canSubmit = computed(() => {
  if (submitting.value || captchaBusy.value) return false
  if (!username.value.trim() || !password.value) return false
  if (captchaEnabled.value && (!captcha.value?.captchaId || !captchaCode.value.trim() || captchaExpired.value)) {
    return false
  }
  return true
})

async function loadCaptcha(resetInput = true) {
  if (captchaBusy.value) return
  if (captchaTimer) clearTimeout(captchaTimer)
  if (resetInput) captchaCode.value = ''
  captchaBusy.value = true
  captchaError.value = ''
  captchaExpired.value = false
  try {
    const data = await api.getCaptcha()
    captcha.value = data
    if (data.enabled && data.expiresIn > 0) {
      captchaTimer = setTimeout(() => {
        captchaExpired.value = true
      }, data.expiresIn * 1000)
    }
  } catch (error) {
    captchaError.value = error instanceof Error ? error.message : '验证码状态检查失败'
  } finally {
    captchaBusy.value = false
  }
}

async function handleSubmit() {
  if (!canSubmit.value) return
  submitting.value = true
  formError.value = ''
  try {
    await auth.login({
      username: username.value.trim(),
      password: password.value,
      ...(captcha.value?.enabled && captcha.value.captchaId && captchaCode.value.trim()
        ? {
            captchaId: captcha.value.captchaId,
            captchaCode: captchaCode.value.trim(),
          }
        : {}),
    })
    await router.replace(safeRedirect(route.query.redirect))
  } catch (error) {
    if (error instanceof ApiError) {
      formError.value = error.message
    } else {
      formError.value = error instanceof Error ? error.message : '登录失败，请检查账号和密码'
    }
    if (captchaEnabled.value) {
      await loadCaptcha(true)
    }
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  document.title = '登录 · LedgerMall Admin'
  void loadCaptcha()
})

onBeforeUnmount(() => {
  if (captchaTimer) clearTimeout(captchaTimer)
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
          <Landmark class="size-5" />
        </span>
        <p class="mb-1 text-sm font-medium text-muted-foreground">LedgerMall Platform Console</p>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">登录管理后台</h1>
      </div>

      <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
        <div class="grid gap-1.5">
          <label for="username" class="text-sm font-medium text-foreground">用户名</label>
          <Input
            id="username"
            v-model="username"
            name="username"
            autocomplete="username"
            placeholder="请输入管理员账号"
          />
        </div>

        <div class="grid gap-1.5">
          <label for="password" class="text-sm font-medium text-foreground">密码</label>
          <div class="relative">
            <Input
              id="password"
              v-model="password"
              name="password"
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

        <div v-if="captchaEnabled || captchaError" class="grid gap-1.5">
          <label v-if="captchaEnabled" for="captcha" class="text-sm font-medium text-foreground">验证码</label>
          <div class="flex gap-2">
            <Input
              v-if="captchaEnabled"
              id="captcha"
              v-model="captchaCode"
              class="flex-1"
              maxlength="16"
              autocomplete="off"
              placeholder="请输入右侧字符"
            />
            <Button
              type="button"
              variant="outline"
              class="min-w-28 overflow-hidden px-1"
              aria-label="刷新验证码"
              :disabled="captchaBusy || submitting"
              @click="loadCaptcha(true)"
            >
              <img
                v-if="captcha?.imageDataUrl && !captchaExpired"
                :src="captcha.imageDataUrl"
                alt="登录验证码"
                class="h-8 object-contain"
              >
              <RefreshCw v-else :class="{ 'animate-spin': captchaBusy }" />
            </Button>
          </div>
          <p v-if="captchaError || captchaExpired" class="text-xs text-danger">
            {{ captchaError || '验证码已过期，请点击刷新' }}
          </p>
        </div>

        <p v-if="formError" role="alert" class="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">
          {{ formError }}
        </p>

        <Button type="submit" class="mt-2 w-full" :disabled="!canSubmit">
          <span>{{ submitting ? '登录中…' : '登录' }}</span>
          <ArrowRight />
        </Button>
      </form>
    </section>
  </main>
</template>

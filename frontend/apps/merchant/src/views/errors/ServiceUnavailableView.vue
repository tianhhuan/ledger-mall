<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { RefreshCw, ShieldOff } from '@lucide/vue'
import { Badge, Button, Card, CardContent } from '@ledgermall/ui'
import { useMerchantAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useMerchantAuthStore()
const checking = ref(false)

const attemptedPath = computed(() => String(route.query.from ?? '/'))

async function recheck() {
  if (checking.value) return
  checking.value = true
  try {
    const enabled = await auth.ensureModuleProbe(true)
    if (enabled) {
      await router.replace(auth.isAuthenticated ? '/' : '/login')
    }
  } finally {
    checking.value = false
  }
}
</script>

<template>
  <main class="grid min-h-dvh place-items-center bg-background p-4">
    <Card class="w-full max-w-lg">
      <CardContent class="flex flex-col items-center p-8 text-center">
        <span class="mb-4 grid size-12 place-items-center rounded-2xl bg-warning/12 text-warning">
          <ShieldOff class="size-6" />
        </span>
        <Badge variant="warning" class="mb-3">503 · B2B2C 模块未启用</Badge>
        <h1 class="text-xl font-semibold tracking-tight text-foreground" data-testid="service-unavailable-title">
          当前平台未启用 B2B2C 多商户模块（Path A 自营模式）
        </h1>
        <p class="mt-2 text-sm text-muted-foreground">
          已拦截访问目标路径
          <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ attemptedPath }}</code>。
          商户工作台及公开入驻能力仅在平台装配 <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">mall-b2b2c</code> 模块时开放；
          本次拦截未向商户端或入驻接口发起任何业务请求。
        </p>
        <p v-if="auth.probeError" class="mt-3 rounded-md bg-danger/10 px-3 py-1.5 text-xs text-danger">
          {{ auth.probeError }}
        </p>
        <div class="mt-6 flex gap-3">
          <Button type="button" :disabled="checking" data-testid="recheck-modules-btn" @click="recheck">
            <RefreshCw :class="{ 'animate-spin': checking }" />
            {{ checking ? '正在重新检测…' : '重新检测' }}
          </Button>
        </div>
      </CardContent>
    </Card>
  </main>
</template>

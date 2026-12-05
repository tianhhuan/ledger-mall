<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Lock } from '@lucide/vue'
import { Badge, Button, Card, CardContent } from '@ledgermall/ui'

const route = useRoute()
const router = useRouter()

const currentRole = computed(() => (route.query.role ? String(route.query.role) : ''))
const requiredRoles = computed(() => (route.query.required ? String(route.query.required) : ''))
const attemptedPath = computed(() => (route.query.from ? String(route.query.from) : ''))
const reason = computed(() => (route.query.reason ? String(route.query.reason) : ''))
</script>

<template>
  <main class="grid min-h-dvh place-items-center bg-background p-4">
    <Card class="w-full max-w-lg">
      <CardContent class="flex flex-col items-center p-8 text-center">
        <span class="mb-4 grid size-12 place-items-center rounded-2xl bg-danger/12 text-danger">
          <Lock class="size-6" />
        </span>
        <Badge variant="danger" class="mb-3">403 · 商户角色权限受限</Badge>
        <h1 class="text-xl font-semibold tracking-tight text-foreground" data-testid="role-forbidden-title">
          当前操作员角色无权访问此页面
        </h1>
        <p class="mt-2 text-sm text-muted-foreground">
          <template v-if="requiredRoles">
            目标页面
            <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ attemptedPath || '受限页面' }}</code>
            仅允许角色
            <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ requiredRoles }}</code>
            访问，当前操作员角色为
            <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ currentRole || 'UNKNOWN' }}</code>。
          </template>
          <template v-else>
            {{ reason || '当前操作员没有访问此资源的权限，请联系商户 OWNER 管理员调整角色。' }}
          </template>
        </p>
        <div class="mt-6">
          <Button type="button" data-testid="back-overview-btn" @click="router.replace('/')">
            <ArrowLeft />
            返回商户总览
          </Button>
        </div>
      </CardContent>
    </Card>
  </main>
</template>

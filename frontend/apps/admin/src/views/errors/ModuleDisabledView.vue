<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ShieldOff } from '@lucide/vue'
import { Badge, Button, Card, CardContent } from '@ledgermall/ui'

const route = useRoute()
const router = useRouter()

const requiredModule = computed(() => String(route.query.module ?? 'unknown'))
const attemptedPath = computed(() => String(route.query.from ?? ''))
</script>

<template>
  <main class="grid min-h-dvh place-items-center bg-background p-4">
    <Card class="w-full max-w-lg">
      <CardContent class="flex flex-col items-center p-8 text-center">
        <span class="mb-4 grid size-12 place-items-center rounded-2xl bg-warning/12 text-warning">
          <ShieldOff class="size-6" />
        </span>
        <Badge variant="warning" class="mb-3">403 · 模块未启用</Badge>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">当前部署模式未启用该模块</h1>
        <p class="mt-2 text-sm text-muted-foreground">
          目标路由 <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ attemptedPath || '未知路径' }}</code>
          依赖后端模块 <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ requiredModule }}</code>，
          但当前运行实例未装配该模块。路由守卫已安全拦截本次访问，未向后端发起任何业务请求。
        </p>
        <div class="mt-6 flex gap-3">
          <Button type="button" @click="router.replace('/')">
            <ArrowLeft />
            返回工作台总览
          </Button>
        </div>
      </CardContent>
    </Card>
  </main>
</template>

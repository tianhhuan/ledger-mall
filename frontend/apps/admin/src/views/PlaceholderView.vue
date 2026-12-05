<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Layers } from '@lucide/vue'
import { Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle } from '@ledgermall/ui'

const route = useRoute()
const router = useRouter()

const title = computed(() => route.meta.title ?? '功能模块')
const description = computed(
  () =>
    route.meta.placeholderDescription ??
    '该业务工作台已在导航与路由守卫中完成动态装配，将在后续 Slice 中接入完整交互。',
)
const requiredModule = computed(() => route.meta.requiredModule ?? 'mall')
const requiredPermission = computed(() => route.meta.requiredPermission ?? '—')
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">{{ title }}</h1>
        <p class="mt-1 text-sm text-muted-foreground">路由与权限守卫已就绪（Slice 3.1 装配骨架）</p>
      </div>
      <Badge variant="info">模块：{{ requiredModule }}</Badge>
    </div>

    <Card>
      <CardHeader>
        <div class="flex items-center gap-2">
          <Layers class="size-5 text-primary" />
          <CardTitle>待接入业务工作台</CardTitle>
        </div>
        <CardDescription>{{ description }}</CardDescription>
      </CardHeader>
      <CardContent class="space-y-4">
        <div class="grid gap-3 rounded-lg border border-border bg-muted/40 p-4 text-xs sm:grid-cols-3">
          <div>
            <p class="text-muted-foreground">路由路径</p>
            <p class="mt-1 font-mono font-medium text-foreground">{{ route.path }}</p>
          </div>
          <div>
            <p class="text-muted-foreground">依赖后端模块</p>
            <p class="mt-1 font-mono font-medium text-foreground">{{ requiredModule }}</p>
          </div>
          <div>
            <p class="text-muted-foreground">校验权限码</p>
            <p class="mt-1 font-mono font-medium text-foreground">{{ requiredPermission }}</p>
          </div>
        </div>
        <Button type="button" variant="outline" @click="router.push('/')">
          <ArrowLeft />
          返回工作台总览
        </Button>
      </CardContent>
    </Card>
  </div>
</template>

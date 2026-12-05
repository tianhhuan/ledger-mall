<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Lock } from '@lucide/vue'
import { Badge, Button, Card, CardContent } from '@ledgermall/ui'

const route = useRoute()
const router = useRouter()

const missingPermission = computed(() => (route.query.permission ? String(route.query.permission) : ''))
const reason = computed(() => (route.query.reason ? String(route.query.reason) : ''))
</script>

<template>
  <main class="grid min-h-dvh place-items-center bg-background p-4">
    <Card class="w-full max-w-lg">
      <CardContent class="flex flex-col items-center p-8 text-center">
        <span class="mb-4 grid size-12 place-items-center rounded-2xl bg-danger/12 text-danger">
          <Lock class="size-6" />
        </span>
        <Badge variant="danger" class="mb-3">403 · 权限不足</Badge>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">无权访问当前页面</h1>
        <p class="mt-2 text-sm text-muted-foreground">
          <template v-if="missingPermission">
            当前账号缺少访问该页面所需的权限码
            <code class="rounded bg-muted px-1.5 py-0.5 font-mono text-xs">{{ missingPermission }}</code>。
          </template>
          <template v-else>
            {{ reason || '当前账号没有访问此资源的权限，请联系超级管理员授权。' }}
          </template>
        </p>
        <div class="mt-6">
          <Button type="button" @click="router.replace('/')">
            <ArrowLeft />
            返回工作台总览
          </Button>
        </div>
      </CardContent>
    </Card>
  </main>
</template>

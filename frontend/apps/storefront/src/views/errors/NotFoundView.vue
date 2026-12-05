<script setup lang="ts">
import { RouterLink } from 'vue-router'
import { Compass } from '@lucide/vue'
import { Button, Card, CardContent } from '@ledgermall/ui'
</script>

<template>
  <div class="flex min-h-dvh items-center justify-center bg-background px-4 py-12">
    <Card class="w-full max-w-md rounded-2xl border border-border shadow-panel">
      <CardContent class="flex flex-col items-center px-6 py-10 text-center">
        <span class="mb-4 grid size-14 place-items-center rounded-2xl bg-muted text-muted-foreground">
          <Compass class="size-7" />
        </span>
        <h1 class="text-lg font-semibold text-foreground">页面未找到 (404)</h1>
        <p class="mt-2 text-sm text-muted-foreground">
          您访问的商城页面不存在或已迁移。
        </p>
        <RouterLink to="/" class="mt-6">
          <Button type="button">返回商城首页</Button>
        </RouterLink>
      </CardContent>
    </Card>
  </div>
</template>

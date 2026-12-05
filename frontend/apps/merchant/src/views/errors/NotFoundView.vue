<script setup lang="ts">
import { useRouter } from 'vue-router'
import { ArrowLeft, Compass } from '@lucide/vue'
import { Badge, Button, Card, CardContent } from '@ledgermall/ui'

const router = useRouter()
</script>

<template>
  <main class="grid min-h-dvh place-items-center bg-background p-4">
    <Card class="w-full max-w-md">
      <CardContent class="flex flex-col items-center p-8 text-center">
        <span class="mb-4 grid size-12 place-items-center rounded-2xl bg-muted text-muted-foreground">
          <Compass class="size-6" />
        </span>
        <Badge variant="neutral" class="mb-3">404</Badge>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">页面不存在</h1>
        <p class="mt-2 text-sm text-muted-foreground">
          当前访问的路径未匹配到任何商户端功能页面。
        </p>
        <Button type="button" class="mt-6" @click="router.replace('/')">
          <ArrowLeft />
          返回商户总览
        </Button>
      </CardContent>
    </Card>
  </main>
</template>

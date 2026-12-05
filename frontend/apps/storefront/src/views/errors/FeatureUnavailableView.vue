<script setup lang="ts">
import { RouterLink, useRoute } from 'vue-router'
import { ShieldOff } from '@lucide/vue'
import { Button, Card, CardContent } from '@ledgermall/ui'

const route = useRoute()
</script>

<template>
  <div class="mx-auto max-w-lg py-12">
    <Card class="rounded-2xl border border-border shadow-panel">
      <CardContent class="flex flex-col items-center px-6 py-10 text-center">
        <span class="mb-4 grid size-14 place-items-center rounded-2xl bg-warning/15 text-warning">
          <ShieldOff class="size-7" />
        </span>
        <h1 class="text-lg font-semibold text-foreground" data-testid="feature-unavailable-title">
          当前部署模式暂未开放该功能
        </h1>
        <p class="mt-2 text-sm text-muted-foreground">
          多商户平台（B2B2C）部署模式下不启用 B2C 自营会员等级与积分中心，请浏览通用商城与订单服务。
        </p>
        <p v-if="route.query.from" class="mt-1 font-mono text-xs text-muted-foreground">
          来源路径：{{ route.query.from }}
        </p>
        <div class="mt-6 flex gap-3">
          <RouterLink to="/">
            <Button type="button" variant="default">返回商城首页</Button>
          </RouterLink>
          <RouterLink to="/orders">
            <Button type="button" variant="outline">查看我的订单</Button>
          </RouterLink>
        </div>
      </CardContent>
    </Card>
  </div>
</template>

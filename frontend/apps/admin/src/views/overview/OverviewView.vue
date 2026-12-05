<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Boxes, FolderTree, RefreshCw, Scale, ShieldCheck } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ErrorState,
  Skeleton,
  StatusBadge,
  UtcDateTime,
} from '@ledgermall/ui'
import type { ReconcileLogView, SystemModule } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const router = useRouter()
const auth = useAuthStore()
const api = getAdminApi()

const loading = ref(true)
const errorMessage = ref('')
const liveModules = shallowRef<SystemModule[]>([])
const latestReconcile = shallowRef<ReconcileLogView | null>(null)
const totalReconcileRuns = ref<number | null>(null)

const pathBadge = computed(() => {
  if (auth.deploymentPath === 'b2c') {
    return {
      title: 'Path A: B2C 自营',
      subtitle: '已挂载 mall + mall-b2c 模块，包含会员等级与积分中心',
      variant: 'info' as const,
    }
  }
  if (auth.deploymentPath === 'b2b2c') {
    return {
      title: 'Path B: B2B2C 多商户',
      subtitle: '已挂载 mall + mall-b2b2c 模块，包含商户治理、抽佣与结算打款',
      variant: 'default' as const,
    }
  }
  return {
    title: '未识别部署路径',
    subtitle: '请检查 /api/v1/system/modules 返回模块状态',
    variant: 'warning' as const,
  }
})

const enabledCount = computed(() => liveModules.value.filter((m) => m.enabled).length)
const canReadOps = computed(() => auth.hasPermission('mall:ops:read'))
const canReadCategories = computed(() => auth.hasPermission('mall:category:read'))

async function loadOverview() {
  loading.value = true
  errorMessage.value = ''
  try {
    const modules = await api.listSystemModules()
    liveModules.value = modules
    auth.modules = modules

    if (canReadOps.value) {
      const page = await api.listReconcileLogs({ page: 1, pageSize: 1 })
      latestReconcile.value = page.items[0] ?? null
      totalReconcileRuns.value = page.total
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载系统装配状态失败'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void loadOverview()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <div class="flex flex-wrap items-center gap-2.5">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">系统装配总览</h1>
          <Badge :variant="pathBadge.variant" data-testid="overview-mode-badge">
            {{ pathBadge.title }}
          </Badge>
        </div>
        <p class="mt-1 text-sm text-muted-foreground">{{ pathBadge.subtitle }}</p>
      </div>

      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="loadOverview">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新状态
      </Button>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="loadOverview" />

    <template v-else>
      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>当前运行模式</span>
              <Boxes class="size-4 text-primary" />
            </div>
            <p class="mt-2 text-lg font-semibold text-foreground">{{ pathBadge.title }}</p>
            <p class="mt-1 text-xs text-muted-foreground">
              启用模块 {{ enabledCount }} / {{ liveModules.length }}
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>当前账号权限数</span>
              <ShieldCheck class="size-4 text-success" />
            </div>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground">
              {{ auth.permissions.length }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">
              {{ auth.isSuperAdmin ? '超级管理员（全权限放行）' : '按角色权限码控制' }}
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>最近对账巡检</span>
              <Scale class="size-4 text-info" />
            </div>
            <div v-if="loading" class="mt-2 space-y-2">
              <Skeleton class="h-6 w-24" />
              <Skeleton class="h-4 w-36" />
            </div>
            <template v-else-if="latestReconcile">
              <div class="mt-2 flex items-center gap-2">
                <StatusBadge :status="latestReconcile.balanced" />
                <span class="text-xs text-muted-foreground tabular-nums">
                  差异 {{ latestReconcile.discrepancyCount }}
                </span>
              </div>
              <p class="mt-1.5 text-xs text-muted-foreground">
                最近运行：<UtcDateTime :value="latestReconcile.finishedAt" />
              </p>
            </template>
            <template v-else>
              <p class="mt-2 text-sm font-medium text-muted-foreground">暂无巡检记录</p>
              <p class="mt-1 text-xs text-muted-foreground">
                历史总计 {{ totalReconcileRuns ?? 0 }} 次
              </p>
            </template>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="flex h-full flex-col justify-between p-5">
            <p class="text-xs font-medium text-muted-foreground">高频管理入口</p>
            <div class="mt-3 flex flex-col gap-2">
              <Button
                v-if="canReadOps"
                type="button"
                variant="outline"
                size="sm"
                class="justify-between"
                @click="router.push('/ops/reconcile')"
              >
                <span class="flex items-center gap-1.5"><Scale class="size-3.5" />账本对账巡检</span>
                <ArrowRight class="size-3.5" />
              </Button>
              <Button
                v-if="canReadCategories"
                type="button"
                variant="outline"
                size="sm"
                class="justify-between"
                @click="router.push('/catalog/categories')"
              >
                <span class="flex items-center gap-1.5"><FolderTree class="size-3.5" />商品类目视图</span>
                <ArrowRight class="size-3.5" />
              </Button>
            </div>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>已挂载系统模块（/api/v1/system/modules）</CardTitle>
          <CardDescription>动态模块发现结果决定侧边栏菜单可见性与路由守卫拦截策略</CardDescription>
        </CardHeader>
        <CardContent>
          <div v-if="loading" class="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
            <Skeleton v-for="i in 3" :key="i" class="h-28 w-full rounded-xl" />
          </div>
          <div v-else class="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
            <div
              v-for="mod in liveModules"
              :key="mod.key"
              class="flex flex-col justify-between rounded-xl border border-border bg-background/60 p-4"
            >
              <div>
                <div class="flex items-center justify-between gap-2">
                  <span class="font-mono text-sm font-semibold text-foreground">{{ mod.key }}</span>
                  <StatusBadge
                    :status="mod.enabled ? 'ENABLED' : 'DISABLED'"
                    :label="mod.enabled ? '已启用' : '未启用'"
                  />
                </div>
                <p class="mt-1 text-sm font-medium text-foreground">{{ mod.name }}</p>
                <p class="mt-1 line-clamp-2 text-xs text-muted-foreground">{{ mod.description }}</p>
              </div>
              <div class="mt-3 flex items-center justify-between border-t border-border/60 pt-2.5 text-[11px] text-muted-foreground">
                <span>v{{ mod.version }}</span>
                <span>{{ mod.builtin ? '内置核心' : '业务模块' }}</span>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>

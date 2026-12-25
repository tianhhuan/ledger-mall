<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import {
  Award,
  ChevronRight,
  FileText,
  Flame,
  Heart,
  LogIn,
  LogOut,
  MapPin,
  MessageCircle,
  Package,
  Share2,
  Ticket,
  Unlink,
  User,
  UserPlus,
} from '@lucide/vue'
import { Badge, Button, Card, CardContent, toast } from '@ledgermall/ui'
import type { MemberOauthBindingView, OAuthProvider } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'

const router = useRouter()
const auth = useMemberAuthStore()
const cart = useCartStore()
const loggingOut = ref(false)
const oauthBindings = shallowRef<MemberOauthBindingView[]>([])
const unbindingProvider = ref<string | null>(null)

const menuEntries = computed(() => {
  const items = [
    { to: '/orders', label: '我的订单', desc: '待支付、物流追踪与售后', icon: Package, testId: 'mine-orders-link' },
    { to: '/group-buys/mine', label: '我的拼团', desc: '拼团进度、邀请分享与退款进度', icon: Flame, testId: 'mine-group-buys-link' },
    { to: '/coupons', label: '领券中心', desc: '平台券与店铺券叠加抵扣', icon: Ticket, testId: 'mine-coupons-link' },
    { to: '/favorites', label: '我的收藏', desc: '关注的好物与降价提醒', icon: Heart, testId: 'mine-favorites-link' },
    { to: '/addresses', label: '收货地址簿', desc: '管理常用收货人与默认地址', icon: MapPin, testId: 'mine-addresses-link' },
    { to: '/invoice-titles', label: '发票抬头簿', desc: '电子普票/专票抬头信息', icon: FileText, testId: 'mine-invoices-link' },
    { to: '/distribution', label: '分销推广中心', desc: '邀请码分享与二级返佣账本', icon: Share2, testId: 'mine-distribution-link' },
  ]
  if (auth.b2cLoyaltyEnabled) {
    items.push({
      to: '/loyalty',
      label: '会员积分',
      desc: '积分明细与下单抵扣',
      icon: Award,
      testId: 'mine-loyalty-link',
    })
  }
  return items
})

async function handleLogout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await auth.logout()
    cart.clearLocal()
    toast.success('已退出登录')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '退出登录失败')
  } finally {
    loggingOut.value = false
  }
}

async function loadOauthBindings() {
  if (!auth.isAuthenticated) {
    oauthBindings.value = []
    return
  }
  try {
    const res = await getStorefrontApi().listMemberOauthBindings()
    oauthBindings.value = Array.isArray(res?.items) ? res.items : []
  } catch {
    oauthBindings.value = []
  }
}

async function handleUnbind(provider: OAuthProvider) {
  if (unbindingProvider.value) return
  unbindingProvider.value = provider
  try {
    await getStorefrontApi().unbindMemberWechat(provider)
    oauthBindings.value = oauthBindings.value.filter((b) => b.provider !== provider)
    if (provider === 'WECHAT_MP') {
      auth.setWechatOpenId(null)
    }
    toast.success('已解除微信绑定')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '解绑失败')
  } finally {
    unbindingProvider.value = null
  }
}

onMounted(() => {
  void loadOauthBindings()
})
</script>

<template>
  <div class="space-y-5" data-testid="mine-view">
    <Card class="rounded-2xl border border-border shadow-panel">
      <CardContent class="flex flex-wrap items-center justify-between gap-4 p-5">
        <div class="flex items-center gap-3.5">
          <div class="grid size-12 place-items-center rounded-2xl bg-primary/10 text-primary">
            <User class="size-6" />
          </div>
          <div class="space-y-0.5">
            <div class="flex items-center gap-2">
              <h1 class="text-base font-semibold text-foreground" data-testid="mine-member-name">
                {{ auth.isAuthenticated ? (auth.member?.nickname || auth.member?.mobile || '尊享会员') : '欢迎来到 LedgerMall' }}
              </h1>
              <Badge variant="outline" class="text-[10px]">
                {{ auth.deploymentPath === 'b2b2c' ? '多商户严选' : '官方自营' }}
              </Badge>
            </div>
            <p class="text-xs text-muted-foreground">
              {{ auth.isAuthenticated ? (auth.member?.mobile || '已登录会员通行证') : '登录后可同步购物车、订单与分销返佣' }}
            </p>
          </div>
        </div>

        <div v-if="!auth.isAuthenticated" class="flex items-center gap-2">
          <Button type="button" size="sm" data-testid="mine-login-btn" @click="router.push('/login')">
            <LogIn class="size-3.5" />
            立即登录
          </Button>
          <Button type="button" variant="outline" size="sm" data-testid="mine-register-btn" @click="router.push('/register')">
            <UserPlus class="size-3.5" />
            注册
          </Button>
        </div>
        <Button
          v-else
          type="button"
          variant="outline"
          size="sm"
          :disabled="loggingOut"
          data-testid="mine-logout-btn"
          @click="handleLogout"
        >
          <LogOut class="size-3.5" />
          退出登录
        </Button>
      </CardContent>
    </Card>

    <Card
      v-if="auth.isAuthenticated && oauthBindings.length > 0"
      class="rounded-2xl border border-border shadow-panel"
      data-testid="wechat-binding-card"
    >
      <CardContent class="space-y-2.5 p-4">
        <div class="flex items-center gap-2 text-sm font-medium text-foreground">
          <MessageCircle class="size-4 text-success" />
          <span>已绑定的微信账号</span>
        </div>
        <div
          v-for="binding in oauthBindings"
          :key="binding.id"
          class="flex items-center justify-between gap-3 rounded-xl border border-border px-3 py-2 text-xs"
        >
          <div>
            <p class="font-medium text-foreground">
              {{ binding.provider === 'WECHAT_MP' ? '微信公众号' : '微信小程序' }}
              <span v-if="binding.nickname" class="text-muted-foreground">（{{ binding.nickname }}）</span>
            </p>
            <p class="font-mono text-[11px] text-muted-foreground">{{ binding.openId }}</p>
          </div>
          <Button
            type="button"
            variant="outline"
            size="sm"
            :disabled="unbindingProvider === binding.provider"
            :data-testid="`unbind-${binding.provider}`"
            @click="handleUnbind(binding.provider)"
          >
            <Unlink class="size-3.5" />
            解绑
          </Button>
        </div>
      </CardContent>
    </Card>

    <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <RouterLink
        v-for="item in menuEntries"
        :key="item.to"
        :to="item.to"
        :data-testid="item.testId"
        class="no-underline"
      >
        <Card class="h-full rounded-2xl border border-border transition-colors hover:border-primary/40">
          <CardContent class="flex items-center justify-between gap-3 p-4">
            <div class="flex items-center gap-3">
              <span class="grid size-10 shrink-0 place-items-center rounded-xl bg-muted text-primary">
                <component :is="item.icon" class="size-5" />
              </span>
              <div class="min-w-0">
                <div class="text-sm font-semibold text-foreground">{{ item.label }}</div>
                <div class="truncate text-xs text-muted-foreground">{{ item.desc }}</div>
              </div>
            </div>
            <ChevronRight class="size-4 shrink-0 text-muted-foreground" />
          </CardContent>
        </Card>
      </RouterLink>
    </div>
  </div>
</template>

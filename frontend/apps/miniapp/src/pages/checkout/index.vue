<template>
  <view class="page">
    <view v-if="!isLoggedIn" class="card auth-card">
      <text class="title">请先完成微信授权登录</text>
      <text class="desc">登录后即可同步收货地址并发起微信 JSAPI 支付</text>
      <button class="btn-primary" :loading="loggingIn" @tap="handleWxLogin">
        微信一键登录 (wx.login)
      </button>
    </view>

    <template v-else>
      <view class="card">
        <text class="section-title">收货信息</text>
        <input v-model="receiverName" class="field" placeholder="收件人姓名" />
        <input v-model="receiverMobile" class="field" placeholder="收件人手机号" />
        <input v-model="receiverAddress" class="field" placeholder="详细收货地址" />
      </view>

      <view v-if="preview" class="card">
        <text class="section-title">费用明细</text>
        <view class="row">
          <text>商品总额</text>
          <text>¥{{ formatCents(preview.goodsAmountCents) }}</text>
        </view>
        <view class="row">
          <text>运费</text>
          <text>¥{{ formatCents(preview.shippingAmountCents) }}</text>
        </view>
        <view class="row total">
          <text>应付金额</text>
          <text class="price">¥{{ formatCents(preview.payAmountCents) }}</text>
        </view>
      </view>

      <view class="footer-bar">
        <text class="total-price">
          合计：¥{{ formatCents(preview?.payAmountCents ?? 0) }}
        </text>
        <button class="btn-primary" :loading="submitting" @tap="submitAndPay">
          提交订单并微信支付
        </button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { createIdempotencyKey, formatCents } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'
import { invokeWechatJsapiPay, loginWithWechatMiniapp, type JsapiPayParams } from '@/utils/wechatAuth'

type OrderPreview = Awaited<ReturnType<typeof miniappApi.previewOrder>>
type PreviewBody = Parameters<typeof miniappApi.previewOrder>[0]
type CreateOrderBody = Parameters<typeof miniappApi.createOrder>[0]

const directSkuId = ref<string>('')
const directQuantity = ref<number>(1)
const isLoggedIn = ref(Boolean(miniappApi.tokenStore.getAccessToken()))
const loggingIn = ref(false)
const submitting = ref(false)
const preview = ref<OrderPreview | null>(null)

const receiverName = ref('')
const receiverMobile = ref('')
const receiverAddress = ref('')

async function loadCheckoutData() {
  if (!isLoggedIn.value) return
  try {
    const addrRes = await miniappApi.listAddresses().catch(() => ({ items: [] }))
    const defaultAddr = addrRes.items?.find((a) => a.isDefault) ?? addrRes.items?.[0]
    if (defaultAddr) {
      receiverName.value = defaultAddr.receiverName
      receiverMobile.value = defaultAddr.receiverMobile
      receiverAddress.value = `${defaultAddr.provinceName}${defaultAddr.cityName}${defaultAddr.districtName}${defaultAddr.detailAddress}`
    }

    const reqBody: PreviewBody = directSkuId.value
      ? {
          items: [{ skuId: directSkuId.value, quantity: directQuantity.value }],
        }
      : { fromCart: true }

    preview.value = await miniappApi.previewOrder(reqBody)
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '订单预览失败',
      icon: 'none',
    })
  }
}

async function handleWxLogin() {
  loggingIn.value = true
  try {
    const res = await loginWithWechatMiniapp()
    if (res.bound) {
      isLoggedIn.value = true
      await loadCheckoutData()
      uni.showToast({ title: '登录成功', icon: 'success' })
    } else {
      uni.showToast({ title: '当前微信未绑定会员账号，请先完成绑定', icon: 'none' })
    }
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '微信登录失败',
      icon: 'none',
    })
  } finally {
    loggingIn.value = false
  }
}

async function submitAndPay() {
  if (!receiverName.value.trim() || !receiverMobile.value.trim() || !receiverAddress.value.trim()) {
    uni.showToast({ title: '请填写完整收货信息', icon: 'none' })
    return
  }
  submitting.value = true
  try {
    const idempotencyKey = createIdempotencyKey('wxord')
    const reqBody: CreateOrderBody = directSkuId.value
      ? {
          idempotencyKey,
          items: [{ skuId: directSkuId.value, quantity: directQuantity.value }],
          payChannel: 'WECHAT_PAY',
          tradeType: 'JSAPI',
          receiverName: receiverName.value.trim(),
          receiverMobile: receiverMobile.value.trim(),
          receiverAddress: receiverAddress.value.trim(),
        }
      : {
          idempotencyKey,
          fromCart: true,
          payChannel: 'WECHAT_PAY',
          tradeType: 'JSAPI',
          receiverName: receiverName.value.trim(),
          receiverMobile: receiverMobile.value.trim(),
          receiverAddress: receiverAddress.value.trim(),
        }

    const orderRes = await miniappApi.createOrder(reqBody)
    const payOrder = await miniappApi.getPayOrder(orderRes.payOrder.payOrderNo)
    const extraParams =
      orderRes.paymentInitiation?.extraParams ?? payOrder.paymentInitiation?.extraParams
    if (extraParams && typeof extraParams.paySign === 'string') {
      await invokeWechatJsapiPay(extraParams as unknown as JsapiPayParams)
    }
    uni.showToast({ title: '支付成功', icon: 'success' })
    uni.switchTab({ url: '/pages/orders/index' })
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '下单或支付失败',
      icon: 'none',
    })
  } finally {
    submitting.value = false
  }
}

onLoad((query) => {
  const skuId = typeof query?.skuId === 'string' ? query.skuId.trim() : ''
  const qty = Number(query?.quantity ?? 1)
  if (skuId) {
    directSkuId.value = skuId
    directQuantity.value = Number.isFinite(qty) && qty > 0 ? qty : 1
  }
  void loadCheckoutData()
})
</script>

<style scoped>
.page {
  padding: 24rpx 24rpx 140rpx;
}
.card {
  background: #ffffff;
  border-radius: 16rpx;
  padding: 24rpx;
  margin-bottom: 20rpx;
}
.auth-card {
  text-align: center;
}
.title {
  display: block;
  font-size: 32rpx;
  font-weight: 600;
  margin-bottom: 12rpx;
}
.desc {
  display: block;
  color: #64748b;
  margin-bottom: 24rpx;
}
.section-title {
  display: block;
  font-weight: 600;
  margin-bottom: 16rpx;
}
.field {
  border: 1px solid #e2e8f0;
  border-radius: 12rpx;
  padding: 14rpx 18rpx;
  margin-bottom: 14rpx;
}
.row {
  display: flex;
  justify-content: space-between;
  margin-bottom: 12rpx;
}
.row.total {
  border-top: 1px solid #e2e8f0;
  padding-top: 12rpx;
  font-weight: 700;
}
.price,
.total-price {
  color: #dc2626;
  font-weight: 700;
}
.footer-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 16rpx 24rpx;
  background: #ffffff;
  border-top: 1px solid #e2e8f0;
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.btn-primary {
  background: #0f766e;
  color: #ffffff;
}
</style>

export type PayEnvironment = 'WECHAT_BROWSER' | 'MOBILE_BROWSER' | 'DESKTOP_BROWSER'

export interface WechatJsapiPayParams {
  appId: string
  timeStamp: string
  nonceStr: string
  package: string
  signType: string
  paySign: string
}

export interface WeixinJSBridgeLike {
  invoke: (
    api: string,
    params: Record<string, unknown>,
    callback: (res: { err_msg?: string; err_desc?: string }) => void,
  ) => void
}

declare global {
  interface Window {
    WeixinJSBridge?: WeixinJSBridgeLike
  }
}

export function isWechatBrowser(ua?: string): boolean {
  const source = ua ?? (typeof navigator !== 'undefined' ? navigator.userAgent : '')
  return /MicroMessenger/i.test(source)
}

export function isMobileBrowser(ua?: string): boolean {
  const source = ua ?? (typeof navigator !== 'undefined' ? navigator.userAgent : '')
  return /Android|iPhone|iPad|iPod|Mobile|Windows Phone/i.test(source)
}

export function detectPayEnvironment(ua?: string): PayEnvironment {
  if (isWechatBrowser(ua)) {
    return 'WECHAT_BROWSER'
  }
  if (isMobileBrowser(ua)) {
    return 'MOBILE_BROWSER'
  }
  return 'DESKTOP_BROWSER'
}

export function resolveRecommendedTradeType(
  payChannel: string,
  env: PayEnvironment = detectPayEnvironment(),
): 'NATIVE' | 'H5' | 'JSAPI' | 'QR' | 'PC' | 'WAP' | null {
  if (payChannel === 'WECHAT_PAY') {
    if (env === 'WECHAT_BROWSER') return 'JSAPI'
    if (env === 'MOBILE_BROWSER') return 'H5'
    return 'NATIVE'
  }
  if (payChannel === 'ALIPAY') {
    if (env === 'WECHAT_BROWSER' || env === 'MOBILE_BROWSER') return 'WAP'
    return 'QR'
  }
  return null
}

export function extractWechatJsapiParams(
  paymentParams: Record<string, unknown> | null | undefined,
): WechatJsapiPayParams | null {
  if (!paymentParams) return null
  const appId = typeof paymentParams.appId === 'string' ? paymentParams.appId : ''
  const timeStamp = typeof paymentParams.timeStamp === 'string' ? paymentParams.timeStamp : ''
  const nonceStr = typeof paymentParams.nonceStr === 'string' ? paymentParams.nonceStr : ''
  const pkg = typeof paymentParams.package === 'string' ? paymentParams.package : ''
  const signType = typeof paymentParams.signType === 'string' ? paymentParams.signType : 'RSA'
  const paySign = typeof paymentParams.paySign === 'string' ? paymentParams.paySign : ''
  if (!appId || !timeStamp || !nonceStr || !pkg || !paySign) {
    return null
  }
  return { appId, timeStamp, nonceStr, package: pkg, signType, paySign }
}

export function invokeWechatJsapiPay(
  params: WechatJsapiPayParams,
): Promise<{ status: 'ok' | 'cancel' | 'fail'; message?: string }> {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return Promise.resolve({ status: 'fail', message: '当前环境不支持微信 JSAPI 支付' })
  }

  const runBridge = (bridge: WeixinJSBridgeLike) =>
    new Promise<{ status: 'ok' | 'cancel' | 'fail'; message?: string }>((resolve) => {
      bridge.invoke(
        'getBrandWCPayRequest',
        {
          appId: params.appId,
          timeStamp: params.timeStamp,
          nonceStr: params.nonceStr,
          package: params.package,
          signType: params.signType,
          paySign: params.paySign,
        },
        (res) => {
          const msg = res?.err_msg || ''
          if (msg === 'get_brand_wcpay_request:ok') {
            resolve({ status: 'ok' })
          } else if (msg === 'get_brand_wcpay_request:cancel') {
            resolve({ status: 'cancel', message: '已取消微信支付' })
          } else {
            resolve({ status: 'fail', message: res?.err_desc || msg || '微信 JSAPI 支付失败' })
          }
        },
      )
    })

  if (window.WeixinJSBridge) {
    return runBridge(window.WeixinJSBridge)
  }

  return new Promise((resolve) => {
    const timer = setTimeout(() => {
      document.removeEventListener('WeixinJSBridgeReady', onReady)
      resolve({ status: 'fail', message: '未检测到 WeixinJSBridge，请在微信客户端内打开' })
    }, 3000)

    function onReady() {
      clearTimeout(timer)
      document.removeEventListener('WeixinJSBridgeReady', onReady)
      if (window.WeixinJSBridge) {
        void runBridge(window.WeixinJSBridge).then(resolve)
      } else {
        resolve({ status: 'fail', message: 'WeixinJSBridge 初始化失败' })
      }
    }

    document.addEventListener('WeixinJSBridgeReady', onReady, false)
  })
}

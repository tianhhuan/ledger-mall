import { miniappApi } from '../api/uniClient'

export interface WechatLoginResult {
  bound: boolean
  code: string
  openId?: string
}

export function wxLoginCode(): Promise<string> {
  return new Promise((resolve, reject) => {
    if (typeof wx !== 'undefined' && typeof wx.login === 'function') {
      wx.login({
        success(res) {
          if (res.code) {
            resolve(res.code)
          } else {
            reject(new Error(res.errMsg || 'wx.login failed'))
          }
        },
        fail(err) {
          reject(new Error(err.errMsg || 'wx.login failed'))
        },
      })
      return
    }
    uni.login({
      provider: 'weixin',
      success(res) {
        if (res.code) {
          resolve(res.code)
        } else {
          reject(new Error('uni.login failed'))
        }
      },
      fail(err) {
        reject(new Error(err.errMsg || 'uni.login failed'))
      },
    })
  })
}

export async function loginWithWechatMiniapp(): Promise<WechatLoginResult> {
  const code = await wxLoginCode()
  const res = await miniappApi.loginWithWechatMiniapp(code)
  if (res.bound && res.accessToken) {
    miniappApi.tokenStore.setSession({
      accessToken: res.accessToken,
      expiresAt: res.expiresIn ? Date.now() + res.expiresIn * 1000 : undefined,
    })
    return { bound: true, code, openId: res.oauth.openId }
  }
  return { bound: false, code, openId: res.oauth.openId }
}

export interface JsapiPayParams {
  timeStamp: string
  nonceStr: string
  package: string
  signType: 'MD5' | 'HMAC-SHA256' | 'RSA'
  paySign: string
}

export function invokeWechatJsapiPay(params: JsapiPayParams): Promise<void> {
  return new Promise((resolve, reject) => {
    if (typeof wx !== 'undefined' && typeof wx.requestPayment === 'function') {
      wx.requestPayment({
        timeStamp: params.timeStamp,
        nonceStr: params.nonceStr,
        package: params.package,
        signType: params.signType,
        paySign: params.paySign,
        success() {
          resolve()
        },
        fail(err) {
          reject(new Error(err.errMsg || '支付已取消或失败'))
        },
      })
      return
    }
    reject(new Error('当前环境不支持 wx.requestPayment'))
  })
}

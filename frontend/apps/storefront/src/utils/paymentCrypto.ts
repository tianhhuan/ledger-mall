export async function signHmacSha256Hex(secret: string, rawBody: string): Promise<string> {
  if (!secret) {
    throw new Error('请填写 Mock 支付签名密钥')
  }
  const subtle = globalThis.crypto?.subtle
  if (!subtle) {
    throw new Error('当前运行环境不支持 Web Crypto HMAC-SHA256 签名')
  }
  const encoder = new TextEncoder()
  const key = await subtle.importKey(
    'raw',
    encoder.encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  )
  const signatureBuffer = await subtle.sign('HMAC', key, encoder.encode(rawBody))
  return Array.from(new Uint8Array(signatureBuffer))
    .map((byte) => byte.toString(16).padStart(2, '0'))
    .join('')
}

export function isMockPayEnabled(): boolean {
  return import.meta.env.VITE_ENABLE_MOCK_PAY === 'true'
}

export function getDefaultMockPaySecret(): string {
  return typeof import.meta.env.VITE_MOCK_PAY_SECRET === 'string'
    ? import.meta.env.VITE_MOCK_PAY_SECRET
    : ''
}

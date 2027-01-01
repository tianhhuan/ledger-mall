import { describe, expect, it } from 'vitest'
import {
  ApiError,
  formatCents,
  formatUtcDateTime,
  maskBankAccount,
  parseYuanToCents,
  parseYuanToCentsBigInt,
  safeCssBgImage,
  safeHttpUrl,
  safeInternalPath,
  shouldRotateIdempotencyKey,
} from '@ledgermall/api'

describe('Financial & time pure utilities', () => {
  it('formats cents with exact integer arithmetic across zero, negative, and large values', () => {
    expect(formatCents(0)).toBe('¥0.00')
    expect(formatCents(1)).toBe('¥0.01')
    expect(formatCents(-1)).toBe('-¥0.01')
    expect(formatCents(-12345)).toBe('-¥123.45')
    expect(formatCents(99999999999)).toBe('¥999,999,999.99')
    expect(formatCents('99999999999')).toBe('¥999,999,999.99')
    expect(formatCents(999999999999999999n)).toBe('¥9,999,999,999,999,999.99')
    expect(formatCents(500, { showPlus: true })).toBe('+¥5.00')
    expect(formatCents(null)).toBe('—')
  })

  it('rejects unsafe floats or non-integer cents strings', () => {
    expect(() => formatCents(12.34)).toThrow(RangeError)
    expect(() => formatCents(Number.NaN)).toThrow(RangeError)
    expect(() => formatCents('12.34')).toThrow(TypeError)
    expect(() => formatCents('abc')).toThrow(TypeError)
  })

  it('parses yuan strings strictly to integer cents without float drift', () => {
    expect(parseYuanToCents('0')).toBe(0)
    expect(parseYuanToCents('0.00')).toBe(0)
    expect(parseYuanToCents('-0.00')).toBe(0)
    expect(parseYuanToCents('0.01')).toBe(1)
    expect(parseYuanToCents('19.99')).toBe(1999)
    expect(parseYuanToCents('999999999.99')).toBe(99999999999)
    expect(parseYuanToCents('-123.4')).toBe(-12340)
    expect(parseYuanToCentsBigInt('999999999999999.99')).toBe(99999999999999999n)
  })

  it('rejects invalid yuan inputs (>2 decimal places, non-numeric, empty)', () => {
    for (const invalid of ['', ' ', '1.234', '0.001', 'abc', '¥10.00', '1,000.00', '10.', '.50']) {
      expect(() => parseYuanToCents(invalid)).toThrow()
    }
  })

  it('formats UTC timestamps safely and handles null/invalid gracefully', () => {
    expect(formatUtcDateTime(null)).toBe('—')
    expect(formatUtcDateTime(undefined)).toBe('—')
    expect(formatUtcDateTime('not-a-date')).toBe('—')
    expect(formatUtcDateTime('2026-01-01T12:00:00.000Z', { timeZone: 'UTC' })).toBe('2026-01-01 12:00:00')
  })

  it('masks bank account numbers while keeping prefix and suffix', () => {
    expect(maskBankAccount('')).toBe('—')
    expect(maskBankAccount('6222021234567890123')).toBe('6222 *********** 0123')
    expect(maskBankAccount('123456')).toBe('12**56')
  })

  it('validates safe HTTP URLs, CSS background URLs, and internal paths', () => {
    expect(safeHttpUrl('https://example.com/a?b=1')).toBe('https://example.com/a?b=1')
    expect(safeHttpUrl('http://127.0.0.1:9000/img.png')).toBe('http://127.0.0.1:9000/img.png')
    expect(safeHttpUrl('/articles/1')).toBe('/articles/1')
    expect(safeHttpUrl('javascript:alert(1)')).toBeUndefined()
    expect(safeHttpUrl('data:text/html,<script>alert(1)</script>')).toBeUndefined()
    expect(safeHttpUrl('//evil.example/phish')).toBeUndefined()
    expect(safeHttpUrl('/\\evil.example')).toBeUndefined()

    expect(safeCssBgImage('https://cdn.example/banner.jpg')).toBe('url("https://cdn.example/banner.jpg")')
    expect(safeCssBgImage('javascript:alert(1)')).toBeUndefined()

    expect(safeInternalPath('/products/123')).toBe('/products/123')
    expect(safeInternalPath('//evil.example')).toBeUndefined()
    expect(safeInternalPath('https://evil.example')).toBeUndefined()
  })

  it('rotates idempotency keys only on confirmed 4xx ApiError responses', () => {
    expect(shouldRotateIdempotencyKey(new ApiError('bad', { status: 400 }))).toBe(true)
    expect(shouldRotateIdempotencyKey(new ApiError('conflict', { status: 409 }))).toBe(true)
    expect(shouldRotateIdempotencyKey(new ApiError('bad gateway', { status: 502 }))).toBe(false)
    expect(shouldRotateIdempotencyKey(new Error('network timeout'))).toBe(false)
  })
})

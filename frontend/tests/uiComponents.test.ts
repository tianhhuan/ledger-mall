import { existsSync, readFileSync, statSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import {
  BpsInput,
  ConfirmDialog,
  IdempotentButton,
  MoneyInput,
  MoneyText,
  StatusBadge,
} from '@ledgermall/ui'

describe('@ledgermall/ui domain components', () => {
  it('prevents concurrent double clicks on IdempotentButton while action is pending', async () => {
    let resolveAction!: () => void
    const action = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          resolveAction = resolve
        }),
    )

    const wrapper = mount(IdempotentButton, {
      props: { action },
      slots: { default: '执行对账' },
    })

    await wrapper.find('button').trigger('click')
    await wrapper.find('button').trigger('click')

    expect(action).toHaveBeenCalledTimes(1)
    expect(wrapper.find('button').attributes('disabled')).toBeDefined()

    resolveAction()
    await new Promise((r) => setTimeout(r, 0))
    expect(wrapper.find('button').attributes('disabled')).toBeUndefined()
  })

  it('renders MoneyText with tabular-nums and StatusBadge semantic labels', () => {
    const money = mount(MoneyText, { props: { cents: -1999, tone: 'auto' } })
    expect(money.text()).toBe('-¥19.99')
    expect(money.classes()).toContain('tabular-nums')

    const badge = mount(StatusBadge, { props: { status: true } })
    expect(badge.text()).toContain('账目平衡')

    const payoutFailedBadge = mount(StatusBadge, { props: { status: 'PAYOUT_FAILED' } })
    expect(payoutFailedBadge.text()).toContain('打款通道失败')
  })

  it('parses MoneyInput yuan strings into integer cents and validates boundaries', async () => {
    const wrapper = mount(MoneyInput, {
      props: {
        modelValue: 1990,
        minCents: 100,
        maxCents: 50000,
      },
    })

    const input = wrapper.find('input')
    expect((input.element as HTMLInputElement).value).toBe('19.90')

    await input.setValue('123.45')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([12345])
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)

    // Invalid > 2 decimals
    await input.setValue('12.345')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([null])
    expect(wrapper.find('[role="alert"]').text()).toContain('最多两位小数')

    // Below minCents (100 = ¥1.00)
    await input.setValue('0.50')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([null])
    expect(wrapper.find('[role="alert"]').text()).toContain('不能低于')

    // Above maxCents (50000 = ¥500.00)
    await input.setValue('600.00')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([null])
    expect(wrapper.find('[role="alert"]').text()).toContain('不能超过')
  })

  it('renders real-time percentage/multiplier hints and enforces range on BpsInput', async () => {
    const wrapper = mount(BpsInput, {
      props: {
        modelValue: 800,
        min: 0,
        max: 5000,
      },
    })

    expect(wrapper.find('[data-testid="bps-hint"]').text()).toBe('8.00%')

    const input = wrapper.find('input')
    await input.setValue('1250')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([1250])
    expect(wrapper.find('[data-testid="bps-hint"]').text()).toBe('12.50%')

    // Out of range
    await input.setValue('6000')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([null])
    expect(wrapper.find('[role="alert"]').text()).toContain('0 ~ 5000')

    // Non-integer
    await input.setValue('12.5')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([null])
    expect(wrapper.find('[role="alert"]').text()).toContain('整数基点')

    // Multiplier mode for B2C tiers
    const tierBps = mount(BpsInput, {
      props: {
        modelValue: 12000,
        min: 0,
        max: 100000,
        showMultiplier: true,
      },
    })
    expect(tierBps.find('[data-testid="bps-hint"]').text()).toBe('120.00% (1.20x)')
  })

  it('enforces required reason in ConfirmDialog before invoking onConfirm', async () => {
    const onConfirm = vi.fn(async () => {})
    const wrapper = mount(ConfirmDialog, {
      props: {
        open: true,
        title: '驳回申请',
        tone: 'danger',
        showReason: true,
        reasonRequired: true,
        onConfirm,
      },
      global: {
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })

    await wrapper.find('[data-testid="confirm-dialog-submit"]').trigger('click')
    expect(onConfirm).not.toHaveBeenCalled()
    expect(wrapper.find('[role="alert"]').text()).toContain('请填写')

    await wrapper.find('[data-testid="confirm-dialog-reason"]').setValue('资料不全')
    await wrapper.find('[data-testid="confirm-dialog-submit"]').trigger('click')
    await new Promise((r) => setTimeout(r, 0))
    expect(onConfirm).toHaveBeenCalledWith('资料不全')
  })

  it('resolves Tailwind v4 @source directives in all three apps to existing directories including mall-ui/src', () => {
    const frontendRoot = resolve(__dirname, '..')
    const expectedMallUiSrc = resolve(frontendRoot, 'packages/mall-ui/src')
    expect(existsSync(expectedMallUiSrc)).toBe(true)
    expect(statSync(expectedMallUiSrc).isDirectory()).toBe(true)

    for (const app of ['admin', 'merchant', 'storefront'] as const) {
      const cssFile = resolve(frontendRoot, `apps/${app}/src/styles/main.css`)
      const cssDir = resolve(cssFile, '..')
      const content = readFileSync(cssFile, 'utf8')
      const matches = Array.from(content.matchAll(/@source\s+"([^"]+)"\s*;/g))
      expect(matches.length).toBeGreaterThanOrEqual(2)

      const resolvedDirs = matches.map((m) => {
        const target = resolve(cssDir, m[1])
        expect(existsSync(target), `${app} @source "${m[1]}" -> ${target} does not exist`).toBe(true)
        expect(statSync(target).isDirectory(), `${app} @source "${m[1]}" is not a directory`).toBe(true)
        return target
      })
      expect(resolvedDirs).toContain(expectedMallUiSrc)
    }
  })
})

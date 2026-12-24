import { expect } from 'vitest'
import type { E2eHarness, MountedAppContext } from './harness'

export async function uploadAndPick(harness: E2eHarness, ctx: MountedAppContext) {
  const { wrapper } = ctx
  await wrapper.get('[data-testid="media-open"]').trigger('click')
  await harness.waitUntil(() => wrapper.text().includes('暂无匹配素材'), 'empty owner library')
  const upload = wrapper.get('[data-testid="media-upload"]')
  const bytes = Uint8Array.from(Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64'))
  const file = new File([bytes], 'g1.png', { type: 'image/png' })
  // jsdom's Blob lacks arrayBuffer in older versions.
  if (!file.arrayBuffer) Object.defineProperty(file, 'arrayBuffer', { value: async () => bytes.buffer })
  Object.defineProperty(upload.element, 'files', { value: [file] })
  await upload.trigger('change')
  await harness.waitUntil(() => wrapper.find('[data-testid="media-select"]').exists(), 'confirmed library preview')
  await wrapper.get('[data-testid="media-select"]').trigger('click')
  const url = wrapper.get('[data-testid="media-current"]').attributes('src')!
  expect(url).toContain('/library/')
  expect(url).not.toContain('?')
  return url
}

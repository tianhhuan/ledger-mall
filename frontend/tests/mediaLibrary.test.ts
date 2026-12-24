import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { MediaPicker } from '@ledgermall/ui'
import { uploadLibraryImage } from '@ledgermall/api'

const asset = { id: '42', fileName: 'cover.png', category: '封面', url: '/library/42.png', references: 1 }
function setup(references = 1) {
  const api = {
    listMedia: vi.fn().mockResolvedValue({ items: [{ ...asset, references }], hasMore: false, categories: ['封面'] }),
    deleteMedia: vi.fn().mockResolvedValue({ deleted: true }),
    categorizeMedia: vi.fn().mockResolvedValue({}), uploadImage: vi.fn(),
  }
  const wrapper = mount(MediaPicker, { props: { api, modelValue: asset.url } })
  return { wrapper, api }
}

describe('素材库', () => {
  it('filters, previews, protects in-use items and selects the canonical URL', async () => {
    const { wrapper, api } = setup()
    await wrapper.get('[data-testid="media-open"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[placeholder="搜索文件名"]').setValue('cover')
    await wrapper.get('select').setValue('封面')
    await flushPromises()
    expect(api.listMedia).toHaveBeenLastCalledWith({ keyword: 'cover', category: '封面', page: 1 })
    await wrapper.get('[data-testid="media-item"]').trigger('click')
    expect(wrapper.text()).toContain('已引用 1 次')
    expect(wrapper.get('[data-testid="media-delete"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="media-select"]').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[asset.url]])
  })

  it('recategorizes, requires confirmation and surfaces a concurrent binding conflict', async () => {
    const { wrapper, api } = setup(0)
    await wrapper.get('[data-testid="media-open"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="media-item"]').trigger('click')
    await wrapper.get('input[aria-label="修改分类"]').setValue('新品')
    await wrapper.findAll('button').find(b => b.text() === '保存分类')!.trigger('click')
    await flushPromises()
    expect(api.categorizeMedia).toHaveBeenCalledWith('42', '新品')
    await wrapper.get('[data-testid="media-item"]').trigger('click')
    api.deleteMedia.mockRejectedValueOnce(new Error('素材已被引用'))
    await wrapper.get('[data-testid="media-delete"]').trigger('click')
    expect(api.deleteMedia).not.toHaveBeenCalled()
    await wrapper.get('[data-testid="media-delete"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toBe('素材已被引用')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })

  it('never confirms a failed PUT or forwards the portal credentials to S3', async () => {
    const file = { name: 'cover.png', type: 'image/png', size: 6, arrayBuffer: async () => new ArrayBuffer(6) } as File
    const sign = vi.fn().mockResolvedValue({ objectKey: 'library/42', uploadUrl: 'https://storage.test/put?signature=abc', method: 'PUT' })
    const put = vi.fn().mockResolvedValue({ ok: false, status: 403 })
    const confirm = vi.fn()
    await expect(uploadLibraryImage(file, sign, confirm, put, vi.fn())).rejects.toThrow('上传失败')
    expect(put.mock.calls[0][1]).toMatchObject({ credentials: 'omit', headers: { 'Content-Type': 'image/png' } })
    expect(put.mock.calls[0][1].headers.Authorization).toBeUndefined()
    expect(confirm).not.toHaveBeenCalled()
  })
})

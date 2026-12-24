import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ReviewManagementCenter, type ReviewCenterItem, type ReviewCenterQuery } from '@ledgermall/ui'

const items: ReviewCenterItem[] = [
  {
    reviewNo: 'R1', memberNickname: '会员甲', skuName: '黑色', spuTitle: '耳机', rating: 5,
    status: 'PUBLISHED', content: '很好', merchantReply: null, images: ['https://bad.example/a.jpg'],
    createdAt: '2026-12-24T01:00:00.000Z',
  },
  {
    reviewNo: 'R2', memberNickname: '会员乙', skuName: '白色', spuTitle: '音箱', rating: 4,
    status: 'HIDDEN', content: '一般', merchantReply: '感谢反馈', images: [],
    createdAt: '2026-12-24T02:00:00.000Z',
  },
]

describe('可复用评价管理中心（跨商品分页、筛选、回复与状态）', () => {
  it('支持筛选、分页、图片加载失败兜底、并发回复防重与平台隐藏操作', async () => {
    const queries: ReviewCenterQuery[] = []
    let resolveReply: (() => void) | undefined
    const listReviews = vi.fn(async (query: ReviewCenterQuery) => {
      queries.push(query)
      return { items, total: 25, page: query.page, pageSize: query.pageSize }
    })
    const replyReview = vi.fn((_reviewNo: string, _reply: string) =>
      new Promise<void>((resolve) => { resolveReply = resolve }))
    const updateReviewStatus = vi.fn(async () => undefined)
    const wrapper = mount(ReviewManagementCenter, {
      props: {
        title: '平台评价管理', variant: 'admin', listReviews, replyReview, updateReviewStatus,
        canReply: true, canModerate: true, showFilters: true, pageSize: 10,
      },
    })
    await flushPromises()
    expect(listReviews).toHaveBeenCalledTimes(1)
    expect(queries[0]).toMatchObject({ page: 1, pageSize: 10 })
    expect(wrapper.get('[data-testid="review-item-R1"]').text()).toContain('会员甲')

    // 图片加载失败兜底
    await wrapper.get('[data-testid="review-item-R1"] img').trigger('error')
    expect(wrapper.get('[data-testid="review-item-R1"]').text()).toContain('图片加载失败')

    // 星级 / 是否回复 / 时间筛选
    await wrapper.get('[data-testid="review-filter-rating"]').setValue('5')
    await wrapper.get('[data-testid="review-filter-replied"]').setValue('false')
    await wrapper.get('[data-testid="review-filter-status"]').setValue('PUBLISHED')
    await wrapper.get('[data-testid="review-filter-from"]').setValue('2026-12-24T00:00')
    await wrapper.get('[data-testid="review-apply-filter"]').trigger('click')
    await flushPromises()
    const filtered = queries.at(-1)!
    expect(filtered).toMatchObject({ page: 1, rating: 5, replied: false, status: 'PUBLISHED' })
    expect(filtered.from).toMatch(/^2026-12-2\dT/)

    // 跨商品分页
    const nextBtn = wrapper.findAll('button').find((b) => b.text().includes('下一页'))!
    await nextBtn.trigger('click')
    await flushPromises()
    expect(queries.at(-1)!.page).toBe(2)
    expect(wrapper.text()).toContain('会员乙')

    // 并发回复仅提交一次并禁用按钮
    await wrapper.get('[data-testid="review-reply-input-R1"]').setValue('平台回复A')
    await wrapper.get('[data-testid="review-reply-btn-R1"]').trigger('click')
    await wrapper.get('[data-testid="review-reply-btn-R1"]').trigger('click')
    expect(replyReview).toHaveBeenCalledTimes(1)
    expect(replyReview).toHaveBeenCalledWith('R1', '平台回复A')
    expect(wrapper.get('[data-testid="review-reply-btn-R1"]').attributes('disabled')).toBeDefined()
    resolveReply!()
    await flushPromises()

    // 平台显示状态切换并刷新列表
    const listCountBeforeToggle = listReviews.mock.calls.length
    await wrapper.get('[data-testid="review-status-btn-R1"]').trigger('click')
    await flushPromises()
    expect(updateReviewStatus).toHaveBeenCalledWith('R1', 'HIDDEN')
    expect(listReviews.mock.calls.length).toBeGreaterThan(listCountBeforeToggle)
    wrapper.unmount()
  })
})

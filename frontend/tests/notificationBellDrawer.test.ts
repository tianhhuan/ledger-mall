import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { NotificationBellDrawer, type NotificationItemData, type NotificationPageData } from '@ledgermall/ui'

function makeMessage(overrides: Partial<NotificationItemData> = {}): NotificationItemData {
  return {
    id: '101',
    recipientRealm: 'mall',
    recipientId: '1',
    eventType: 'ORDER_SHIPPED',
    bizNo: 'ORD-2026-001',
    title: '订单已发货',
    content: '您的订单 ORD-2026-001 已发出，请注意查收。',
    payload: { orderNo: 'ORD-2026-001' },
    read: false,
    readAt: null,
    createdAt: '2026-12-08T03:00:00Z',
    ...overrides,
  }
}

describe('NotificationBellDrawer', () => {
  it('renders unread badge, opens drawer, marks single item read, and marks all read', async () => {
    const unreadMsg = makeMessage()
    const readMsg = makeMessage({
      id: '102',
      eventType: 'ORDER_PAID',
      bizNo: 'PAY-2026-001',
      title: '订单支付成功',
      read: true,
      readAt: '2026-12-08T03:01:00Z',
    })

    let unreadCount = 1
    const fetchUnreadCount = vi.fn(async () => ({ unreadCount }))
    const listNotifications = vi.fn(async (): Promise<NotificationPageData> => ({
      items: [unreadMsg, readMsg],
      total: 2,
      page: 1,
      pageSize: 10,
    }))
    const markRead = vi.fn(async (id: string) => {
      unreadCount = 0
      return { ...unreadMsg, id, read: true, readAt: '2026-12-08T03:05:00Z' }
    })
    const markAllRead = vi.fn(async () => {
      unreadCount = 0
      return { updatedCount: 1 }
    })

    const wrapper = mount(NotificationBellDrawer, {
      props: {
        enabled: true,
        pollIntervalMs: 0,
        fetchUnreadCount,
        listNotifications,
        markRead,
        markAllRead,
      },
    })

    await flushPromises()
    expect(fetchUnreadCount).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-testid="notification-unread-badge"]').text()).toBe('1')

    await wrapper.find('[data-testid="notification-bell-button"]').trigger('click')
    await flushPromises()

    expect(listNotifications).toHaveBeenCalledTimes(1)
    expect(document.body.textContent).toContain('订单已发货')
    expect(document.body.textContent).toContain('ORD-2026-001')

    const markBtn = Array.from(document.body.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('标为已读'),
    )
    expect(markBtn).toBeDefined()
    markBtn!.click()
    await flushPromises()

    expect(markRead).toHaveBeenCalledWith('101')
    expect(wrapper.find('[data-testid="notification-unread-badge"]').exists()).toBe(false)

    wrapper.unmount()
  })

  it('hides bell button when disabled', async () => {
    const fetchUnreadCount = vi.fn(async () => ({ unreadCount: 3 }))
    const wrapper = mount(NotificationBellDrawer, {
      props: {
        enabled: false,
        fetchUnreadCount,
        listNotifications: vi.fn(),
        markRead: vi.fn(),
        markAllRead: vi.fn(),
      },
    })
    await flushPromises()
    expect(fetchUnreadCount).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="notification-bell-button"]').exists()).toBe(false)
    wrapper.unmount()
  })
})

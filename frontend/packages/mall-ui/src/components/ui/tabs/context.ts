import type { InjectionKey, Ref } from 'vue'

export interface TabsContext {
  activeValue: Ref<string>
  setActive: (value: string) => void
}

export const TABS_CONTEXT_KEY: InjectionKey<TabsContext> = Symbol('ledgermall-tabs')

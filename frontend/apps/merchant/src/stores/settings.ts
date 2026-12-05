import { reactive, watch } from 'vue'
import { defineStore } from 'pinia'

const PREFERENCES_KEY = 'lm_merchant_preferences'

interface MerchantPreferences {
  dark: boolean
  collapsed: boolean
}

function loadPreferences(): MerchantPreferences {
  try {
    const raw = typeof localStorage !== 'undefined' ? localStorage.getItem(PREFERENCES_KEY) : null
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<MerchantPreferences>
      return {
        dark: parsed.dark === true,
        collapsed: parsed.collapsed === true,
      }
    }
  } catch {
    // Ignore storage read errors
  }
  return { dark: false, collapsed: false }
}

export const useSettingsStore = defineStore('merchant-settings', () => {
  const preferences = reactive<MerchantPreferences>(loadPreferences())

  watch(
    () => preferences.dark,
    (dark) => {
      if (typeof document !== 'undefined') {
        document.documentElement.classList.toggle('dark', dark)
      }
    },
    { immediate: true },
  )

  watch(
    preferences,
    (value) => {
      try {
        if (typeof localStorage !== 'undefined') {
          localStorage.setItem(PREFERENCES_KEY, JSON.stringify(value))
        }
      } catch {
        // Ignore storage write errors
      }
    },
    { deep: true },
  )

  return { preferences }
})

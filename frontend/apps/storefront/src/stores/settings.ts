import { reactive, watch } from 'vue'
import { defineStore } from 'pinia'

const PREFERENCES_KEY = 'lm_member_preferences'

interface StorefrontPreferences {
  dark: boolean
}

function loadPreferences(): StorefrontPreferences {
  try {
    const raw = typeof localStorage !== 'undefined' ? localStorage.getItem(PREFERENCES_KEY) : null
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<StorefrontPreferences>
      return { dark: parsed.dark === true }
    }
  } catch {
    // Ignore storage read errors
  }
  return { dark: false }
}

export const useSettingsStore = defineStore('storefront-settings', () => {
  const preferences = reactive<StorefrontPreferences>(loadPreferences())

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

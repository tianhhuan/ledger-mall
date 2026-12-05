import { reactive, watch } from 'vue'
import { defineStore } from 'pinia'

const PREFERENCES_KEY = 'lm_admin_preferences'

interface AdminPreferences {
  dark: boolean
  collapsed: boolean
}

function loadPreferences(): AdminPreferences {
  try {
    const raw = typeof localStorage !== 'undefined' ? localStorage.getItem(PREFERENCES_KEY) : null
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<AdminPreferences>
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

export const useSettingsStore = defineStore('admin-settings', () => {
  const preferences = reactive<AdminPreferences>(loadPreferences())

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

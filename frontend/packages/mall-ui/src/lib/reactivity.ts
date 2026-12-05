import { reactive, watchEffect } from 'vue'

export function reactiveOmit<T extends Record<string, any>, K extends keyof T>(
  obj: T,
  ...keys: K[]
): Omit<T, K> {
  const excluded = new Set<PropertyKey>(keys)
  const result = reactive({}) as Record<PropertyKey, unknown>
  watchEffect(() => {
    for (const key of Object.keys(result)) {
      if (!(key in obj) || excluded.has(key)) {
        delete result[key]
      }
    }
    for (const key of Object.keys(obj)) {
      if (!excluded.has(key)) {
        result[key] = obj[key]
      }
    }
  })
  return result as Omit<T, K>
}

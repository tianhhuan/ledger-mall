import path from 'node:path'
import { fileURLToPath, URL } from 'node:url'
import vue from '@vitejs/plugin-vue'
import type { Plugin } from 'vite'
import { defineConfig } from 'vitest/config'

function scopedAtAliasPlugin(): Plugin {
  const adminSrc = fileURLToPath(new URL('./apps/admin/src', import.meta.url))
  const merchantSrc = fileURLToPath(new URL('./apps/merchant/src', import.meta.url))
  const storefrontSrc = fileURLToPath(new URL('./apps/storefront/src', import.meta.url))
  const miniappSrc = fileURLToPath(new URL('./apps/miniapp/src', import.meta.url))
  return {
    name: 'scoped-at-alias-e2e',
    enforce: 'pre',
    resolveId(source, importer) {
      if (source.startsWith('@/')) {
        const normalizedImporter = importer?.replace(/\\/g, '/') ?? ''
        const base = normalizedImporter.includes('/apps/storefront/')
          ? storefrontSrc
          : normalizedImporter.includes('/apps/merchant/')
            ? merchantSrc
            : normalizedImporter.includes('/apps/miniapp/')
              ? miniappSrc
              : adminSrc
        return this.resolve(path.join(base, source.slice(2)), importer, { skipSelf: true })
      }
      return null
    },
  }
}

export default defineConfig({
  plugins: [scopedAtAliasPlugin(), vue()],
  resolve: {
    alias: {
      '@admin': fileURLToPath(new URL('./apps/admin/src', import.meta.url)),
      '@merchant': fileURLToPath(new URL('./apps/merchant/src', import.meta.url)),
      '@storefront': fileURLToPath(new URL('./apps/storefront/src', import.meta.url)),
    },
  },
  test: {
    environment: 'happy-dom',
    include: ['tests/e2e/**/*.e2e.ts'],
    testTimeout: 120_000,
    hookTimeout: 60_000,
    fileParallelism: false,
  },
})

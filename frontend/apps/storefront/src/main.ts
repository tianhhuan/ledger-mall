import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createStorefrontApi } from '@/api/storefrontClient'
import { createStorefrontRouter } from '@/router'
import { configureStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import '@/styles/main.css'
import App from './App.vue'

const app = createApp(App)
const pinia = createPinia()

configureStorefrontApi(
  createStorefrontApi({
    onUnauthorized: () => {
      useMemberAuthStore(pinia).handleUnauthorized()
    },
  }),
)

app.use(pinia)
useSettingsStore(pinia)
app.use(createStorefrontRouter(pinia))
app.mount('#app')

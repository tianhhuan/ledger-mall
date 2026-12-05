import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createMerchantApi } from '@/api/merchantClient'
import { createMerchantRouter } from '@/router'
import { configureMerchantApi, useMerchantAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import '@/styles/main.css'
import App from './App.vue'

const app = createApp(App)
const pinia = createPinia()

configureMerchantApi(
  createMerchantApi({
    onUnauthorized: () => {
      useMerchantAuthStore(pinia).handleUnauthorized()
    },
  }),
)

app.use(pinia)
useSettingsStore(pinia)
app.use(createMerchantRouter(pinia))
app.mount('#app')

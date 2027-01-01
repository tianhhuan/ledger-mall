import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createAdminApi } from '@/api/adminClient'
import { createAdminRouter } from '@/router'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import '@/styles/main.css'
import App from './App.vue'

const app = createApp(App)
const pinia = createPinia()

configureAdminApi(
  createAdminApi({
    onUnauthorized: () => {
      useAuthStore(pinia).handleUnauthorized()
    },
  }),
)

app.use(pinia)
useSettingsStore(pinia)
app.use(createAdminRouter(pinia))
app.mount('#app')

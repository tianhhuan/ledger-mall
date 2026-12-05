import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createAdminRouter } from '@/router'
import { useSettingsStore } from '@/stores/settings'
import '@/styles/main.css'
import App from './App.vue'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
useSettingsStore(pinia)
app.use(createAdminRouter(pinia))
app.mount('#app')

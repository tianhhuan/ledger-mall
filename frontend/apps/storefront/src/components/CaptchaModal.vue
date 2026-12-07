<script setup lang="ts">
import { ref, watch } from 'vue'
import { RefreshCw, ShieldCheck } from '@lucide/vue'
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
  Input,
} from '@ledgermall/ui'
import { getStorefrontApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  title?: string
  description?: string
  errorHint?: string
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  confirm: [payload: { captchaId: string; captchaCode: string }]
}>()

const api = getStorefrontApi()
const loading = ref(false)
const captchaId = ref('')
const imageDataUrl = ref('')
const captchaCode = ref('')
const localError = ref('')

async function loadCaptcha() {
  loading.value = true
  localError.value = ''
  captchaCode.value = ''
  try {
    const res = await api.issueCaptcha()
    captchaId.value = res.captchaId
    imageDataUrl.value = res.imageDataUrl
  } catch (err) {
    localError.value = err instanceof Error ? err.message : '加载图形验证码失败'
  } finally {
    loading.value = false
  }
}

function handleSubmit() {
  const code = captchaCode.value.trim()
  if (!captchaId.value || !code) {
    localError.value = '请输入图形验证码'
    return
  }
  emit('confirm', { captchaId: captchaId.value, captchaCode: code })
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      void loadCaptcha()
    }
  },
  { immediate: true },
)

defineExpose({ loadCaptcha })
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="sm:max-w-sm" data-testid="captcha-modal">
      <DialogHeader>
        <DialogTitle class="flex items-center gap-2 text-base">
          <ShieldCheck class="size-4 text-primary" />
          {{ title ?? '安全图形验证' }}
        </DialogTitle>
        <DialogDescription>
          {{ description ?? '请输入下方图形中的 4 位字符以继续操作。' }}
        </DialogDescription>
      </DialogHeader>
      <form class="space-y-4 pt-2" @submit.prevent="handleSubmit">
        <div class="flex items-center gap-3">
          <div class="flex h-10 w-32 items-center justify-center overflow-hidden rounded-lg border border-border bg-muted">
            <img
              v-if="imageDataUrl"
              :src="imageDataUrl"
              alt="图形验证码"
              class="h-10 w-30 cursor-pointer object-contain"
              data-testid="captcha-image"
              @click="loadCaptcha"
            />
            <span v-else class="text-xs text-muted-foreground">加载中...</span>
          </div>
          <Button type="button" variant="outline" size="sm" :disabled="loading" @click="loadCaptcha">
            <RefreshCw class="mr-1 size-3.5" />
            换一张
          </Button>
        </div>

        <div class="space-y-1.5">
          <Input
            v-model="captchaCode"
            placeholder="请输入 4 位验证码（不区分大小写）"
            maxlength="8"
            autocomplete="off"
            data-testid="captcha-code-input"
          />
          <p v-if="localError || errorHint" class="text-xs text-destructive">
            {{ localError || errorHint }}
          </p>
        </div>

        <div class="flex justify-end gap-2">
          <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
          <Button type="submit" :disabled="loading || !captchaId" data-testid="captcha-confirm-btn">
            确认提交
          </Button>
        </div>
      </form>
    </DialogContent>
  </Dialog>
</template>

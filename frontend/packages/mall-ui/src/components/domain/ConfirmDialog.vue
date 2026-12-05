<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { AlertTriangle } from '@lucide/vue'
import { Button } from '../ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '../ui/dialog'
import { Textarea } from '../ui/textarea'
import IdempotentButton from './IdempotentButton.vue'

const open = defineModel<boolean>('open', { default: false })

const props = withDefaults(
  defineProps<{
    title: string
    description?: string
    tone?: 'default' | 'warning' | 'danger'
    showReason?: boolean
    reasonRequired?: boolean
    reasonLabel?: string
    reasonPlaceholder?: string
    confirmText?: string
    cancelText?: string
    onConfirm?: (reason: string) => Promise<unknown> | unknown
  }>(),
  {
    tone: 'default',
    showReason: false,
    reasonRequired: false,
    reasonLabel: '操作原因 / 备注',
    reasonPlaceholder: '请输入原因或审核备注',
    confirmText: '确认执行',
    cancelText: '取消',
  },
)

const emit = defineEmits<{
  confirm: [reason: string]
}>()

const reason = ref('')
const localError = ref('')
const busy = ref(false)

const confirmVariant = computed(() => {
  if (props.tone === 'danger') return 'destructive' as const
  return 'default' as const
})

watch(open, (next) => {
  if (next) {
    reason.value = ''
    localError.value = ''
  }
})

async function handleConfirm() {
  localError.value = ''
  const trimmed = reason.value.trim()
  if (props.showReason && props.reasonRequired && !trimmed) {
    localError.value = `请填写${props.reasonLabel}`
    return
  }
  busy.value = true
  try {
    if (props.onConfirm) {
      await props.onConfirm(trimmed)
    } else {
      emit('confirm', trimmed)
    }
    open.value = false
  } catch (error) {
    localError.value = error instanceof Error ? error.message : '操作执行失败'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent>
      <DialogHeader>
        <div class="flex items-start gap-3">
          <span
            v-if="tone !== 'default'"
            class="mt-0.5 grid size-9 shrink-0 place-items-center rounded-xl"
            :class="tone === 'danger' ? 'bg-danger/12 text-danger' : 'bg-warning/15 text-warning'"
          >
            <AlertTriangle class="size-4.5" />
          </span>
          <div class="min-w-0 flex-1 space-y-1">
            <DialogTitle class="text-base font-semibold text-foreground">{{ title }}</DialogTitle>
            <DialogDescription v-if="description" class="text-sm text-muted-foreground">
              {{ description }}
            </DialogDescription>
          </div>
        </div>
      </DialogHeader>

      <slot />

      <div v-if="showReason" class="space-y-1.5">
        <label class="block text-xs font-medium text-foreground">
          {{ reasonLabel }}
          <span v-if="reasonRequired" class="text-danger">*</span>
        </label>
        <Textarea
          v-model="reason"
          :placeholder="reasonPlaceholder"
          :disabled="busy"
          data-testid="confirm-dialog-reason"
        />
      </div>

      <p
        v-if="localError"
        role="alert"
        class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
      >
        {{ localError }}
      </p>

      <DialogFooter>
        <Button type="button" variant="outline" :disabled="busy" @click="open = false">
          {{ cancelText }}
        </Button>
        <IdempotentButton
          :variant="confirmVariant"
          :loading="busy"
          data-testid="confirm-dialog-submit"
          :action="handleConfirm"
        >
          {{ confirmText }}
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>

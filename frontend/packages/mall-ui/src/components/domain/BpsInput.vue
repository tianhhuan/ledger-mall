<script setup lang="ts">
import { computed, ref, watch, type HTMLAttributes } from 'vue'
import { cn } from '../../lib/utils'

const modelValue = defineModel<number | null>({ default: null })

const props = withDefaults(
  defineProps<{
    min?: number
    max?: number
    showMultiplier?: boolean
    placeholder?: string
    disabled?: boolean
    id?: string
    name?: string
    class?: HTMLAttributes['class']
  }>(),
  {
    min: 0,
    max: 5000,
    showMultiplier: false,
    placeholder: '500',
    disabled: false,
  },
)

const emit = defineEmits<{
  'update:valid': [valid: boolean]
}>()

const BPS_INT_PATTERN = /^-?\d+$/

function formatBpsPercent(bps: number): string {
  const negative = bps < 0
  const abs = Math.abs(bps)
  const whole = Math.floor(abs / 100)
  const frac = String(abs % 100).padStart(2, '0')
  return `${negative ? '-' : ''}${whole}.${frac}%`
}

function formatBpsMultiplier(bps: number): string {
  const abs = Math.max(0, bps)
  const whole = Math.floor(abs / 10000)
  const frac = String(Math.floor((abs % 10000) / 100)).padStart(2, '0')
  return `${whole}.${frac}x`
}

const rawText = ref<string>(
  modelValue.value !== null && modelValue.value !== undefined ? String(modelValue.value) : '',
)
const validationError = ref<string>('')

function validateAndEmit(text: string) {
  const trimmed = text.trim()
  if (!trimmed) {
    validationError.value = ''
    modelValue.value = null
    emit('update:valid', true)
    return
  }

  if (!BPS_INT_PATTERN.test(trimmed)) {
    validationError.value = '请输入整数基点（bps）'
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  const parsed = Number.parseInt(trimmed, 10)
  if (!Number.isSafeInteger(parsed)) {
    validationError.value = '基点数值超出范围'
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  if (parsed < props.min || parsed > props.max) {
    validationError.value = `基点范围需在 ${props.min} ~ ${props.max} 之间（${formatBpsPercent(props.min)} ~ ${formatBpsPercent(props.max)}）`
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  validationError.value = ''
  modelValue.value = parsed
  emit('update:valid', true)
}

function handleInput(event: Event) {
  const target = event.target as HTMLInputElement
  rawText.value = target.value
  validateAndEmit(target.value)
}

watch(modelValue, (next) => {
  if (next === null || next === undefined) {
    if (!validationError.value && rawText.value.trim() !== '') {
      rawText.value = ''
    }
    return
  }
  if (rawText.value.trim() === String(next)) {
    return
  }
  rawText.value = String(next)
  validationError.value = ''
})

const hasError = computed(() => validationError.value.length > 0)
const hintText = computed(() => {
  if (modelValue.value === null || hasError.value) return ''
  const pct = formatBpsPercent(modelValue.value)
  if (props.showMultiplier) {
    return `${pct} (${formatBpsMultiplier(modelValue.value)})`
  }
  return pct
})
</script>

<template>
  <div class="space-y-1">
    <div
      :class="cn(
        'flex h-10 items-center overflow-hidden rounded-md border bg-card transition-colors focus-within:border-ring',
        hasError ? 'border-danger' : 'border-input',
        disabled && 'opacity-50',
        props.class,
      )"
    >
      <input
        :id="id"
        :name="name"
        type="text"
        inputmode="numeric"
        :value="rawText"
        :placeholder="placeholder"
        :disabled="disabled"
        :aria-invalid="hasError"
        class="h-full min-w-0 flex-1 bg-transparent px-3 text-sm tabular-nums text-foreground placeholder:text-muted-foreground outline-none"
        @input="handleInput"
      >
      <span
        v-if="hintText"
        data-testid="bps-hint"
        class="shrink-0 select-none border-l border-border bg-muted/60 px-2.5 py-2 text-xs font-medium tabular-nums text-muted-foreground"
      >
        {{ hintText }}
      </span>
      <span
        v-else
        class="shrink-0 select-none border-l border-border bg-muted/40 px-2.5 py-2 text-xs text-muted-foreground"
      >
        bps
      </span>
    </div>
    <p v-if="hasError" class="text-xs text-danger" role="alert">
      {{ validationError }}
    </p>
  </div>
</template>

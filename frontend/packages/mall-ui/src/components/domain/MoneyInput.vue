<script setup lang="ts">
import { computed, ref, watch, type HTMLAttributes } from 'vue'
import { formatCents, parseYuanToCents } from '@ledgermall/api'
import { cn } from '../../lib/utils'

const modelValue = defineModel<number | null>({ default: null })

const props = withDefaults(
  defineProps<{
    minCents?: number
    maxCents?: number
    allowNegative?: boolean
    placeholder?: string
    disabled?: boolean
    id?: string
    name?: string
    currencySymbol?: string
    class?: HTMLAttributes['class']
  }>(),
  {
    minCents: 0,
    allowNegative: false,
    placeholder: '0.00',
    disabled: false,
    currencySymbol: '¥',
  },
)

const emit = defineEmits<{
  'update:valid': [valid: boolean]
}>()

function formatForInput(cents: number | null | undefined): string {
  if (cents === null || cents === undefined) return ''
  return formatCents(cents, { symbol: '', grouping: false, fallback: '' })
}

const rawText = ref<string>(formatForInput(modelValue.value))
const validationError = ref<string>('')

function validateAndEmit(text: string) {
  const trimmed = text.trim()
  if (!trimmed) {
    validationError.value = ''
    modelValue.value = null
    emit('update:valid', true)
    return
  }

  let parsed: number
  try {
    parsed = parseYuanToCents(trimmed)
  } catch {
    validationError.value = '请输入有效金额（最多两位小数，如 19.99）'
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  if (!props.allowNegative && parsed < 0) {
    validationError.value = '金额不能为负数'
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  if (props.minCents !== undefined && parsed < props.minCents) {
    validationError.value = `金额不能低于 ${formatCents(props.minCents)}`
    modelValue.value = null
    emit('update:valid', false)
    return
  }

  if (props.maxCents !== undefined && parsed > props.maxCents) {
    validationError.value = `金额不能超过 ${formatCents(props.maxCents)}`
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
  try {
    if (rawText.value.trim() !== '' && parseYuanToCents(rawText.value) === next) {
      return
    }
  } catch {
    // Overwrite invalid text with incoming valid model value
  }
  rawText.value = formatForInput(next)
  validationError.value = ''
})

const hasError = computed(() => validationError.value.length > 0)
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
      <span class="select-none border-r border-border bg-muted/60 px-2.5 py-2 text-xs font-medium text-muted-foreground">
        {{ currencySymbol }}
      </span>
      <input
        :id="id"
        :name="name"
        type="text"
        inputmode="decimal"
        :value="rawText"
        :placeholder="placeholder"
        :disabled="disabled"
        :aria-invalid="hasError"
        class="h-full min-w-0 flex-1 bg-transparent px-3 text-sm tabular-nums text-foreground placeholder:text-muted-foreground outline-none"
        @input="handleInput"
      >
      <span
        v-if="modelValue !== null && !hasError"
        class="hidden pr-2.5 text-[11px] tabular-nums text-muted-foreground sm:inline"
      >
        {{ modelValue }} 分
      </span>
    </div>
    <p v-if="hasError" class="text-xs text-danger" role="alert">
      {{ validationError }}
    </p>
  </div>
</template>

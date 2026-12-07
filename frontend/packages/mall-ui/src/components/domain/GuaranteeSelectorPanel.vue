<script setup lang="ts">
import { Badge, Button } from '@ledgermall/ui'

export interface GuaranteeOptionItem {
  id: string
  name: string
}

const props = withDefaults(
  defineProps<{
    title?: string
    options: readonly GuaranteeOptionItem[]
    selected?: readonly GuaranteeOptionItem[]
    modelValue: string[]
    canEdit?: boolean
    submitTestId?: string
    variant?: 'admin' | 'merchant'
  }>(),
  {
    title: '保障服务标签',
    selected: () => [],
    canEdit: true,
    submitTestId: 'bind-guarantees-btn',
    variant: 'admin',
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: string[]]
  save: []
}>()

function toggleId(id: string, checked: boolean) {
  const next = new Set(props.modelValue)
  if (checked) {
    next.add(id)
  } else {
    next.delete(id)
  }
  emit('update:modelValue', Array.from(next))
}
</script>

<template>
  <div
    v-if="options.length > 0 || selected.length > 0"
    class="space-y-3 rounded-xl border border-border p-3 text-xs"
    :class="variant === 'admin' ? 'bg-card p-4' : ''"
  >
    <div class="flex items-center justify-between gap-2">
      <p class="font-semibold text-foreground">{{ title }}</p>
      <Button
        v-if="canEdit && options.length > 0"
        type="button"
        size="sm"
        :data-testid="submitTestId"
        @click="emit('save')"
      >
        保存保障标签
      </Button>
    </div>
    <div v-if="canEdit && options.length > 0" class="flex flex-wrap gap-3">
      <label
        v-for="g in options"
        :key="g.id"
        class="flex cursor-pointer items-center gap-1.5 text-xs text-foreground"
      >
        <input
          type="checkbox"
          :checked="modelValue.includes(g.id)"
          class="size-3.5 rounded border-border"
          @change="toggleId(g.id, ($event.target as HTMLInputElement).checked)"
        />
        <span>{{ g.name }}</span>
      </label>
    </div>
    <div v-else class="flex flex-wrap gap-1.5">
      <Badge v-for="g in selected" :key="g.id" variant="info">
        {{ g.name }}
      </Badge>
    </div>
  </div>
</template>

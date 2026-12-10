<script setup lang="ts">
/** A complete prompt; pasted text is set apart from what the user typed */
import { promptParts } from '../utils/prompt'

const props = defineProps<{ text: string }>()
const parts = computed(() => promptParts(props.text))
</script>

<template>
  <div class="space-y-2 text-sm leading-relaxed text-default">
    <template v-for="(p, i) in parts" :key="i">
      <p v-if="p.kind === 'text'" class="whitespace-pre-wrap break-words">{{ p.text }}</p>
      <div v-else class="rounded-md border border-default bg-elevated/50 px-3 py-2">
        <div class="mb-1 flex items-center gap-1 text-xs text-muted">
          <UIcon name="i-lucide-clipboard" class="w-3 h-3" />Pasted text
        </div>
        <p class="whitespace-pre-wrap break-words">{{ p.text }}</p>
      </div>
    </template>
  </div>
</template>

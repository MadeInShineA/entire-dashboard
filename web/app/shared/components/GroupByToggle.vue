<script setup lang="ts">
/** Show AI work by session or by checkpoint (shared by the Tree and Files pages) */
const { groupBy, setGroupBy } = useGroupBy()

const options = [
  { value: 'sessions', label: 'Sessions', icon: 'i-lucide-messages-square' },
  { value: 'checkpoints', label: 'Checkpoints', icon: 'i-lucide-git-commit' },
] as const
</script>

<template>
  <UFieldGroup role="group" aria-label="Show by">
    <UButton
      v-for="o in options"
      :key="o.value"
      :label="o.label"
      :icon="o.icon"
      color="neutral"
      :variant="groupBy === o.value ? 'subtle' : 'outline'"
      :class="groupBy === o.value ? 'text-primary' : 'text-muted'"
      :aria-pressed="groupBy === o.value"
      @click="setGroupBy(o.value)"
    />
  </UFieldGroup>
</template>

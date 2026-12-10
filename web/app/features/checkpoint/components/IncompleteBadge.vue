<script setup lang="ts">
/** Marks a session recorded without any reply of the agent */
</script>

<template>
  <UTooltip text="Only the prompts were recorded, without the agent's replies, tool calls or tokens">
    <UBadge size="sm" color="warning" variant="subtle" icon="i-lucide-triangle-alert" class="shrink-0 text-amber-800 dark:text-amber-300">Incomplete</UBadge>
  </UTooltip>
</template>

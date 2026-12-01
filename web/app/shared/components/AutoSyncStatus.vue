<script setup lang="ts">
/** Sidebar line showing the automatic checkpoint sync; click to sync now */
defineProps<{ collapsed?: boolean }>()

const { syncing, lastRunAt, lastResult, error, run } = useAutoSync()

const failures = computed(() => lastResult.value?.failed ?? [])

const icon = computed(() => {
  if (syncing.value) return 'i-lucide-refresh-cw'
  if (error.value || failures.value.length) return 'i-lucide-triangle-alert'
  return 'i-lucide-circle-check'
})

const label = computed(() => {
  if (syncing.value) return 'Syncing repositories…'
  if (error.value) return 'Sync failed'
  if (failures.value.length) return `${failures.value.length} repositor${failures.value.length === 1 ? 'y' : 'ies'} failed to sync`
  if (lastRunAt.value) {
    const time = new Date(lastRunAt.value).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    return `Up to date · ${time}`
  }
  return 'Sync repositories'
})

const tooltip = computed(() => {
  if (syncing.value) return 'Fetching new checkpoints from the repositories not synced in the last 2 minutes'
  if (error.value) return `${error.value}. Click to retry.`
  if (failures.value.length) {
    return failures.value.map((f) => `${f.repoName}: ${f.message}`).join('\n') + '\nClick to retry.'
  }
  return 'Repositories are synced when the dashboard opens, and every 15 minutes on the server. Click to sync now.'
})
</script>

<template>
  <UTooltip :text="tooltip" :content="{ side: 'right' }" :ui="{ content: 'max-w-sm h-auto whitespace-pre-line' }">
    <button
      type="button"
      class="flex w-full items-center gap-2 rounded-md px-2.5 py-1.5 text-xs transition-colors hover:bg-elevated disabled:cursor-default"
      :class="error || failures.length ? 'text-warning' : 'text-muted'"
      :disabled="syncing"
      :aria-label="label"
      @click="run()"
    >
      <UIcon :name="icon" class="size-4 shrink-0" :class="syncing && 'animate-spin'" />
      <span v-if="!collapsed" class="truncate">{{ label }}</span>
    </button>
  </UTooltip>
</template>

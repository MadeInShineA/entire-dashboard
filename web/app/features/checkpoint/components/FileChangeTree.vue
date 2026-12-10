<script setup lang="ts">
/** Changed files as a tree, with their line counts; a file can be picked or opened on the Files page */
import { buildFileTree, collapseSingleChildChains, collectFolderPaths, flattenTree } from '../utils/file-tree'

const props = defineProps<{
  files: { file: string; additions: number; deletions: number }[]
  selected?: string | null
}>()

const emit = defineEmits<{
  select: [file: string]
  openInFiles: [file: string]
}>()

const tree = computed(() => collapseSingleChildChains(buildFileTree(props.files)))
const expanded = ref<Set<string>>(new Set())
watch(tree, (t) => { expanded.value = collectFolderPaths(t) }, { immediate: true })
const nodes = computed(() => flattenTree(tree.value, expanded.value))

function toggle(path: string) {
  const next = new Set(expanded.value)
  if (!next.delete(path)) next.add(path)
  expanded.value = next
}
</script>

<template>
  <div v-if="nodes.length">
    <div v-for="{ node, depth } in nodes" :key="node.fullPath || node.name" class="group flex items-center min-w-0">
      <button
        type="button"
        class="flex items-center gap-1.5 py-1 px-2 rounded-md text-sm min-w-0 w-full text-left transition-colors"
        :class="[
          depth > 0 && 'border-l border-default',
          node.isFile && selected === node.fullPath ? 'bg-primary/10 text-primary' : 'hover:bg-elevated',
        ]"
        :style="{ paddingLeft: `${8 + depth * 14}px` }"
        :title="node.fullPath"
        :aria-expanded="node.isFile ? undefined : expanded.has(node.fullPath)"
        @click="node.isFile ? emit('select', node.fullPath) : toggle(node.fullPath)"
      >
        <UIcon
          v-if="!node.isFile"
          :name="expanded.has(node.fullPath) ? 'i-lucide-chevron-down' : 'i-lucide-chevron-right'"
          class="w-3.5 h-3.5 shrink-0 text-muted"
        />
        <UIcon
          :name="node.isFile ? 'i-lucide-file-code' : expanded.has(node.fullPath) ? 'i-lucide-folder-open' : 'i-lucide-folder'"
          class="w-4 h-4 shrink-0 text-muted"
        />
        <span class="flex-1 truncate">{{ node.name }}</span>
        <span v-if="node.isFile" class="shrink-0 text-xs tabular-nums">
          <span class="text-green-600 dark:text-green-500">+{{ node.additions ?? 0 }}</span>
          <span class="ml-1 text-red-600 dark:text-red-500">-{{ node.deletions ?? 0 }}</span>
        </span>
      </button>
      <UTooltip v-if="node.isFile" text="Open in Files: sessions and line-by-line history">
        <UButton
          icon="i-lucide-file-search"
          size="xs"
          color="neutral"
          variant="ghost"
          class="shrink-0 opacity-60 group-hover:opacity-100"
          aria-label="Open in Files"
          @click="emit('openInFiles', node.fullPath)"
        />
      </UTooltip>
    </div>
  </div>
  <div v-else class="text-sm text-muted">No files</div>
</template>

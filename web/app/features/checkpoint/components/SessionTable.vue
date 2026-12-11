<template>
  <div class="space-y-4">
    <!-- Empty state -->
    <div v-if="isEmpty" class="text-center py-16 text-gray-500 dark:text-gray-400">
      <UIcon name="i-lucide-messages-square" class="w-12 h-12 mx-auto mb-4 opacity-50" />
      <p>No Sessions</p>
    </div>

    <!-- Table + Pagination -->
    <template v-else>
      <UTable :data="listData" :columns="columns" class="flex-1" />
      <SessionDetailSlideover v-model:open="detailOpen" :sessions="detailSessions" />

      <div class="flex justify-between items-center pt-4 border-t border-gray-200 dark:border-gray-700">
        <div class="text-sm text-default">Total {{ total }} items</div>
        <div class="flex items-center gap-3">
          <UPagination
            v-model:page="currentPage"
            :items-per-page="currentSize"
            :total="total"
            :max="7"
          />
          <USelect v-model="currentSize" :items="pageSizeOptions" class="w-36" />
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="tsx">
import { UButton, UDropdownMenu } from '#components'
import IncompleteBadge from './IncompleteBadge.vue'
import SessionDetailSlideover from './SessionDetailSlideover.vue'
import type { DropdownMenuItem } from '@nuxt/ui'
import type { Row } from '@tanstack/vue-table'
import { openExternal } from '~/shared/utils/browser'
import type { SessionCommit, SessionSummary } from '../types/session.types'
import type { PagerPayload } from '~/shared/types/api'
import { promptLabel } from '../utils/prompt'
import { formatTokenCount } from '~/shared/utils/format'
import AgentBadge from '~/features/overview/components/AgentBadge.vue'
import { formatDateTime } from '~/shared/utils/date'

const props = defineProps<{
  listData: SessionSummary[]
  listPager: PagerPayload<SessionSummary> | null
  pager: { page: number; size: number }
  pageSizeOptions: { label: string; value: number }[]
}>()

const emit = defineEmits<{
  pageChange: [page: number]
  updateSize: [size: number]
}>()

const { open: detailOpen, sessions: detailSessions, show } = useSessionDetail()
const openSession = (session: SessionSummary) => show(session.repoId, [session.sessionId])

const isEmpty = computed(() => !props.listData?.length)
const total = computed(() => props.listPager?.total ?? 0)

const currentPage = computed({
  get: () => props.listPager?.page ?? 1,
  set: (v) => emit('pageChange', v),
})

const currentSize = computed({
  get: () => props.pager.size,
  set: (v) => emit('updateSize', v),
})

const columns = [
  {
    accessorKey: 'prompt',
    header: 'First Prompt',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="flex items-center gap-2">
        <button
          type="button"
          class="group max-w-[280px] w-full text-left inline-flex items-center gap-1.5 px-1.5 py-0.5 -mx-1.5 -my-0.5 rounded hover:bg-primary/10 transition-colors"
          title="Open session details"
          onClick={() => openSession(row.original)}
        >
          <span class="truncate block text-primary hover:underline font-medium">{promptLabel(row.original.prompt) || row.original.sessionId}</span>
        </button>
        {row.original.promptsOnly && <IncompleteBadge />}
      </div>
    ),
  },
  {
    accessorKey: 'authors',
    header: 'Author',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{row.original.authors.join(', ') || '-'}</div>
    ),
  },
  {
    accessorKey: 'lastCommitTime',
    header: 'Last Commit',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="whitespace-nowrap text-default">{formatDateTime(row.original.lastCommitTime)}</div>
    ),
  },
  {
    accessorKey: 'repoName',
    header: 'Repository',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{row.original.repoName || '-'}</div>
    ),
  },
  {
    accessorKey: 'branches',
    header: 'Branch',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{row.original.branches.join(', ') || '-'}</div>
    ),
  },
  {
    accessorKey: 'agent',
    header: 'Agent',
    cell: ({ row }: { row: Row<SessionSummary> }) =>
      <AgentBadge agent={row.original.agent} />,
  },
  {
    id: 'commits',
    header: 'Commits',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{row.original.commits.length}</div>
    ),
  },
  {
    accessorKey: 'filesTouched',
    header: 'Files',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{row.original.filesTouched}</div>
    ),
  },
  {
    accessorKey: 'tokenUsage',
    header: 'Tokens',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default">{formatTokenCount(row.original.tokenUsage)}</div>
    ),
  },
  {
    accessorKey: 'additions',
    header: 'Additions / Deletions',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-default whitespace-nowrap">
        <span class="text-green-600 dark:text-green-500">+{row.original.additions}</span>
        <span class="text-gray-400 mx-1">/</span>
        <span class="text-red-600 dark:text-red-500">-{row.original.deletions}</span>
      </div>
    ),
  },
  {
    id: 'actions',
    cell: ({ row }: { row: Row<SessionSummary> }) => (
      <div class="text-right">
        <UDropdownMenu content={{ align: 'end' }} items={getRowMenuItems(row)}>
          <UButton icon="i-lucide-ellipsis-vertical" color="neutral" variant="ghost" class="ml-auto" />
        </UDropdownMenu>
      </div>
    ),
  },
]

function getRowMenuItems(row: Row<SessionSummary>): DropdownMenuItem[] {
  // Commits are latest first
  const commitUrl = row.original.commits.find((c: SessionCommit) => c.commitUrl)?.commitUrl
  return [
    { type: 'label', label: 'Actions' },
    {
      label: 'View details',
      icon: 'i-lucide-eye',
      onSelect: () => openSession(row.original),
    },
    {
      label: 'View latest commit in git repository',
      icon: 'i-lucide-external-link',
      disabled: !commitUrl,
      onSelect: () => {
        if (commitUrl) openExternal(commitUrl)
      },
    },
  ]
}
</script>

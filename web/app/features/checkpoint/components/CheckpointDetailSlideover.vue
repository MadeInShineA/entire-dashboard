<script setup lang="ts">
import { sessionApi } from '../api/session.api'
import { parseTranscript } from '../utils/transcript-parser'
import {
  buildFileTree,
  collapseSingleChildChains,
  flattenTree,
  collectFolderPaths,
} from '../utils/file-tree'
import { checkpointCreatedAt } from '../utils/checkpoint-time'
import { formatDate } from '~/shared/utils/format'
import type { CheckpointDTO } from '../types/checkpoint.types'
import type { CheckpointShare } from '~/features/commit-graph/types/commit-graph.types'
import type { SessionDTO } from '../types/session.types'
import type { ParsedTranscript } from '../utils/transcript-parser'

const props = defineProps<{
  checkpoint: CheckpointDTO | null
  /** Session (Session.id) to select when opening; defaults to the first one */
  focusSessionId?: number | null
  /** Repo-relative file to show the diff of when opening */
  focusFile?: string | null
  /**
   * Every checkpoint of the commit being looked at (Tree page). A commit can carry several (squashed or regrouped
   * commits, a squash merge): they are listed so one can switch between them
   */
  commitCheckpoints?: CheckpointDTO[] | null
  /** Each of those checkpoints' share of the commit's lines */
  commitShares?: CheckpointShare[] | null
  /** The commit's SHA */
  commitSha?: string | null
}>()

const open = defineModel<boolean>('open', { default: false })

/** Checkpoint shown: the one opened, or another of the commit's checkpoints picked in the list */
const activeCheckpoint = ref<CheckpointDTO | null>(null)
watch(
  () => [props.checkpoint, open.value] as const,
  ([checkpoint, isOpen]) => {
    if (isOpen) activeCheckpoint.value = checkpoint
  },
  { immediate: true }
)

/** The commit's checkpoints, when there are several to switch between */
const commitList = computed(() => (props.commitCheckpoints?.length ?? 0) > 1 ? props.commitCheckpoints! : [])
const shareById = computed(() => new Map((props.commitShares ?? []).map((s) => [s.checkpointId, s])))
/** Prompt of each listed checkpoint (its first session's), loaded when the list is shown */
const promptById = ref<Map<number, string | null>>(new Map())
watch(
  () => [commitList.value, open.value] as const,
  async ([list, isOpen]) => {
    if (!isOpen || !list.length) return
    const entries = await Promise.all(list.map(async (cp) => {
      try {
        const rows = await sessionApi.list(cp.id)
        return [cp.id, rows.find((r) => r.promptPreview)?.promptPreview ?? null] as const
      } catch {
        return [cp.id, null] as const
      }
    }))
    promptById.value = new Map(entries)
  },
  { immediate: true }
)

function checkpointWhen(cp: CheckpointDTO): string {
  const t = checkpointCreatedAt(cp.checkpointId)
  return t != null ? formatDate(new Date(t), 'YYYY-MM-DD HH:mm') : cp.checkpointId.slice(0, 12)
}

function checkpointLines(cp: CheckpointDTO): string {
  const share = shareById.value.get(cp.id)
  return share ? `+${share.additions} −${share.deletions} in this commit` : `+${cp.additions ?? 0} −${cp.deletions ?? 0}`
}

const sessions = ref<SessionDTO[]>([])
const sessionsLoading = ref(false)
const selectedSessionIndex = ref(0)
const transcriptRaw = ref<string | null>(null)
const transcriptLoading = ref(false)
const parsedTranscript = ref<ParsedTranscript | null>(null)
/** Show the whole session so far instead of this checkpoint's part (Entire stores the whole session in each checkpoint) */
const fullSession = ref(false)
const scope = computed(() => parsedTranscript.value?.scope ?? null)
/**
 * A part that starts mid-turn begins with the turn's prompt, then skips to the checkpoint's own messages:
 * the transcript is shown in two pieces around a note saying what was left out
 */
const promptHead = computed<ParsedTranscript | null>(() => {
  const p = parsedTranscript.value
  const n = p?.scope?.promptLine != null ? (p.scope.promptMessages ?? 0) : 0
  return p && n > 0 ? { ...p, messages: p.messages.slice(0, n) } : null
})
const ownPart = computed<ParsedTranscript | null>(() => {
  const p = parsedTranscript.value
  if (!p || !promptHead.value) return p
  return { ...p, messages: p.messages.slice(promptHead.value.messages.length) }
})

/** The checkpoint's part is a strict subset of the session: offer the whole session */
const isPartial = computed(() => {
  const s = scope.value
  return !!s && (s.startLine > 0 || s.endLine < s.totalLines)
})
const selectedFile = ref<string | null>(null)
const expandedPaths = ref<Set<string>>(new Set())

const selectedSession = computed(() => {
  const idx = selectedSessionIndex.value
  return sessions.value[idx] ?? null
})

watch(
  () => [activeCheckpoint.value, open.value] as const,
  async ([checkpoint, isOpen]) => {
    if (!checkpoint || !isOpen) return
    sessionsLoading.value = true
    try {
      sessions.value = await sessionApi.list(checkpoint.id)
      // The session to focus belongs to the checkpoint that was opened, not to one picked in the list
      const focusIdx = props.focusSessionId != null && checkpoint === props.checkpoint
        ? sessions.value.findIndex((s) => s.id === props.focusSessionId)
        : -1
      selectedSessionIndex.value = Math.max(focusIdx, 0)
      selectedFile.value = null
      fullSession.value = false
      await loadTranscript(sessions.value[selectedSessionIndex.value]?.id)
      if (props.focusFile) {
        selectedFile.value = matchTranscriptFile(props.focusFile)
      }
    } finally {
      sessionsLoading.value = false
    }
  }
)

/// Transcript paths may be absolute or relative to the agent's cwd; repo paths are relative to the git root
function pathsMatch(a: string, b: string): boolean {
  return a === b || a.endsWith('/' + b) || b.endsWith('/' + a)
}

function matchTranscriptFile(repoPath: string): string | null {
  const changes = parsedTranscript.value?.fileChanges ?? []
  return changes.find((c) => c.file === repoPath)?.file
    ?? changes.find((c) => pathsMatch(c.file, repoPath))?.file
    ?? null
}

/// Map a transcript file path to the repo-relative path listed in the session's files_touched
function toRepoPath(transcriptPath: string): string {
  let touched: string[] = []
  try {
    touched = JSON.parse(selectedSession.value?.filesTouchedJson || '[]')
  } catch {
    touched = []
  }
  return touched.find((t) => t === transcriptPath)
    ?? touched.find((t) => pathsMatch(transcriptPath, t))
    ?? transcriptPath.replace(/^\/+/, '')
}

/// From an inline edit in the chat: switch to the session's full diff for that file
function showDiffFor(rawPath: string) {
  const match = matchTranscriptFile(rawPath)
  if (match) selectedFile.value = match
}

function openInFiles(transcriptPath: string) {
  if (!activeCheckpoint.value) return
  open.value = false
  navigateTo({
    path: '/admin/files',
    query: {
      repoId: String(activeCheckpoint.value.repoId),
      path: toRepoPath(transcriptPath),
    },
  })
}

/// Incremented per load so a slow response for a previously selected session is discarded
let transcriptRequest = 0

async function loadTranscript(sessionId?: number) {
  const request = ++transcriptRequest
  if (!sessionId) {
    transcriptRaw.value = null
    parsedTranscript.value = null
    transcriptLoading.value = false
    return
  }
  transcriptLoading.value = true
  let raw: string | null = null
  let parsed: ParsedTranscript | null = null
  try {
    try {
      parsed = await sessionApi.getNormalizedTranscript(sessionId, fullSession.value)
    } catch {
      raw = await sessionApi.getContent(sessionId, 'transcript')
      parsed = parseTranscript(raw)
    }
  } catch {
    raw = null
    parsed = null
  }
  if (request !== transcriptRequest) return
  transcriptRaw.value = raw
  parsedTranscript.value = parsed
  transcriptLoading.value = false
}

async function selectSession(idx: number) {
  selectedSessionIndex.value = idx
  selectedFile.value = null
  fullSession.value = false
  const session = sessions.value[idx]
  if (session) {
    await loadTranscript(session.id)
  }
}

async function toggleFullSession() {
  fullSession.value = !fullSession.value
  selectedFile.value = null
  await loadTranscript(selectedSession.value?.id)
}

function selectFile(file: string) {
  selectedFile.value = selectedFile.value === file ? null : file
}

const fileTree = computed(() => {
  const changes = parsedTranscript.value?.fileChanges ?? []
  const tree = buildFileTree(changes)
  return collapseSingleChildChains(tree)
})

const flatNodes = computed(() => flattenTree(fileTree.value, expandedPaths.value))

function toggleExpand(path: string) {
  const next = new Set(expandedPaths.value)
  if (next.has(path)) next.delete(path)
  else next.add(path)
  expandedPaths.value = next
}

watch(
  () => parsedTranscript.value?.fileChanges,
  (changes) => {
    if (!changes?.length) {
      expandedPaths.value = new Set()
      return
    }
    const tree = buildFileTree(changes)
    const collapsed = collapseSingleChildChains(tree)
    expandedPaths.value = collectFolderPaths(collapsed)
  },
  { immediate: true }
)

/// Subtitle under a session: the agent (and model) recorded in its metadata
const sessionSubtitle = (idx: number) => {
  const session = sessions.value[idx]
  if (!session) return ''
  return [session.agent || 'Unknown agent', session.model].filter(Boolean).join(' · ')
}
</script>

<template>
  <USlideover
    v-model:open="open"
    :ui="{
      content: 'right-0 inset-y-0 w-[1200px] max-w-[96vw]',
      header: 'flex items-center justify-between px-6 py-4 border-b border-gray-200 dark:border-gray-700',
      body: 'p-0 overflow-hidden flex flex-col',
    }"
  >
    <template #header>
      <div class="flex items-center gap-2 min-w-0">
        <h2 class="text-base font-medium truncate">
          {{ activeCheckpoint?.checkpointId ?? 'Checkpoint' }}
        </h2>
        <span v-if="activeCheckpoint?.repoName" class="text-sm text-gray-500 truncate">
          {{ activeCheckpoint.repoName }}
        </span>
      </div>
      <UButton color="neutral" variant="ghost" icon="i-lucide-x" size="md" square @click="open = false" />
    </template>

    <template #body>
      <div v-if="!activeCheckpoint" class="p-6 text-gray-500">
        Select a checkpoint
      </div>

      <div v-else class="flex flex-1 min-h-0">
        <!-- Left sidebar: Sessions + Files -->
        <div class="w-64 shrink-0 border-r border-gray-200 dark:border-gray-700 flex flex-col overflow-hidden">
          <div v-if="commitList.length" class="p-3 border-b border-gray-200 dark:border-gray-700 max-h-[45%] overflow-auto shrink-0">
            <div class="text-xs font-medium text-gray-500 uppercase tracking-wider mb-2">
              Checkpoints on <span class="font-mono normal-case">{{ commitSha?.slice(0, 7) ?? 'this commit' }}</span>
              ({{ commitList.length }})
            </div>
            <div class="space-y-1">
              <button
                v-for="cp in commitList"
                :key="cp.id"
                type="button"
                class="w-full text-left px-3 py-2 rounded-md text-sm transition-colors"
                :class="activeCheckpoint?.id === cp.id
                  ? 'bg-primary/10 text-primary'
                  : 'hover:bg-gray-100 dark:hover:bg-gray-800 text-default'"
                :aria-current="activeCheckpoint?.id === cp.id ? 'true' : undefined"
                @click="activeCheckpoint = cp"
              >
                <div class="font-medium truncate" :title="promptById.get(cp.id) ?? cp.checkpointId">
                  {{ promptById.get(cp.id) || cp.checkpointId }}
                </div>
                <div class="text-xs text-gray-500 mt-0.5 truncate tabular-nums">
                  {{ checkpointWhen(cp) }} · {{ checkpointLines(cp) }}
                </div>
              </button>
            </div>
          </div>
          <div class="p-3 border-b border-gray-200 dark:border-gray-700">
            <div class="text-xs font-medium text-gray-500 uppercase tracking-wider mb-2">Sessions</div>
            <div v-if="sessionsLoading" class="flex justify-center py-4">
              <UIcon name="i-lucide-loader-2" class="w-5 h-5 animate-spin text-primary" />
            </div>
            <div v-else class="space-y-1">
              <button
                v-for="(s, i) in sessions"
                :key="s.id"
                type="button"
                class="w-full text-left px-3 py-2 rounded-md text-sm transition-colors"
                :class="[
                  selectedSessionIndex === i
                    ? 'bg-primary/10 text-primary'
                    : 'hover:bg-gray-100 dark:hover:bg-gray-800 text-default',
                ]"
                @click="selectSession(i)"
              >
                <div class="font-medium truncate">{{ s.promptPreview || `Session ${i}` }}</div>
                <div class="text-xs text-gray-500 mt-0.5 truncate" :title="sessionSubtitle(i)">
                  {{ sessionSubtitle(i) }}
                </div>
              </button>
            </div>
          </div>

          <div class="flex-1 p-3 overflow-auto min-h-0">
            <div class="text-xs font-medium text-gray-500 uppercase tracking-wider mb-2">
              Files {{ parsedTranscript?.fileChanges?.length ?? 0 }}
            </div>
            <div v-if="transcriptLoading" class="text-sm text-gray-500">Loading...</div>
            <div v-else-if="flatNodes.length" class="space-y-0">
              <div
                v-for="{ node, depth } in flatNodes"
                :key="node.fullPath || node.name"
                class="group flex items-center min-w-0"
              >
              <component
                :is="node.isFile ? 'button' : 'div'"
                :type="node.isFile ? 'button' : undefined"
                class="flex items-center gap-1.5 py-1 px-2 rounded-md text-sm min-w-0 w-full text-left transition-colors"
                :class="[
                  depth > 0 && 'border-l border-gray-200 dark:border-gray-600',
                  node.isFile && selectedFile === node.fullPath && 'bg-primary/10 text-primary',
                  node.isFile && selectedFile !== node.fullPath && 'hover:bg-gray-100 dark:hover:bg-gray-800',
                  !node.isFile && 'cursor-pointer',
                ]"
                :style="{ paddingLeft: `${12 + depth * 16}px` }"
                @click="node.isFile ? selectFile(node.fullPath) : toggleExpand(node.fullPath)"
              >
                <span
                  v-if="!node.isFile"
                  class="shrink-0"
                >
                  <UIcon
                    :name="expandedPaths.has(node.fullPath) ? 'i-lucide-chevron-down' : 'i-lucide-chevron-right'"
                    class="w-3.5 h-3.5 text-gray-500"
                  />
                </span>
                <span v-else class="w-4 shrink-0" />
                <UIcon
                  :name="node.isFile ? 'i-lucide-file-code' : (expandedPaths.has(node.fullPath) ? 'i-lucide-folder-open' : 'i-lucide-folder')"
                  class="w-4 h-4 shrink-0 text-gray-500"
                />
                <span class="flex-1 truncate">{{ node.name }}</span>
                <span
                  v-if="node.isFile && (node.additions !== undefined || node.deletions !== undefined)"
                  class="shrink-0 text-xs text-gray-500 tabular-nums"
                >
                  +{{ node.additions ?? 0 }} -{{ node.deletions ?? 0 }}
                </span>
              </component>
              <UTooltip v-if="node.isFile" text="Open in Files: sessions and line-by-line history">
                <UButton
                  icon="i-lucide-file-search"
                  size="xs"
                  color="neutral"
                  variant="ghost"
                  class="shrink-0 opacity-60 group-hover:opacity-100"
                  aria-label="Open in Files"
                  @click="openInFiles(node.fullPath)"
                />
              </UTooltip>
              </div>
            </div>
            <div v-else-if="!transcriptLoading" class="text-sm text-gray-500">
              No files
            </div>
          </div>
        </div>

        <!-- Right: Transcript or Diff -->
        <div class="flex-1 min-w-0 flex flex-col overflow-hidden">
          <div v-if="transcriptLoading" class="flex-1 flex items-center justify-center p-8">
            <UIcon name="i-lucide-loader-2" class="w-8 h-8 animate-spin text-primary" />
          </div>

          <div v-else-if="selectedFile && parsedTranscript" class="flex-1 overflow-auto p-4 space-y-3">
            <UButton
              size="xs"
              color="neutral"
              variant="soft"
              icon="i-lucide-arrow-left"
              label="Back to conversation"
              @click="selectedFile = null"
            />
            <SessionFileDiffView
              :parsed="parsedTranscript"
              :file="selectedFile"
            />
          </div>

          <div v-else-if="parsedTranscript" class="flex-1 overflow-auto p-4 space-y-3">
            <div
              v-if="scope && (isPartial || scope.fullSession)"
              class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-default bg-elevated/50 px-3 py-2 text-xs text-muted"
            >
              <span class="flex items-center gap-1.5 min-w-0">
                <UIcon :name="scope.fullSession ? 'i-lucide-scroll-text' : 'i-lucide-scissors'" class="w-3.5 h-3.5 shrink-0" />
                <template v-if="scope.fullSession">
                  Whole session up to this checkpoint, including the work of earlier checkpoints.
                </template>
                <template v-else>
                  Only this checkpoint's part of the session<template v-if="scope.inferred">
                    (estimated: Entire did not record where it starts)</template>.
                  Entire saves the whole session in every checkpoint.
                </template>
              </span>
              <UButton
                size="xs"
                color="neutral"
                variant="outline"
                :icon="scope.fullSession ? 'i-lucide-scissors' : 'i-lucide-scroll-text'"
                :label="scope.fullSession ? 'This checkpoint only' : 'Show whole session'"
                @click="toggleFullSession"
              />
            </div>
            <div
              v-if="!parsedTranscript.messages.length && scope && !scope.fullSession"
              class="py-8 text-center text-sm text-muted"
            >
              No messages in this checkpoint's part of the session.
            </div>
            <template v-if="promptHead">
              <SessionTranscriptViewer
                :parsed="promptHead"
                @show-file-diff="showDiffFor"
                @open-in-files="openInFiles"
              />
              <div class="flex items-center gap-3 text-xs text-muted" role="separator">
                <span class="flex-1 border-t border-dashed border-accented" aria-hidden="true" />
                <span v-if="scope?.skippedMessages">
                  {{ scope.skippedMessages }} earlier step{{ scope.skippedMessages === 1 ? '' : 's' }} of this prompt belong to the previous checkpoint
                </span>
                <span v-else>Earlier steps of this prompt belong to the previous checkpoint</span>
                <span class="flex-1 border-t border-dashed border-accented" aria-hidden="true" />
              </div>
              <div
                v-if="!ownPart?.messages.length"
                class="py-4 text-center text-sm text-muted"
              >
                No further messages in this checkpoint's part.
              </div>
            </template>
            <SessionTranscriptViewer
              v-if="ownPart"
              :parsed="ownPart"
              @show-file-diff="showDiffFor"
              @open-in-files="openInFiles"
            />
          </div>

          <div v-else class="flex-1 flex items-center justify-center p-8 text-gray-500">
            No transcript
          </div>
        </div>
      </div>
    </template>
  </USlideover>
</template>

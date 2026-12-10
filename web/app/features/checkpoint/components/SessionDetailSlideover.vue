<script setup lang="ts">
/**
 * An agent session as a whole: its files on the left; its first prompt, then its commits with the checkpoints behind
 * them, or the whole conversation on the right. Commits, checkpoints and files open in the checkpoint panel.
 */
import CheckpointDetailSlideover from './CheckpointDetailSlideover.vue'
import FileChangeTree from './FileChangeTree.vue'
import PromptText from './PromptText.vue'
import SessionTranscriptViewer from './SessionTranscriptViewer.vue'
import AgentBadge from '~/features/overview/components/AgentBadge.vue'
import { sessionApi } from '../api/session.api'
import { checkpointCreatedAt } from '../utils/checkpoint-time'
import { promptLabel } from '../utils/prompt'
import { formatDateTime } from '~/shared/utils/date'
import { formatTokenCount } from '~/shared/utils/format'
import type { CheckpointDTO } from '../types/checkpoint.types'
import type { SessionCommit, SessionDetail } from '../types/session.types'
import type { ParsedTranscript } from '../utils/transcript-parser'

const props = defineProps<{
  /** Session to show; with several (a commit can hold work of several), they are listed to switch between them */
  sessions: SessionDetail[]
  /** Commit the panel was opened from, marked in the list */
  commitSha?: string | null
  /** Repo-relative file to show the diff of when opening a commit */
  focusFile?: string | null
}>()

const open = defineModel<boolean>('open', { default: false })

const selectedIndex = ref(0)
const session = computed(() => props.sessions[selectedIndex.value] ?? null)
const view = ref<'overview' | 'conversation'>('overview')
watch(() => props.sessions, () => { selectedIndex.value = 0 })

// "Open in Files" leads to another page or file: don't stay over it
const route = useRoute()
watch(() => route.fullPath, () => { open.value = false })

const details = computed(() => {
  const s = session.value
  if (!s) return []
  const first = s.commits[s.commits.length - 1]?.commitTime
  return [
    { label: 'Author', value: s.authors.join(', ') || '-' },
    { label: 'Branch', value: s.branches.join(', ') || '-' },
    { label: 'Model', value: s.model || '-' },
    { label: 'Tokens', value: formatTokenCount(s.tokenUsage) },
    ...(s.commits.length > 1 ? [{ label: 'First commit', value: formatDateTime(first) }] : []),
    { label: 'Last commit', value: formatDateTime(s.lastCommitTime) },
  ]
})

// ---- commits and their checkpoints -----------------------------------------
interface CheckpointItem {
  checkpoint: CheckpointDTO
  prompt: string | null
  /** The checkpoint goes on with the prompt of the one before it */
  samePrompt: boolean
}

/** Oldest first, so the list reads on from the first prompt */
const commits = computed(() => {
  const s = session.value
  if (!s) return []
  const promptOf = new Map(s.prompts.map((p) => [p.checkpointId, p.prompt ?? null]))
  const checkpointOf = new Map(s.checkpoints.map((c) => [c.id, c]))
  let previous = s.prompt ?? null
  return [...s.commits].reverse().map((commit) => {
    const checkpoints: CheckpointItem[] = commit.shares.flatMap((share) => {
      const checkpoint = checkpointOf.get(share.checkpointId)
      if (!checkpoint) return []
      const prompt = promptOf.get(checkpoint.id) ?? null
      const samePrompt = !!prompt && prompt === previous
      previous = prompt ?? previous
      return [{ checkpoint, prompt, samePrompt }]
    })
    return {
      commit,
      checkpoints,
      additions: commit.shares.reduce((n, x) => n + (x.additions ?? 0), 0),
      deletions: commit.shares.reduce((n, x) => n + (x.deletions ?? 0), 0),
    }
  })
})

/** Checkpoints whose long prompt is shown in full */
const expanded = ref<Set<number>>(new Set())
const isLong = (prompt: string) => prompt.length > 280 || prompt.split('\n').length > 4
function toggleExpanded(id: number) {
  const next = new Set(expanded.value)
  if (!next.delete(id)) next.add(id)
  expanded.value = next
}

// ---- sections --------------------------------------------------------------
const promptSection = ref<HTMLElement | null>(null)
const commitSection = ref<HTMLElement | null>(null)
async function goTo(section: 'prompt' | 'commits') {
  view.value = 'overview'
  await nextTick()
  const el = section === 'prompt' ? promptSection.value : commitSection.value
  el?.scrollIntoView({ block: 'start' })
}

// ---- whole conversation ----------------------------------------------------
const transcript = shallowRef<ParsedTranscript | null>(null)
const transcriptLoading = ref(false)
const transcriptFailed = ref(false)
/** A slow response for a previously shown session is discarded */
let request = 0
watch([session, open], () => {
  request++
  view.value = 'overview'
  transcript.value = null
  transcriptLoading.value = false
  expanded.value = new Set()
})

async function showConversation() {
  view.value = 'conversation'
  // Entire saves the whole session so far in every checkpoint: the latest one has all of it
  const saveId = session.value?.prompts.at(-1)?.saveId
  if (saveId == null || transcript.value || transcriptLoading.value) return
  const mine = ++request
  transcriptLoading.value = true
  transcriptFailed.value = false
  try {
    const loaded = await sessionApi.getNormalizedTranscript(saveId, true)
    if (mine === request) transcript.value = loaded
  } catch {
    if (mine === request) transcriptFailed.value = true
  } finally {
    if (mine === request) transcriptLoading.value = false
  }
}

// ---- checkpoint panel ------------------------------------------------------
const checkpointOpen = ref(false)
const picked = shallowRef<{ checkpoint: CheckpointDTO; commit: SessionCommit | null; file: string | null } | null>(null)
const pickedCheckpoints = computed(() => {
  const ids = new Set(picked.value?.commit?.shares.map((s) => s.checkpointId))
  return session.value?.checkpoints.filter((c) => ids.has(c.id)) ?? []
})
const pickedSaveId = computed(() =>
  session.value?.prompts.find((p) => p.checkpointId === picked.value?.checkpoint.id)?.saveId
)

function openCheckpoint(checkpoint: CheckpointDTO | undefined, commit: SessionCommit | null, file = props.focusFile ?? null) {
  if (!checkpoint) return
  picked.value = { checkpoint, commit, file }
  checkpointOpen.value = true
}

const treeFiles = computed(() =>
  (session.value?.files ?? []).map((f) => ({ file: f.path, additions: f.additions, deletions: f.deletions }))
)

/** Show a file's changes in the last checkpoint that changed it */
function openFile(path: string) {
  const s = session.value
  const file = s?.files.find((f) => f.path === path)
  if (!s || !file) return
  const commit = s.commits.find((c) => c.shares.some((x) => x.checkpointId === file.checkpointId)) ?? null
  openCheckpoint(s.checkpoints.find((c) => c.id === file.checkpointId), commit, path)
}

/** Transcript paths may be absolute or relative to the agent's folder */
const repoPath = (raw: string) => {
  const p = raw.replaceAll('\\', '/')
  return session.value?.files.find((f) => p === f.path || p.endsWith(`/${f.path}`) || f.path.endsWith(`/${p}`))?.path ?? null
}

function openInFiles(path: string | null) {
  if (!path || !session.value) return
  open.value = false
  navigateTo({ path: '/admin/files', query: { repoId: String(session.value.repoId), path } })
}
</script>

<template>
  <USlideover
    v-model:open="open"
    title="Session"
    :ui="{
      content: 'right-0 inset-y-0 w-[1200px] max-w-[96vw]',
      header: 'flex items-center justify-between gap-4 px-6 py-4 border-b border-default',
      body: 'p-0 sm:p-0 overflow-hidden flex flex-col',
    }"
  >
    <template #header>
      <div class="min-w-0">
        <div class="flex items-center gap-2">
          <UIcon name="i-lucide-messages-square" class="w-4 h-4 shrink-0 text-primary" />
          <h2 class="text-base font-semibold text-highlighted">Session</h2>
          <AgentBadge v-if="session?.agent" :agent="session.agent" />
          <IncompleteBadge v-if="session?.promptsOnly" />
          <span v-if="session?.repoName" class="text-sm text-muted truncate">{{ session.repoName }}</span>
        </div>
        <div class="mt-0.5 font-mono text-xs text-muted truncate">{{ session?.sessionId }}</div>
      </div>
      <UButton color="neutral" variant="ghost" icon="i-lucide-x" size="md" square aria-label="Close" @click="open = false" />
    </template>

    <template #body>
      <div v-if="session" class="flex flex-1 min-h-0 flex-col md:flex-row">
        <!-- Left: details and files -->
        <aside class="md:w-80 shrink-0 max-h-[35%] md:max-h-none overflow-y-auto border-b md:border-b-0 md:border-r border-default">
          <section v-if="sessions.length > 1" class="p-4 border-b border-default">
            <h3 class="mb-2 text-sm font-semibold text-highlighted">Sessions on this commit ({{ sessions.length }})</h3>
            <button
              v-for="(s, i) in sessions"
              :key="s.sessionId"
              type="button"
              class="block w-full text-left px-2 py-1.5 rounded-md text-sm transition-colors"
              :class="i === selectedIndex ? 'bg-primary/10 text-primary' : 'hover:bg-elevated text-default'"
              :aria-current="i === selectedIndex ? 'true' : undefined"
              @click="selectedIndex = i"
            >
              <span class="line-clamp-2">{{ promptLabel(s.prompt) || s.sessionId }}</span>
            </button>
          </section>

          <dl class="p-4 space-y-1.5 border-b border-default text-sm">
            <div v-for="d in details" :key="d.label" class="flex gap-3">
              <dt class="w-24 shrink-0 text-muted">{{ d.label }}</dt>
              <dd class="min-w-0 break-words text-default">{{ d.value }}</dd>
            </div>
            <div class="flex gap-3">
              <dt class="w-24 shrink-0 text-muted">Lines</dt>
              <dd class="tabular-nums">
                <span class="text-green-600 dark:text-green-500">+{{ session.additions }}</span>
                <span class="ml-1.5 text-red-600 dark:text-red-500">-{{ session.deletions }}</span>
              </dd>
            </div>
          </dl>

          <section class="p-4">
            <h3 class="mb-2 text-sm font-semibold text-highlighted">Files ({{ session.files.length }})</h3>
            <FileChangeTree :files="treeFiles" @select="openFile" @open-in-files="openInFiles" />
          </section>
        </aside>

        <!-- Right: prompt and commits, or the conversation -->
        <div class="flex flex-1 min-w-0 min-h-0 flex-col">
          <nav class="flex flex-wrap gap-1 px-4 py-2 border-b border-default" aria-label="Session sections">
            <UButton label="Prompt" icon="i-lucide-text" color="neutral" variant="ghost" size="sm" @click="goTo('prompt')" />
            <UButton
              :label="`Commits (${session.commits.length}) and checkpoints (${session.checkpoints.length})`"
              icon="i-lucide-git-commit"
              color="neutral"
              variant="ghost"
              size="sm"
              @click="goTo('commits')"
            />
            <UButton
              label="Whole conversation"
              icon="i-lucide-scroll-text"
              color="neutral"
              :variant="view === 'conversation' ? 'soft' : 'ghost'"
              :aria-pressed="view === 'conversation'"
              size="sm"
              @click="showConversation"
            />
          </nav>

          <div v-if="view === 'overview'" class="flex-1 min-h-0 overflow-y-auto">
            <UAlert
              v-if="session.promptsOnly"
              color="warning"
              variant="subtle"
              icon="i-lucide-triangle-alert"
              title="Incomplete session"
              description="Only the prompts were recorded, without the agent's replies, tool calls or tokens. This happens when a checkpoint is made by hand from parts of a conversation instead of by Entire's hooks. The same conversation may then appear as several sessions."
              class="m-4 w-auto"
              :ui="{ title: 'text-highlighted', description: 'text-default opacity-100' }"
            />
            <section ref="promptSection" class="px-6 py-5 border-b border-default">
              <h3 class="mb-2 text-sm font-semibold text-highlighted">First prompt</h3>
              <PromptText v-if="session.prompt" :text="session.prompt" />
              <p v-else class="text-sm text-muted">No prompt recorded.</p>
            </section>

            <section ref="commitSection" class="px-6 py-5">
              <h3 class="text-sm font-semibold text-highlighted">Commits and checkpoints</h3>
              <p class="mb-3 text-xs text-muted">Oldest first. Under each commit, the checkpoints saved with it and the prompt each one answers.</p>
              <ol class="space-y-3">
                <li
                  v-for="{ commit, checkpoints, additions, deletions } in commits"
                  :key="commit.sha"
                  class="rounded-lg border"
                  :class="commit.sha === commitSha ? 'border-primary' : 'border-default'"
                >
                  <div class="flex items-start gap-2 px-4 py-3">
                    <UIcon name="i-lucide-git-commit" class="mt-0.5 w-4 h-4 shrink-0 text-muted" />
                    <div class="min-w-0 flex-1">
                      <button
                        type="button"
                        class="text-left text-sm font-medium text-highlighted hover:text-primary hover:underline break-words"
                        @click="openCheckpoint(checkpoints[0]?.checkpoint, commit)"
                      >
                        {{ commit.message?.split('\n')[0] || commit.sha.slice(0, 7) }}
                      </button>
                      <div class="mt-0.5 text-xs text-muted tabular-nums">
                        <span class="font-mono">{{ commit.sha.slice(0, 7) }}</span> · {{ formatDateTime(commit.commitTime) }} ·
                        <span class="text-green-600 dark:text-green-500">+{{ additions }}</span>
                        <span class="ml-1 text-red-600 dark:text-red-500">-{{ deletions }}</span>
                      </div>
                    </div>
                    <UButton
                      v-if="commit.commitUrl"
                      icon="i-lucide-external-link"
                      size="xs"
                      color="neutral"
                      variant="ghost"
                      :to="commit.commitUrl"
                      target="_blank"
                      aria-label="View in git repository"
                    />
                  </div>

                  <div
                    v-for="{ checkpoint, prompt, samePrompt } in checkpoints"
                    :key="checkpoint.id"
                    class="flex items-start gap-3 border-t border-default px-4 py-3 pl-10"
                  >
                    <div class="min-w-0 flex-1 space-y-1">
                      <p v-if="samePrompt" class="text-sm text-muted italic">Same prompt as above</p>
                      <template v-else-if="prompt">
                        <div :class="isLong(prompt) && !expanded.has(checkpoint.id) && 'max-h-[4.5rem] overflow-hidden'">
                          <PromptText :text="prompt" />
                        </div>
                        <UButton
                          v-if="isLong(prompt)"
                          :label="expanded.has(checkpoint.id) ? 'Show less' : 'Show full prompt'"
                          color="primary"
                          variant="link"
                          size="xs"
                          class="p-0"
                          :aria-expanded="expanded.has(checkpoint.id)"
                          @click="toggleExpanded(checkpoint.id)"
                        />
                      </template>
                      <div class="text-xs text-muted tabular-nums">
                        <span class="font-mono">{{ checkpoint.checkpointId }}</span>
                        <template v-if="checkpointCreatedAt(checkpoint.checkpointId)"> · {{ formatDateTime(checkpointCreatedAt(checkpoint.checkpointId)) }}</template>
                        · {{ checkpoint.filesTouched ?? 0 }} file{{ checkpoint.filesTouched === 1 ? '' : 's' }}
                        · {{ formatTokenCount(checkpoint.tokenUsage) }} tokens
                      </div>
                    </div>
                    <UButton
                      label="Open"
                      trailing-icon="i-lucide-chevron-right"
                      size="xs"
                      color="neutral"
                      variant="outline"
                      :aria-label="`Open checkpoint ${checkpoint.checkpointId}`"
                      @click="openCheckpoint(checkpoint, commit)"
                    />
                  </div>
                </li>
              </ol>
            </section>
          </div>

          <div v-else class="flex-1 min-h-0 overflow-y-auto px-6 py-5">
            <div v-if="transcriptLoading" class="flex justify-center py-12">
              <UIcon name="i-lucide-loader-2" class="w-8 h-8 animate-spin text-primary" />
            </div>
            <SessionTranscriptViewer
              v-else-if="transcript"
              :parsed="transcript"
              @show-file-diff="(raw) => openFile(repoPath(raw) ?? '')"
              @open-in-files="(raw) => openInFiles(repoPath(raw))"
            />
            <p v-else class="py-12 text-center text-sm text-muted">
              {{ transcriptFailed ? 'The conversation could not be loaded.' : 'No conversation recorded.' }}
            </p>
          </div>
        </div>

        <CheckpointDetailSlideover
          v-model:open="checkpointOpen"
          :checkpoint="picked?.checkpoint ?? null"
          :commit-checkpoints="pickedCheckpoints"
          :commit-shares="picked?.commit?.shares"
          :commit-sha="picked?.commit?.sha"
          :focus-session-id="pickedSaveId"
          :focus-file="picked?.file"
          :from-session-id="session.sessionId"
        />
      </div>
    </template>
  </USlideover>
</template>

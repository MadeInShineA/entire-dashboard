<script setup lang="ts">
import CheckpointDetailSlideover from '~/features/checkpoint/components/CheckpointDetailSlideover.vue'
import SessionDetailSlideover from '~/features/checkpoint/components/SessionDetailSlideover.vue'
import FileSessionList from '~/features/file-history/components/FileSessionList.vue'
import FileBlameView from '~/features/file-history/components/FileBlameView.vue'
import FileTreePanel from '~/features/file-history/components/FileTreePanel.vue'
import { fileHistoryApi } from '~/features/file-history/api/file-history.api'
import { groupBySession, rowsOf } from '~/features/file-history/utils/group-sessions'
import { formatDate } from '~/shared/utils/format'
import { promptLabel } from '~/features/checkpoint/utils/prompt'
import type { CheckpointDTO } from '~/features/checkpoint/types/checkpoint.types'
import type { RepoDTO } from '~/features/repository/types/repoDTO'
import type { FileHistory, FileLine, FileList, FileSession } from '~/features/file-history/types/file-history.types'

definePageMeta({
  layout: 'admin',
  middleware: 'auth',
})

const route = useRoute()
const router = useRouter()
const { lastRepoId, setLastRepo } = useLastRepo()

const repos = ref<RepoDTO[]>([])
const repoId = ref<number | undefined>()
const branch = ref<string | undefined>()
const path = ref<string | null>(null)
/** Commit to view the file at (a checkpoint's); null = branch head */
const at = ref<string | null>(null)

const fileList = ref<FileList | null>(null)
const history = ref<FileHistory | null>(null)
const loadingFiles = ref(false)
const loadingHistory = ref(false)
const error = ref<string | null>(null)
const selectedKey = ref<number | null>(null)

const { groupBy } = useGroupBy()
const { open: sessionOpen, sessions: detailSessions, show: showSessions } = useSessionDetail()
// Keys change with the grouping
watch(groupBy, () => { selectedKey.value = null })

const detailOpen = ref(false)
const detailCheckpoint = ref<CheckpointDTO | null>(null)
const detailSessionId = ref<number | null>(null)
const detailFocusFile = ref<string | null>(null)

const repoItems = computed(() => repos.value.map((r) => ({ label: r.name, value: r.id })))
const branchItems = computed(() => (fileList.value?.branches ?? []).map((b) => ({ label: b, value: b })))

// ---- keys, labels, colors --------------------------------------------------
// The server lists a session once per checkpoint; a checkpoint without session metadata is keyed by -checkpoint.id.
// When showing sessions, the rows of a session are merged and share the key of its latest one.
const keyOf = (row: FileSession) => row.session?.id ?? -row.checkpoint.id
const rows = computed(() => {
  const all = history.value?.sessions ?? []
  return groupBy.value === 'sessions' ? groupBySession(all) : all
})
const rowKeyByOwnKey = computed(() =>
  new Map(rows.value.flatMap((row) => rowsOf(row).map((r) => [keyOf(r), keyOf(row)] as const)))
)
const ownLineKey = (line: FileLine) =>
  line.sessionId ?? (line.checkpointId != null ? -line.checkpointId : null)
const lineKey = (line: FileLine) => {
  const key = ownLineKey(line)
  return key == null ? null : rowKeyByOwnKey.value.get(key) ?? key
}
const rowByOwnKey = computed(() => new Map((history.value?.sessions ?? []).map((r) => [keyOf(r), r])))
const rowOfLine = (line: FileLine) => rowByOwnKey.value.get(ownLineKey(line) ?? NaN) ?? null

/** Oldest first, so labels stay stable as new sessions are added */
const chronological = computed(() =>
  [...rows.value].sort(
    (a, b) => rowsOf(a)[0]!.checkpoint.commitTime - rowsOf(b)[0]!.checkpoint.commitTime
      // Checkpoints of a squashed commit share its time: their ids (ULID) give the order they were made in
      || rowsOf(a)[0]!.checkpoint.checkpointId.localeCompare(rowsOf(b)[0]!.checkpoint.checkpointId)
      || (a.session?.sessionIndex ?? 0) - (b.session?.sessionIndex ?? 0)
  )
)
const labelByKey = computed(() => new Map(chronological.value.map((r, i) => [keyOf(r), `S${i + 1}`])))
/** Color slots only for sessions that still own lines, in fixed chronological order */
const slotByKey = computed(() => {
  const m = new Map<number, number>()
  chronological.value.filter((r) => r.currentLines > 0).forEach((r, i) => m.set(keyOf(r), i))
  return m
})
const rowByKey = computed(() => new Map(rows.value.map((r) => [keyOf(r), r])))

// ---- versions --------------------------------------------------------------
const CURRENT = 'current'
const firstLine = (s?: string | null) => s?.split('\n')[0] ?? ''

const shortDate = (time: number) => formatDate(new Date(time), 'YYYY-MM-DD HH:mm')
/** A prompt can be a whole brief: keep labels to one short line */
const clip = (s: string, max = 80) => (s.length > max ? `${s.slice(0, max - 1).trimEnd()}…` : s)

/** A commit one can view the file at, with the rows (checkpoints, or sessions) it is the version of */
interface Version {
  sha: string
  time: number
  rows: FileSession[]
}

/**
 * The versions one can view, newest first: the commit of each checkpoint that touched the file or, when showing
 * sessions, the commit each session's work on the file ended with (the file after that session)
 */
const versions = computed<Version[]>(() => {
  const bySha = new Map<string, Version>()
  for (const row of rows.value) {
    const sha = row.checkpoint.commitSha
    if (!sha) continue
    const v = bySha.get(sha) ?? { sha, time: row.checkpoint.commitTime, rows: [] }
    v.rows.push(row)
    bySha.set(sha, v)
  }
  return [...bySha.values()].sort((a, b) => b.time - a.time)
})

function versionLabel(v: Version): string {
  const row = v.rows[0]!
  if (groupBy.value === 'sessions') {
    const labels = v.rows.map((r) => labelByKey.value.get(keyOf(r))).join(', ')
    const what = clip(promptLabel(row.session?.promptPreview) || firstLine(row.checkpoint.commitMessage))
    return `${labels} · ${shortDate(v.time)} · ${what}`
  }
  return `${shortDate(v.time)} · ${v.sha.slice(0, 7)} · ${firstLine(row.checkpoint.commitMessage)}`
}

/** Version being viewed; null at the branch head, or at a commit that is not a version of the current grouping */
const viewedVersion = computed(() => (at.value ? versions.value.find((v) => v.sha.startsWith(at.value!)) ?? null : null))
/**
 * Checkpoint whose commit is being viewed, even when it is not a version of the current grouping
 * (e.g. a checkpoint in the middle of a session, opened from a link or before switching to sessions)
 */
const viewedCheckpoint = computed(() =>
  at.value ? history.value?.sessions.find((r) => r.checkpoint.commitSha?.startsWith(at.value!))?.checkpoint ?? null : null
)
const checkpointLabel = (c: CheckpointDTO) => `${shortDate(c.commitTime)} · ${c.commitSha.slice(0, 7)} · ${firstLine(c.commitMessage)}`

const versionItems = computed(() => {
  const items = [
    { label: `Current (${history.value?.branch ?? 'branch head'})`, value: CURRENT, icon: 'i-lucide-git-branch' },
    ...versions.value.map((v) => ({ label: versionLabel(v), value: v.sha, icon: 'i-lucide-history' })),
  ]
  // A viewed commit that is not in the list still needs an item to show as selected
  if (at.value && !viewedVersion.value) {
    const c = viewedCheckpoint.value
    items.splice(1, 0, { label: c ? checkpointLabel(c) : `Commit ${at.value.slice(0, 7)}`, value: at.value, icon: 'i-lucide-history' })
  }
  return items
})

const viewedTitle = computed(() => {
  const v = viewedVersion.value
  if (v) return groupBy.value === 'sessions' ? `After ${versionLabel(v)}` : `As of ${versionLabel(v)}`
  const c = viewedCheckpoint.value
  return c ? `As of ${checkpointLabel(c)}` : `As of commit ${at.value?.slice(0, 7)}`
})

/** View the file at a version, highlighting the checkpoint or session it is the version of */
async function viewAt(sha: string | null, focus?: FileSession) {
  const next = sha === CURRENT ? null : sha
  if (next === at.value && !focus) return
  const row = focus ?? (next ? versions.value.find((v) => v.sha === next)?.rows[0] : undefined)
  at.value = next
  writeQuery()
  await loadHistory()
  if (row) selectedKey.value = keyOf(row)
}

const aiShare = computed(() => {
  const h = history.value
  if (!h || !h.totalLines) return null
  return Math.round((h.checkpointLines / h.totalLines) * 100)
})

// ---- URL <-> state ---------------------------------------------------------
function readQuery() {
  const q = route.query
  const qRepo = q.repoId ? Number(q.repoId) : undefined
  if (qRepo != null && !Number.isNaN(qRepo)) {
    repoId.value = qRepo
    setLastRepo(qRepo)
  }
  branch.value = (q.branch as string) || branch.value
  path.value = (q.path as string) || null
  at.value = (q.at as string) || null
}

function writeQuery() {
  const query = {
    ...(repoId.value != null ? { repoId: String(repoId.value) } : {}),
    ...(branch.value ? { branch: branch.value } : {}),
    ...(path.value ? { path: path.value } : {}),
    ...(path.value && at.value ? { at: at.value } : {}),
  }
  if (JSON.stringify(query) !== JSON.stringify(route.query)) router.replace({ query })
}

// ---- loading ---------------------------------------------------------------
/// A slow response for a previously selected repo/branch must not overwrite the current one
let filesSeq = 0
async function loadFiles() {
  if (repoId.value == null) return
  const seq = ++filesSeq
  loadingFiles.value = true
  error.value = null
  try {
    const list = await fileHistoryApi.listFiles(repoId.value, branch.value)
    if (seq !== filesSeq) return
    fileList.value = list
    branch.value = list.branch ?? undefined
    // A link to a path the file was moved from (e.g. from an older session): open its current path
    const movedTo = path.value ? list.moved?.[path.value] : undefined
    if (movedTo) {
      path.value = movedTo
      writeQuery()
    }
  } catch (e: any) {
    if (seq !== filesSeq) return
    error.value = e?.data?.message || e?.message || 'Failed to load files'
    fileList.value = null
  } finally {
    if (seq === filesSeq) loadingFiles.value = false
  }
}

let historySeq = 0
async function loadHistory() {
  selectedKey.value = null
  // Opened on a path the file was moved from: use its current path
  const movedTo = path.value ? fileList.value?.moved?.[path.value] : undefined
  if (movedTo) {
    path.value = movedTo
    writeQuery()
  }
  const seq = ++historySeq
  if (repoId.value == null || !path.value) {
    history.value = null
    loadingHistory.value = false
    return
  }
  loadingHistory.value = true
  error.value = null
  try {
    const h = await fileHistoryApi.getHistory(repoId.value, path.value, branch.value, at.value)
    if (seq === historySeq) history.value = h
  } catch (e: any) {
    if (seq === historySeq) {
      error.value = e?.data?.message || e?.message || 'Failed to load file history'
      history.value = null
    }
  } finally {
    if (seq === historySeq) loadingHistory.value = false
  }
}

function onRepoChange(id: number) {
  if (id === repoId.value) return
  repoId.value = id
  setLastRepo(id)
  branch.value = undefined
  path.value = null
  at.value = null
  history.value = null
  writeQuery()
  loadFiles()
}

async function onBranchChange(b: string) {
  if (b === branch.value) return
  branch.value = b
  at.value = null
  writeQuery()
  await loadFiles()
  await loadHistory()
}

function onSelectFile(p: string) {
  if (p === path.value) return
  path.value = p
  at.value = null
  writeQuery()
  loadHistory()
}

/**
 * Open a row in the side panel: when showing sessions, the whole session and its commits; else the checkpoint,
 * on this file's diff or on the conversation
 */
function openRow(row: FileSession, view: 'diff' | 'conversation' = 'diff') {
  if (groupBy.value === 'sessions' && row.session?.sessionId && repoId.value != null) {
    showSessions(repoId.value, [row.session.sessionId])
    return
  }
  detailCheckpoint.value = row.checkpoint
  detailSessionId.value = row.session?.id ?? null
  detailFocusFile.value = view === 'diff' ? path.value : null
  detailOpen.value = true
}

// Links from elsewhere (e.g. the checkpoint panel) change the query while this page is open
watch(() => route.query, async () => {
  const prevRepo = repoId.value
  const prevBranch = branch.value
  const prevPath = path.value
  const prevAt = at.value
  readQuery()
  if (repoId.value !== prevRepo || branch.value !== prevBranch) {
    await loadFiles()
    await loadHistory()
  } else if (path.value !== prevPath || at.value !== prevAt) {
    await loadHistory()
  }
})

// New checkpoints from the automatic sync: reload the file list and the open file
onCheckpointsSynced(async () => {
  const keep = selectedKey.value
  await loadFiles()
  await loadHistory()
  selectedKey.value = keep
})

onMounted(async () => {
  readQuery()
  repos.value = await fileHistoryApi.listRepos()
  // No repository in the URL: the one last used elsewhere, else the first
  if (repoId.value == null && repos.value.length) {
    const last = repos.value.find((r) => r.id === lastRepoId.value)
    repoId.value = (last ?? repos.value[0]!).id
  }
  writeQuery()
  await loadFiles()
  await loadHistory()
})
</script>

<template>
  <UDashboardPanel id="files">
    <template #header>
      <UDashboardNavbar title="Files">
        <template #leading>
          <UDashboardSidebarCollapse />
        </template>
      </UDashboardNavbar>
    </template>
    <template #body>
      <div class="flex flex-col gap-4 mt-2 min-h-0 h-full">
        <!-- Filters: one row -->
        <div class="flex flex-wrap items-center gap-3">
          <USelect
            :model-value="repoId"
            :items="repoItems"
            placeholder="Repository"
            class="w-52"
            :loading="!repos.length"
            @update:model-value="onRepoChange($event as number)"
          />
          <USelect
            :model-value="branch"
            :items="branchItems"
            placeholder="Branch"
            class="w-40"
            :disabled="!branchItems.length"
            @update:model-value="onBranchChange($event as string)"
          />
          <GroupByToggle />
        </div>

        <UAlert v-if="error" color="error" variant="subtle" icon="i-lucide-circle-alert" :title="error" />

        <div class="grid gap-5 lg:grid-cols-[17rem_minmax(0,1fr)] min-h-0 flex-1">
          <FileTreePanel
            :files="fileList?.files ?? []"
            :selected-path="path"
            :loading="loadingFiles"
            class="lg:sticky lg:top-0 max-h-[70vh] lg:max-h-[calc(100vh-11rem)]"
            @select="onSelectFile"
          />

          <div class="min-w-0 space-y-4">
            <div v-if="!path" class="text-sm text-muted py-16 text-center">
              Pick a file in the tree to see which AI sessions touched it and where each line comes from.
              <div class="mt-1 text-xs">Files marked with <UIcon name="i-lucide-sparkles" class="w-3 h-3 align-middle" /> were touched by AI sessions.</div>
            </div>

            <div v-else-if="loadingHistory && !history" class="flex justify-center py-12">
              <UIcon name="i-lucide-loader-2" class="w-8 h-8 animate-spin text-primary" />
            </div>

            <template v-else-if="history">
              <!-- Headline -->
              <div class="flex flex-wrap items-baseline gap-x-6 gap-y-1">
                <h2 class="font-mono text-base font-semibold text-highlighted break-all">{{ history.path }}</h2>
                <p v-if="aiShare != null" class="text-sm text-muted">
                  <span class="text-highlighted font-semibold">{{ history.checkpointLines }}</span>
                  of {{ history.totalLines }} lines ({{ aiShare }}%)
                  {{ at ? 'at this version' : '' }} were last changed in a commit linked to an AI checkpoint
                </p>
                <UIcon v-if="loadingHistory" name="i-lucide-loader-2" class="w-4 h-4 animate-spin text-primary" />
              </div>

              <section class="space-y-2">
                <h3 class="text-sm font-semibold text-highlighted">
                  {{ groupBy === 'sessions' ? 'Sessions' : 'Checkpoints' }} that touched this file
                  <span class="text-muted font-normal">({{ rows.length }})</span>
                </h3>
                <FileSessionList
                  :rows="rows"
                  :viewed-sha="at ? (viewedVersion?.sha ?? viewedCheckpoint?.commitSha ?? history.headSha) : null"
                  :viewed-time="viewedVersion?.time ?? viewedCheckpoint?.commitTime ?? null"
                  :key-of="keyOf"
                  :slot-by-key="slotByKey"
                  :label-by-key="labelByKey"
                  :selected-key="selectedKey"
                  @select="selectedKey = $event"
                  @open="openRow"
                  @view-at="(row) => viewAt(row.checkpoint.commitSha, row)"
                />
                <p class="text-xs text-muted">
                  <template v-if="groupBy === 'sessions'">
                    Click a session, or any line it wrote below, to highlight its lines. The clock button shows the file as it was
                    after the session; the panel button opens the session and its commits.
                  </template>
                  <template v-else>
                    Click a checkpoint, or any line it wrote below, to highlight its lines. The clock button shows the file as it
                    was at that checkpoint; the panel button opens its transcript and diff for this file.
                  </template>
                  Attribution is per commit: a line belongs to a session when the commit that last changed it carries
                  that session's checkpoint, even if it was edited by hand before committing. When that commit carries
                  several checkpoints (squashed commits, a squash merge), the line goes to the latest session that touched
                  the file, and its card names the others.
                </p>
              </section>

              <section class="space-y-2">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <h3 class="text-sm font-semibold text-highlighted">Line by line</h3>
                  <div class="flex items-center gap-2">
                    <span class="text-xs text-muted">Version</span>
                    <USelect
                      :model-value="at ? (viewedVersion?.sha ?? at) : CURRENT"
                      :items="versionItems"
                      class="w-80 max-w-[70vw]"
                      size="sm"
                      :disabled="versions.length === 0"
                      :loading="loadingHistory"
                      @update:model-value="viewAt($event as string)"
                    />
                  </div>
                </div>

                <UAlert
                  v-if="at"
                  color="info"
                  variant="subtle"
                  icon="i-lucide-history"
                  :title="viewedTitle"
                  :description="`The file as it was at commit ${(history.headSha ?? at).slice(0, 7)}${history.versionPath && history.versionPath !== history.path ? `, when it was ${history.versionPath}` : ''}, with each line attributed as it was then. Lines changed or removed since are included.`"
                  :actions="[{ label: 'Back to current', icon: 'i-lucide-undo-2', color: 'neutral', variant: 'outline', onClick: () => viewAt(CURRENT) }]"
                />

                <div v-if="!history.existsAtHead" class="text-sm text-muted py-6">
                  <template v-if="at">This file did not exist under this path at that commit.</template>
                  <template v-else>This file no longer exists on <span class="font-mono">{{ history.branch }}</span>.</template>
                </div>
                <div v-else-if="history.binary" class="text-sm text-muted py-6">Binary file: no line view.</div>
                <template v-else>
                  <FileBlameView
                    :lines="history.lines"
                    :line-key="lineKey"
                    :slot-by-key="slotByKey"
                    :label-by-key="labelByKey"
                    :row-by-key="rowByKey"
                    :row-of-line="rowOfLine"
                    :selected-key="selectedKey"
                    :open-label="groupBy === 'sessions' ? 'Open session' : 'Open conversation'"
                    @select="selectedKey = $event"
                    @open="openRow($event, 'conversation')"
                  />
                  <p v-if="history.truncated" class="text-xs text-muted">
                    Showing the first {{ history.lines.length }} lines of a longer file.
                  </p>
                </template>
              </section>
            </template>
          </div>
        </div>
      </div>

      <CheckpointDetailSlideover
        v-model:open="detailOpen"
        :checkpoint="detailCheckpoint"
        :focus-session-id="detailSessionId"
        :focus-file="detailFocusFile"
      />
      <SessionDetailSlideover v-model:open="sessionOpen" :sessions="detailSessions" :focus-file="path" />
    </template>
  </UDashboardPanel>
</template>

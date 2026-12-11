<script setup lang="ts">
import CheckpointDetailSlideover from '~/features/checkpoint/components/CheckpointDetailSlideover.vue'
import SessionDetailSlideover from '~/features/checkpoint/components/SessionDetailSlideover.vue'
import CommitGraph from '~/features/commit-graph/components/CommitGraph.vue'
import { commitGraphApi } from '~/features/commit-graph/api/commit-graph.api'
import { fileHistoryApi } from '~/features/file-history/api/file-history.api'
import type { CheckpointDTO } from '~/features/checkpoint/types/checkpoint.types'
import type { CommitGraph as CommitGraphData, GraphCommit } from '~/features/commit-graph/types/commit-graph.types'
import type { RepoDTO } from '~/features/repository/types/repoDTO'

definePageMeta({
  layout: 'admin',
  middleware: 'auth',
})

const PAGE = 300

const route = useRoute()
const router = useRouter()
const { lastRepoId, setLastRepo } = useLastRepo()

const repos = ref<RepoDTO[]>([])
const repoId = ref<number | undefined>()
/** Branches to show; empty = all */
const branches = ref<string[]>([])
const limit = ref(PAGE)
const dimPlain = ref(false)

/** Leave out the GitHub Pages branch (built site, unrelated history). Remembered per browser. */
const HIDE_PAGES_KEY = 'entire-dashboard:tree-hide-pages'
const hidePages = ref(true)
function setHidePages(value: boolean) {
  hidePages.value = value
  try {
    localStorage.setItem(HIDE_PAGES_KEY, value ? '1' : '0')
  } catch {
    // Remembered for this tab only
  }
  load()
}

const graph = ref<CommitGraphData | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)

const { groupBy } = useGroupBy()
const { open: sessionOpen, sessions: detailSessions, show: showSessions } = useSessionDetail()

const detailOpen = ref(false)
const detailCheckpoint = ref<CheckpointDTO | null>(null)
const detailCommit = ref<GraphCommit | null>(null)

const repoItems = computed(() => repos.value.map((r) => ({ label: r.name, value: r.id })))
const branchItems = computed(() =>
  (graph.value?.branches ?? []).filter((b) => !(hidePages.value && b === graph.value?.pagesBranch))
)

const stats = computed(() => {
  const commits = graph.value?.commits ?? []
  const withCp = commits.filter((c) => c.checkpoints.length).length
  const cps = commits.reduce((n, c) => n + c.checkpoints.length, 0)
  const sessions = new Set(commits.flatMap((c) => c.sessionIds)).size
  return { commits: commits.length, withCp, cps, sessions, share: commits.length ? Math.round((withCp / commits.length) * 100) : 0 }
})

// ---- URL <-> state ---------------------------------------------------------
function readQuery() {
  const q = route.query
  const qRepo = q.repoId ? Number(q.repoId) : undefined
  if (qRepo != null && !Number.isNaN(qRepo)) {
    repoId.value = qRepo
    setLastRepo(qRepo)
  }
  const qb = q.branches
  branches.value = qb == null ? [] : (Array.isArray(qb) ? qb : [qb]).filter((b): b is string => !!b)
}

function writeQuery() {
  const query = {
    ...(repoId.value != null ? { repoId: String(repoId.value) } : {}),
    ...(branches.value.length ? { branches: branches.value } : {}),
  }
  if (JSON.stringify(query) !== JSON.stringify(route.query)) router.replace({ query })
}

// ---- loading ---------------------------------------------------------------
let seq = 0
async function load() {
  if (repoId.value == null) return
  const mine = ++seq
  loading.value = true
  error.value = null
  try {
    const g = await commitGraphApi.getGraph(repoId.value, branches.value, limit.value, hidePages.value)
    if (mine === seq) graph.value = g
  } catch (e: any) {
    if (mine !== seq) return
    error.value = e?.data?.message || e?.message || 'Failed to load the commit history'
    graph.value = null
  } finally {
    if (mine === seq) loading.value = false
  }
}

function onRepoChange(id: number) {
  if (id === repoId.value) return
  repoId.value = id
  setLastRepo(id)
  branches.value = []
  limit.value = PAGE
  graph.value = null
  writeQuery()
  load()
}

function onBranchesChange(value: string[]) {
  branches.value = value
  limit.value = PAGE
  writeQuery()
  load()
}

function loadMore() {
  limit.value += PAGE
  load()
}

/** Open a commit's sessions or checkpoints: the first one, with all of them listed when there are several */
function openCommit(commit: GraphCommit) {
  detailCommit.value = commit
  if (groupBy.value === 'sessions' && commit.sessionIds.length && repoId.value != null) {
    showSessions(repoId.value, commit.sessionIds)
    return
  }
  detailCheckpoint.value = commit.checkpoints[0] ?? null
  detailOpen.value = true
}

onCheckpointsSynced(load)

onMounted(async () => {
  try {
    hidePages.value = localStorage.getItem(HIDE_PAGES_KEY) !== '0'
  } catch {
    // Default: hidden
  }
  readQuery()
  repos.value = await fileHistoryApi.listRepos()
  if (repoId.value == null && repos.value.length) {
    const last = repos.value.find((r) => r.id === lastRepoId.value)
    repoId.value = (last ?? repos.value[0]!).id
  }
  writeQuery()
  await load()
})
</script>

<template>
  <UDashboardPanel id="tree">
    <template #header>
      <UDashboardNavbar title="Tree">
        <template #leading>
          <UDashboardSidebarCollapse />
        </template>
      </UDashboardNavbar>
    </template>
    <template #body>
      <div class="flex flex-col gap-4 mt-2">
        <div class="flex flex-wrap items-center gap-3">
          <USelect
            :model-value="repoId"
            :items="repoItems"
            placeholder="Repository"
            class="w-52"
            :loading="!repos.length"
            @update:model-value="onRepoChange($event as number)"
          />
          <USelectMenu
            :model-value="branches"
            :items="branchItems"
            multiple
            placeholder="All branches"
            icon="i-lucide-git-branch"
            class="w-64"
            :disabled="!branchItems.length"
            @update:model-value="onBranchesChange($event as string[])"
          />
          <GroupByToggle />
          <USwitch v-model="dimPlain" label="Highlight AI commits" />
          <USwitch
            v-if="graph?.pagesBranch"
            :model-value="hidePages"
            :label="`Hide ${graph.pagesBranch} (GitHub Pages)`"
            @update:model-value="setHidePages($event)"
          />
          <UIcon v-if="loading" name="i-lucide-loader-2" class="w-4 h-4 animate-spin text-primary" />

          <p v-if="graph && stats.commits" class="ml-auto text-sm text-muted">
            <span class="text-highlighted font-semibold">{{ stats.withCp }}</span>
            of {{ stats.commits }} commits ({{ stats.share }}%)
            <template v-if="groupBy === 'sessions'">come from {{ stats.sessions }} AI session{{ stats.sessions === 1 ? '' : 's' }}</template>
            <template v-else>carry an AI checkpoint</template>
          </p>
        </div>

        <UAlert v-if="error" color="error" variant="subtle" icon="i-lucide-circle-alert" :title="error" />

        <div v-if="loading && !graph" class="flex justify-center py-12">
          <UIcon name="i-lucide-loader-2" class="w-8 h-8 animate-spin text-primary" />
        </div>

        <div v-else-if="graph && !graph.commits.length" class="text-sm text-muted py-16 text-center">
          No commits found. The repository may not have been synced yet.
        </div>

        <template v-else-if="graph">
          <div class="rounded-lg border border-default overflow-hidden">
            <CommitGraph
              :commits="graph.commits"
              :default-branch="graph.defaultBranch"
              :dim-plain="dimPlain"
              :group-by="groupBy"
              @open="openCommit"
            />
          </div>
          <div class="flex items-center justify-between gap-3 text-xs text-muted">
            <span>
              <template v-if="groupBy === 'sessions'">
                Nodes with an agent symbol are commits made in an AI session: click the row to open the session, hover it to mark the session's other commits.
              </template>
              <template v-else>
                Nodes with an agent symbol are commits linked to an AI checkpoint: click the row to open its checkpoints and sessions, hover it to mark the checkpoint's other commits.
              </template>
              Hover a row for the full message.
            </span>
            <UButton
              v-if="graph.truncated"
              label="Load older commits"
              icon="i-lucide-chevrons-down"
              color="neutral"
              variant="outline"
              size="sm"
              :loading="loading"
              @click="loadMore"
            />
          </div>
        </template>
      </div>

      <CheckpointDetailSlideover
        v-model:open="detailOpen"
        :checkpoint="detailCheckpoint"
        :commit-checkpoints="detailCommit?.checkpoints"
        :commit-shares="detailCommit?.checkpointShares"
        :commit-sha="detailCommit?.sha"
      />
      <SessionDetailSlideover v-model:open="sessionOpen" :sessions="detailSessions" :commit-sha="detailCommit?.sha" />
    </template>
  </UDashboardPanel>
</template>

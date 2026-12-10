/**
 * Composable for checkpoint search with pagination and filter dropdowns
 *
 * Query conditions are synced to URL so they persist across page refresh.
 */
import { checkpointApi } from '../api/checkpoint.api'
import type { CheckpointDTO, CheckpointFilterParams, RepoOption } from '../types/checkpoint.types'
import type { PagerPayload } from '~/shared/types/api'
import { getDaysAgo } from '~/shared/utils/date'
import { formatDate } from '~/shared/utils/date'

/** Separator for array values in URL (pipe to avoid conflicts with commas in names) */
const ARRAY_SEP = '|'

function getStartOfDay(date: Date): number {
  const d = new Date(date)
  d.setHours(0, 0, 0, 0)
  return d.getTime()
}

function getEndOfDay(date: Date): number {
  const d = new Date(date)
  d.setHours(23, 59, 59, 999)
  return d.getTime()
}

const DEFAULT_DAYS = 7

function parseRepoIdsFromQuery(val: string | string[] | undefined): number[] {
  if (!val) return []
  const str = Array.isArray(val) ? val[0] : val
  if (!str) return []
  return str.split(',').map((s) => Number(s.trim())).filter((n) => !Number.isNaN(n))
}

/** Pipe-separated names (authors, branches) from the URL */
function parseNamesFromQuery(val: string | null | (string | null)[] | undefined): string[] {
  if (!val) return []
  const str = Array.isArray(val) ? val[0] : val
  if (!str) return []
  return str.split(ARRAY_SEP).map((s) => s.trim()).filter(Boolean)
}

/** @param search what the page lists for the filters: checkpoints, or the sessions they belong to */
export function useCheckpointSearch<T = CheckpointDTO>(
  search: (params: CheckpointFilterParams, pager: { page: number; size: number }) => Promise<PagerPayload<T>>
) {
  const route = useRoute()
  const router = useRouter()

  const today = new Date()
  const defaultEnd = today
  /** Date of the oldest checkpoint: the default start, so the page opens on the full history */
  const firstCheckpointDate = ref<string | null>(null)
  const fallbackStart = () => firstCheckpointDate.value ?? formatDate(getDaysAgo(DEFAULT_DAYS))

  // Initialize from URL, else (until the first checkpoint date is known) the fallback
  const startFromUrl = route.query.startDateStr as string | undefined
  const startDateStr = ref(startFromUrl || fallbackStart())
  /** Watchers stay idle until the initial start date is settled, to avoid a throw-away first search */
  let ready = false
  const endDateStr = ref(
    (route.query.endDateStr as string) || formatDate(defaultEnd)
  )
  // Without repositories in the URL, default to the last repository used (Repositories / Files
  // pages), unless the filter was cleared on purpose last time
  const { lastRepoId, setLastRepo, checkpointsAllRepos, setCheckpointsAllRepos } = useLastRepo()
  const repoIds = ref<number[]>(
    route.query.repoIds !== undefined
      ? parseRepoIdsFromQuery(route.query.repoIds)
      : !checkpointsAllRepos.value && lastRepoId.value != null ? [lastRepoId.value] : []
  )
  // A single repository becomes the default elsewhere too; clearing the filter is remembered
  watch(repoIds, (ids, prev) => {
    if (ids.length === 1) setLastRepo(ids[0])
    else if (ids.length === 0 && prev !== undefined) setCheckpointsAllRepos(true)
  }, { immediate: true })
  const commitAuthorNames = ref<string[]>(parseNamesFromQuery(route.query.commitAuthorNames))
  const branches = ref<string[]>(parseNamesFromQuery(route.query.branches))
  const commitMessage = ref((route.query.commitMessage as string) || '')

  const pager = reactive({
    page: (() => {
      const p = route.query.page
      const n = p ? Number(p) : 1
      return Number.isNaN(n) || n < 1 ? 1 : n
    })(),
    size: (() => {
      const s = route.query.size
      const n = s ? Number(s) : 20
      return Number.isNaN(n) ? 20 : n
    })(),
  })

  const listData = shallowRef<T[]>([])
  const listPager = shallowRef<PagerPayload<T> | null>(null)
  const isLoading = ref(false)
  const repoOptions = ref<RepoOption[]>([])
  const commitAuthorOptions = ref<string[]>([])
  const branchOptions = ref<string[]>([])
  const loadingRepos = ref(false)
  const loadingAuthors = ref(false)
  const loadingBranches = ref(false)

  const startTime = computed(() => {
    const [y, m, day] = startDateStr.value.split('-').map(Number)
    const d = new Date(y!, (m ?? 1) - 1, day ?? 1)
    d.setHours(0, 0, 0, 0)
    return d.getTime()
  })
  const endTime = computed(() => {
    const [y, m, day] = endDateStr.value.split('-').map(Number)
    const d = new Date(y!, (m ?? 1) - 1, day ?? 1)
    d.setHours(23, 59, 59, 999)
    return d.getTime()
  })

  /** All active filters; each dropdown endpoint ignores its own one on the server */
  const filterParams = computed(() => ({
    startTime: startTime.value,
    endTime: endTime.value,
    commitMessage: commitMessage.value || undefined,
    repoIds: repoIds.value.length ? repoIds.value : undefined,
    commitAuthorNames: commitAuthorNames.value.length ? commitAuthorNames.value : undefined,
    branches: branches.value.length ? branches.value : undefined,
  }))

  async function fetchRepos() {
    loadingRepos.value = true
    try {
      repoOptions.value = await checkpointApi.getRepos(filterParams.value)
    } finally {
      loadingRepos.value = false
    }
  }

  async function fetchCommitAuthors() {
    loadingAuthors.value = true
    try {
      commitAuthorOptions.value = await checkpointApi.getCommitAuthors(filterParams.value)
    } finally {
      loadingAuthors.value = false
    }
  }

  async function fetchBranches() {
    loadingBranches.value = true
    try {
      branchOptions.value = await checkpointApi.getBranches(filterParams.value)
    } finally {
      loadingBranches.value = false
    }
  }

  async function fetchList() {
    isLoading.value = true
    try {
      const res = await search(filterParams.value, { page: pager.page, size: pager.size })
      listData.value = res.data || []
      listPager.value = res
    } catch {
      listData.value = []
      listPager.value = null
    } finally {
      isLoading.value = false
    }
  }

  async function refresh() {
    await Promise.all([fetchRepos(), fetchCommitAuthors(), fetchBranches(), fetchList()])
  }

  async function onPageChange(page: number) {
    pager.page = page
    await fetchList()
  }

  /** Sync current search conditions and pager to URL query params (client-only) */
  async function syncToUrl() {
    if (!import.meta.client) return
    const query: Record<string, string> = {
      startDateStr: startDateStr.value,
      endDateStr: endDateStr.value,
      page: String(pager.page),
      size: String(pager.size),
    }
    if (commitMessage.value) {
      query.commitMessage = commitMessage.value
    }
    if (repoIds.value.length) {
      query.repoIds = repoIds.value.join(',')
    }
    if (commitAuthorNames.value.length) {
      query.commitAuthorNames = commitAuthorNames.value.join(ARRAY_SEP)
    }
    if (branches.value.length) {
      query.branches = branches.value.join(ARRAY_SEP)
    }
    await router.replace({ query })
  }

  watch(
    [startDateStr, endDateStr],
    () => {
      if (!ready) return
      refresh()
      syncToUrl()
    }
  )

  watch(
    [repoIds, commitAuthorNames, branches, commitMessage],
    () => {
      if (!ready) return
      pager.page = 1
      refresh()
      syncToUrl()
    },
    { deep: true }
  )

  watch(
    () => pager.size,
    () => {
      if (!ready) return
      pager.page = 1
      fetchList()
      syncToUrl()
    }
  )

  watch(
    () => pager.page,
    () => {
      if (!ready) return
      syncToUrl()
    }
  )

  /** Default the start date to the oldest checkpoint (unless the URL sets one), then run the first search */
  async function init() {
    try {
      const bounds = await checkpointApi.getTimeBounds()
      if (bounds?.firstCommitTime != null) firstCheckpointDate.value = formatDate(new Date(bounds.firstCommitTime))
    } catch {
      // Keep the fallback range
    }
    if (!startFromUrl) startDateStr.value = fallbackStart()
    // Let the date watcher see (and skip) the change before enabling it
    await nextTick()
    ready = true
    refresh()
    syncToUrl()
  }
  if (import.meta.client) init()
  // New checkpoints from the automatic sync
  onCheckpointsSynced(() => {
    if (ready) refresh()
  })

  function resetFilters() {
    startDateStr.value = fallbackStart()
    endDateStr.value = formatDate(new Date())
    repoIds.value = []
    commitAuthorNames.value = []
    branches.value = []
    commitMessage.value = ''
    pager.page = 1
    // refresh and syncToUrl are triggered by watchers
  }

  const pageSizeOptions = [
    { label: '10 items/page', value: 10 },
    { label: '20 items/page', value: 20 },
    { label: '50 items/page', value: 50 },
    { label: '100 items/page', value: 100 },
  ]

  return {
    startDateStr,
    endDateStr,
    repoIds,
    commitAuthorNames,
    branches,
    commitMessage,
    pager,
    pageSizeOptions,
    listData,
    listPager,
    isLoading,
    repoOptions,
    commitAuthorOptions,
    branchOptions,
    loadingRepos,
    loadingAuthors,
    loadingBranches,
    refresh,
    onPageChange,
    resetFilters,
  }
}

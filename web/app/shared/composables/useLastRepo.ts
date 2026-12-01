/**
 * The repository the user last worked with (clicked on the Repositories page, picked on the Files
 * page or filtered alone on the Checkpoints page). The Files and Checkpoints pages default to it.
 * Clearing the Checkpoints repository filter is remembered too, so that page then keeps showing all
 * repositories until a repository is picked again.
 * Kept in localStorage per browser; reads and writes never throw (private mode, blocked storage).
 */
const REPO_KEY = 'entire-dashboard:last-repo-id'
const ALL_KEY = 'entire-dashboard:checkpoints-all-repos'

function load(key: string): string | null {
  try {
    return localStorage.getItem(key)
  } catch {
    return null
  }
}

function store(key: string, value: string | null) {
  try {
    if (value == null) localStorage.removeItem(key)
    else localStorage.setItem(key, value)
  } catch {
    // Remembered for this tab only
  }
}

export function useLastRepo() {
  const lastRepoId = useState<number | null>('last-repo-id', () => {
    const v = Number(load(REPO_KEY))
    return Number.isInteger(v) && v > 0 ? v : null
  })
  /** The Checkpoints repository filter was cleared on purpose: don't apply lastRepoId there */
  const checkpointsAllRepos = useState<boolean>('checkpoints-all-repos', () => load(ALL_KEY) === '1')

  function setLastRepo(id: number | null | undefined) {
    if (id == null || Number.isNaN(id)) return
    lastRepoId.value = id
    store(REPO_KEY, String(id))
    setCheckpointsAllRepos(false)
  }

  function setCheckpointsAllRepos(all: boolean) {
    checkpointsAllRepos.value = all
    store(ALL_KEY, all ? '1' : null)
  }

  return { lastRepoId, setLastRepo, checkpointsAllRepos, setCheckpointsAllRepos }
}

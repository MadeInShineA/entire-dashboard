/**
 * The repository the user last worked with (clicked on the Repositories page, picked on the Files
 * page or filtered alone on the Checkpoints page). Pages that need a single repository default to it.
 * Kept in localStorage per browser; reads and writes never throw (private mode, blocked storage).
 */
const STORAGE_KEY = 'entire-dashboard:last-repo-id'

function read(): number | null {
  try {
    const v = Number(localStorage.getItem(STORAGE_KEY))
    return Number.isInteger(v) && v > 0 ? v : null
  } catch {
    return null
  }
}

export function useLastRepo() {
  const lastRepoId = useState<number | null>('last-repo-id', read)

  function setLastRepo(id: number | null | undefined) {
    if (id == null || Number.isNaN(id)) return
    lastRepoId.value = id
    try {
      localStorage.setItem(STORAGE_KEY, String(id))
    } catch {
      // Remembered for this tab only
    }
  }

  return { lastRepoId, setLastRepo }
}

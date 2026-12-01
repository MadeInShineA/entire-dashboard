/**
 * Automatic checkpoint sync: the admin layout runs it when the dashboard loads and when the tab
 * comes back after a while. The server only syncs repositories that were not synced in the last
 * 2 minutes, so this is cheap to call. Pages call onCheckpointsSynced to reload their data when a
 * sync brought new data in.
 */
import { checkpointApi } from '~/features/checkpoint/api/checkpoint.api'
import type { AutoSyncResult } from '~/features/checkpoint/api/checkpoint.api'

/** Re-run when the tab becomes visible again this long after the last run */
const RERUN_AFTER_MS = 5 * 60 * 1000

export function useAutoSync() {
  const syncing = useState<boolean>('auto-sync-running', () => false)
  const lastRunAt = useState<number | null>('auto-sync-last-run', () => null)
  const lastResult = useState<AutoSyncResult | null>('auto-sync-result', () => null)
  const error = useState<string | null>('auto-sync-error', () => null)
  /** Incremented after each run that synced at least one repository */
  const syncVersion = useState<number>('auto-sync-version', () => 0)

  async function run() {
    if (syncing.value) return
    syncing.value = true
    error.value = null
    try {
      const result = await checkpointApi.syncAuto()
      lastResult.value = result
      if (result.synced.length) syncVersion.value++
    } catch (e: any) {
      error.value = e?.data?.message || e?.message || 'Automatic sync failed'
    } finally {
      lastRunAt.value = Date.now()
      syncing.value = false
    }
  }

  /** Run unless it ran recently (tab refocus) */
  function runIfStale() {
    if (lastRunAt.value == null || Date.now() - lastRunAt.value > RERUN_AFTER_MS) run()
  }

  return { syncing, lastRunAt, lastResult, error, syncVersion, run, runIfStale }
}

/** Call `reload` whenever an automatic sync brought new data in (from a component's setup) */
export function onCheckpointsSynced(reload: () => unknown) {
  const { syncVersion } = useAutoSync()
  watch(syncVersion, () => {
    reload()
  })
}

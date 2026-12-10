import { sessionApi } from '../api/session.api'
import type { SessionDetail } from '../types/session.types'

/** State of a SessionDetailSlideover opened from agent session ids */
export function useSessionDetail() {
  const open = ref(false)
  const sessions = shallowRef<SessionDetail[]>([])
  const loading = ref(false)
  const message = useMessage()
  /** A slow response for a previous click must not replace the current one */
  let seq = 0

  async function show(repoId: number, sessionIds: string[]) {
    const mine = ++seq
    loading.value = true
    try {
      const loaded = await Promise.all(sessionIds.map((id) => sessionApi.getSummary(repoId, id)))
      if (mine !== seq) return
      sessions.value = loaded
      open.value = true
    } catch (e: any) {
      if (mine === seq) message.error({ title: 'Could not open the session', description: e?.data?.message || e?.message })
    } finally {
      if (mine === seq) loading.value = false
    }
  }

  return { open, sessions, loading, show }
}

/**
 * Commit graph module - API client
 */
import { $adminApi } from '~/api/admin-api-client'
import type { CommitGraph } from '../types/commit-graph.types'

export const commitGraphApi = {
  /** History of the given branches (all local branches when none), at most `limit` commits; `hidePages` leaves out the GitHub Pages branch */
  getGraph(repoId: number, branches: string[], limit: number, hidePages: boolean): Promise<CommitGraph> {
    const sp = new URLSearchParams()
    sp.set('repoId', String(repoId))
    sp.set('limit', String(limit))
    sp.set('hidePages', String(hidePages))
    branches.forEach((b) => sp.append('branches', b))
    return $adminApi<CommitGraph>(`/graph?${sp.toString()}`, { method: 'GET' })
  },
}

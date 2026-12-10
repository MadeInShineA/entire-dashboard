/**
 * Session module - API client
 */
import { $adminApi } from '~/api/admin-api-client'
import type { ParsedTranscript } from '../utils/transcript-parser'
import type { SessionDetail, SessionDTO, SessionSummary } from '../types/session.types'
import type { CheckpointFilterParams } from '../types/checkpoint.types'
import type { PagerPayload } from '~/shared/types/api'
import { buildSearchParams } from './checkpoint.api'

export const sessionApi = {
  /** Agent sessions with a checkpoint matching the filters, with all their checkpoints and commits (1-based page) */
  search(params: CheckpointFilterParams, pager: { page: number; size: number }): Promise<PagerPayload<SessionSummary>> {
    const sp = buildSearchParams(params)
    sp.set('page', String(pager.page))
    sp.set('size', String(pager.size))
    return $adminApi<PagerPayload<SessionSummary>>(`/session/search?${sp.toString()}`, { method: 'GET' })
  },

  /** One agent session (SessionSummary.sessionId) of a repository */
  getSummary(repoId: number, sessionId: string): Promise<SessionDetail> {
    const sp = new URLSearchParams({ repoId: String(repoId), sessionId })
    return $adminApi<SessionDetail>(`/session/summary?${sp.toString()}`, { method: 'GET' })
  },

  /** List sessions by checkpoint (Checkpoint.id) */
  list(checkpointId: number): Promise<SessionDTO[]> {
    return $adminApi<SessionDTO[]>(`/session/list?checkpointId=${checkpointId}`, { method: 'GET' })
  },

  /** Get session by ID */
  get(sessionId: number): Promise<SessionDTO> {
    return $adminApi<SessionDTO>(`/session/get?id=${sessionId}`, { method: 'GET' })
  },

  /** Get session content: prompt, context, or transcript (full.jsonl) */
  getContent(sessionId: number, file: 'prompt' | 'context' | 'transcript'): Promise<string> {
    return $adminApi<string>(`/session/content?sessionId=${sessionId}&file=${file}`, {
      method: 'GET',
    })
  },

  /**
   * Backend-normalized transcript (OpenCode JSON, Cursor NDJSON, etc.). Entire stores the whole session so far in
   * every checkpoint: by default only this checkpoint's part is returned, fullSession returns all of it.
   */
  getNormalizedTranscript(sessionId: number, fullSession = false): Promise<ParsedTranscript> {
    return $adminApi<ParsedTranscript>(`/session/transcript/normalized?sessionId=${sessionId}&fullSession=${fullSession}`, {
      method: 'GET',
    })
  },
}

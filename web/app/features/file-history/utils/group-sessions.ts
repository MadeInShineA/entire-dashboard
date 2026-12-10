import type { FileSession } from '../types/file-history.types'

/** The rows a row stands for: those merged into it, else itself */
export const rowsOf = (row: FileSession): FileSession[] => row.merged ?? [row]

/**
 * One row per agent session instead of one per checkpoint. A merged row is the session's latest checkpoint, with the
 * prompt the session's work on the file started with and the lines of all its checkpoints.
 */
export function groupBySession(rows: FileSession[]): FileSession[] {
  const groups = new Map<string, FileSession[]>()
  for (const row of rows) {
    const id = row.session?.sessionId || `checkpoint-${row.checkpoint.id}`
    groups.set(id, [...(groups.get(id) ?? []), row])
  }
  return [...groups.values()].map((group) => {
    const merged = [...group].sort((a, b) =>
      a.checkpoint.commitTime - b.checkpoint.commitTime || a.checkpoint.checkpointId.localeCompare(b.checkpoint.checkpointId)
    )
    const last = merged[merged.length - 1]!
    const prompt = merged.find((r) => r.session?.promptPreview)?.session?.promptPreview
    return {
      ...last,
      session: last.session && { ...last.session, promptPreview: prompt },
      touchedFile: merged.some((r) => r.touchedFile),
      currentLines: merged.reduce((n, r) => n + r.currentLines, 0),
      merged,
    }
  }).sort((a, b) =>
    b.checkpoint.commitTime - a.checkpoint.commitTime || b.checkpoint.checkpointId.localeCompare(a.checkpoint.checkpointId)
  )
}

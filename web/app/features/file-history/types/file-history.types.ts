/**
 * File history module - types (mirror server FileListDTO / FileHistoryDTO)
 */
import type { CheckpointDTO } from '~/features/checkpoint/types/checkpoint.types'
import type { SessionDTO } from '~/features/checkpoint/types/session.types'

export interface FileEntry {
  path: string
  /** Number of agent sessions that touched this path, each counted once */
  sessionCount: number
  /** Number of checkpoints whose sessions touched this path */
  checkpointCount: number
  existsAtHead: boolean
}

export interface FileList {
  branches: string[]
  branch: string | null
  files: FileEntry[]
  /** Paths sessions touched that were moved since: old path -> current path */
  moved?: Record<string, string>
}

export interface FileSession {
  checkpoint: CheckpointDTO
  session: SessionDTO | null
  /** Session's files_touched lists the file */
  touchedFile: boolean
  /** Lines of the current version attributed to this session */
  currentLines: number
  /** Rows of the same agent session merged into this one, oldest first (client side, when showing sessions) */
  merged?: FileSession[]
}

export interface FileLine {
  number: number
  content: string
  commitSha: string | null
  /** Commit of the pull request the line comes from, when commitSha is its squash merge */
  originalCommitSha?: string | null
  authorName: string | null
  commitTime: number
  /** Checkpoint.id (DB) of the commit that last changed the line, null if not an AI checkpoint commit */
  checkpointId: number | null
  /** Session.id (DB) the line is attributed to */
  sessionId: number | null
  /**
   * Other Checkpoint.id (DB) on the same commit that touched the file and may have written the line
   * (squashed or regrouped commits, a squash merge); empty when the commit has one checkpoint
   */
  sharedCheckpointIds?: number[]
}

export interface FileHistory {
  path: string
  branch: string | null
  /** Commit the lines were read at: the branch head, or the `at` commit */
  headSha: string | null
  /** Requested commit (a checkpoint's), null when reading the branch head */
  at: string | null
  /** Path the lines were read from: `path`, or the path the file had at `at` before being moved */
  versionPath?: string | null
  /** Whether the file exists at the branch head (or at the `at` commit) */
  existsAtHead: boolean
  binary: boolean
  truncated: boolean
  totalLines: number
  checkpointLines: number
  sessions: FileSession[]
  lines: FileLine[]
}

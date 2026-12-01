/**
 * Commit graph module - types
 */
import type { CheckpointDTO } from '~/features/checkpoint/types/checkpoint.types'

export interface GraphCommit {
  sha: string
  /** First parent first */
  parents: string[]
  subject: string
  body?: string | null
  authorName?: string | null
  commitTime: number
  /** Shown branches whose head is this commit */
  refs: string[]
  /** AI checkpoints linked to this commit */
  checkpoints: CheckpointDTO[]
  commitUrl?: string | null
}

export interface CommitGraph {
  branches: string[]
  defaultBranch?: string | null
  shownBranches: string[]
  /** Branch the repository's GitHub Pages site is published from, null when none */
  pagesBranch?: string | null
  /** Newest first, topological order */
  commits: GraphCommit[]
  truncated: boolean
}

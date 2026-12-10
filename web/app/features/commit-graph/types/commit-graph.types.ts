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
  /** AI checkpoints linked to this commit, in the order they were made */
  checkpoints: CheckpointDTO[]
  /** Agent sessions those checkpoints were made in */
  sessionIds: string[]
  /** Only prompts were recorded in those sessions, without any reply of the agent */
  promptsOnly: boolean
  /**
   * Each checkpoint's share of this commit's lines (a checkpoint's own additions/deletions are its totals over all
   * its commits); missing for checkpoints sync has not linked to the commit yet
   */
  checkpointShares?: CheckpointShare[]
  commitUrl?: string | null
}

export interface CheckpointShare {
  /** CheckpointDTO.id */
  checkpointId: number
  additions: number
  deletions: number
  /** The checkpoint's tokens credited to this commit: all of them, or a share when it spans several commits */
  tokens: number
  /** tokens is a share in proportion to lines: the checkpoint spans several commits */
  tokensEstimated: boolean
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

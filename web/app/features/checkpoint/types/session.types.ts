/**
 * Session module - types
 */
import type { CheckpointDTO } from './checkpoint.types'
import type { CheckpointShare } from '~/features/commit-graph/types/commit-graph.types'

/** Commit holding work of a session */
export interface SessionCommit {
  sha: string
  message?: string
  commitTime?: number
  commitUrl?: string
  /** The session's checkpoints on this commit, with their share of its lines */
  shares: (Pick<CheckpointShare, 'checkpointId' | 'additions' | 'deletions'> & {
    /** SessionDTO.id of the session in that checkpoint */
    saveId: number
  })[]
}

/** An agent session as a whole (Entire saves it once per checkpoint: SessionDTO) */
export interface SessionSummary {
  sessionId: string
  repoId: number
  repoName?: string
  prompt?: string
  /** Incomplete: only the prompts were recorded, without any reply of the agent */
  promptsOnly: boolean
  authors: string[]
  branches: string[]
  agent?: string
  model?: string
  lastCommitTime?: number
  filesTouched: number
  tokenUsage: number
  additions: number
  deletions: number
  /** Oldest first */
  checkpoints: CheckpointDTO[]
  /** Latest first */
  commits: SessionCommit[]
}

/** A session with what its panel shows */
export interface SessionDetail extends SessionSummary {
  /** Prompt each checkpoint opens with, oldest first; saveId is the SessionDTO.id of the session in that checkpoint */
  prompts: { checkpointId: number; saveId: number; prompt?: string | null }[]
  /** Files touched, with the lines credited to the session and the last checkpoint that changed each */
  files: { path: string; additions: number; deletions: number; checkpointId: number }[]
}

export interface SessionDTO {
  id: number
  checkpointId: number
  sessionId: string
  sessionIndex: number
  strategy?: string
  sessionCreatedAt?: number
  branch?: string
  checkpointsCount?: number
  filesTouchedCount?: number
  filesTouchedJson?: string
  agent?: string
  inputTokens?: number
  outputTokens?: number
  apiCallCount?: number
  agentLines?: number
  humanAdded?: number
  humanModified?: number
  humanRemoved?: number
  totalCommitted?: number
  agentPercentage?: number
  promptPreview?: string
  /** The transcript holds prompts but no reply of the agent; null when unknown */
  promptsOnly?: boolean | null
  /** Entire CLI 0.13.2+ */
  cacheCreationTokens?: number
  cacheReadTokens?: number
  model?: string
  turnCount?: number
  createdAt?: number
  updatedAt?: number
}

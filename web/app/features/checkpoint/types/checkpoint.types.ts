/**
 * Checkpoint module - types
 */

export interface CheckpointDTO {
  id: number
  checkpointId: string
  repoId: number
  repoName?: string
  branch: string
  commitSha: string
  commitMessage: string
  commitAuthorName?: string
  commitTime: number
  checkpointsCount?: number
  filesTouched?: number
  additions?: number
  deletions?: number
  tokenUsage?: number
  agent?: string
  commitUrl?: string
  /** Incomplete: only prompts were recorded in its sessions, without any reply of the agent */
  promptsOnly?: boolean
  createdAt?: number
  updatedAt?: number
}

export interface RepoOption {
  repoId: number
  repoName: string
}

export interface CheckpointSearchParams {
  startTime?: number
  endTime?: number
  repoIds?: number[]
  commitAuthorNames?: string[]
  branches?: string[]
  commitMessage?: string
}

/** Each dropdown endpoint ignores its own filter (repos ignore repoIds, and so on) */
export interface CheckpointFilterParams {
  startTime: number
  endTime: number
  repoIds?: number[]
  commitAuthorNames?: string[]
  branches?: string[]
  commitMessage?: string
}

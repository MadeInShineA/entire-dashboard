-- A commit can carry several Entire-Checkpoint trailers (squashed or regrouped commits, GitHub squash merges)
-- and a checkpoint can span several commits. Sync kept only the last trailer of each commit and one commit per
-- checkpoint, which dropped the other checkpoints and credited a whole commit's lines to one of them.
-- Store every link, with each checkpoint's share of the commit's lines.

CREATE TABLE `checkpoint_commit`
(
    `id`               BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT 'Primary key ID',
    `checkpoint_id`    BIGINT      NOT NULL COMMENT 'Reference to checkpoint.id',
    `repo_id`          BIGINT      NOT NULL COMMENT 'Repository ID',
    `commit_sha`       VARCHAR(64) NOT NULL COMMENT 'Git commit SHA',
    `commit_time`      BIGINT      NULL COMMENT 'Git commit time (Unix epoch ms)',
    `on_branch`        BOOLEAN     NOT NULL DEFAULT TRUE COMMENT 'Commit is on the checkpoint''s branch and counts in its line totals',
    `checkpoint_count` INTEGER     NOT NULL DEFAULT 1 COMMENT 'Number of checkpoints the commit carries',
    `additions`        INTEGER     NULL COMMENT 'Lines added by the commit credited to this checkpoint',
    `deletions`        INTEGER     NULL COMMENT 'Lines deleted by the commit credited to this checkpoint',
    `created_at`       BIGINT      NOT NULL COMMENT 'Creation timestamp (Unix epoch milliseconds)',
    `updated_at`       BIGINT      NOT NULL COMMENT 'Last update timestamp (Unix epoch milliseconds)',
    CONSTRAINT `fk_checkpoint_commit_checkpoint` FOREIGN KEY (`checkpoint_id`) REFERENCES `checkpoint` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Commits linked to each checkpoint';

CREATE INDEX `idx_checkpoint_commit_repo_sha` ON `checkpoint_commit` (`repo_id`, `commit_sha`);

-- Forget the per-branch sync progress so the next sync rescans every commit and fills the table
DELETE FROM `checkpoint_sync_state`;

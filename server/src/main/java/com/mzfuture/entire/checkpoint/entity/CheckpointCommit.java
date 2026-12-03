package com.mzfuture.entire.checkpoint.entity;

import com.mzfuture.entire.common.entity.BaseEntity;
import jakarta.persistence.Entity;
import lombok.Getter;
import lombok.Setter;

/// A commit a checkpoint is linked to, by an Entire-Checkpoint trailer or by the checkpoint's linked_commits.
///
/// The link is many-to-many. One checkpoint can span several commits: its work was split into several commits,
/// or copied by a rebase or cherry-pick. One commit can carry several checkpoints: commits were squashed or
/// regrouped, or a pull request was squash-merged.
@Getter
@Setter
@Entity
public class CheckpointCommit extends BaseEntity {

    /// Reference to checkpoint (Checkpoint.id)
    private Long checkpointId;

    /// Repository ID
    private Long repoId;

    /// Git commit SHA
    private String commitSha;

    /// Git commit time (Unix epoch milliseconds)
    private Long commitTime;

    /// Whether the commit is on the checkpoint's branch (Checkpoint.branch). Only those count in the
    /// checkpoint's line totals: the others are copies of the same work on other branches.
    private Boolean onBranch;

    /// Number of checkpoints the commit carries (1 for a commit made in a single checkpoint)
    private Integer checkpointCount;

    /// Lines added by the commit credited to this checkpoint: all of them when it carries only this checkpoint,
    /// else this checkpoint's share (see CommitLineSplitter)
    private Integer additions;

    /// Lines deleted by the commit credited to this checkpoint (same rule as additions)
    private Integer deletions;
}

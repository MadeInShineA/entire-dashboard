package com.mzfuture.entire.checkpoint.repository;

import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface CheckpointCommitRepository extends JpaRepository<CheckpointCommit, Long> {

    /// Commits linked to a checkpoint (Checkpoint.id)
    List<CheckpointCommit> findByCheckpointId(Long checkpointId);

    /// Commits linked to any of the given checkpoints (Checkpoint.id)
    List<CheckpointCommit> findByCheckpointIdIn(Collection<Long> checkpointIds);

    /// Links of a repository's commits, by SHA
    List<CheckpointCommit> findByRepoIdAndCommitShaIn(Long repoId, Collection<String> commitShas);

    /// Forget a checkpoint's links before storing the current ones
    @Modifying
    @Query("DELETE FROM CheckpointCommit cc WHERE cc.checkpointId = :checkpointId")
    int deleteByCheckpointId(@Param("checkpointId") Long checkpointId);

    /// Forget the links of several checkpoints (Checkpoint.id)
    @Modifying
    @Query("DELETE FROM CheckpointCommit cc WHERE cc.checkpointId IN :checkpointIds")
    int deleteByCheckpointIdIn(@Param("checkpointIds") Collection<Long> checkpointIds);
}

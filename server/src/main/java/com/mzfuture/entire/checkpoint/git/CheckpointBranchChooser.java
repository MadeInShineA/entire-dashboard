package com.mzfuture.entire.checkpoint.git;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// Picks the commit and branch a checkpoint is shown on when it is reachable from several: the same commit can be
/// on several branches (a branch built on another), and a rebase or cherry-pick copies the checkpoint trailer to
/// a new commit.
///
/// Rule, in order:
/// 1. the default branch (e.g. main) when it contains one of the commits: the work has landed there;
/// 2. otherwise the branch where the commit is closest to the tip: the branch the work was done on, not one
///    built on top of it later;
/// 3. ties: branch name, then commit SHA, so every sync picks the same one.
public final class CheckpointBranchChooser {

    private CheckpointBranchChooser() {
    }

    public record Choice(String commitSha, String branch, int distance) {}

    /// @param commitShas commits carrying the checkpoint
    /// @param distancesByBranch per branch, distance of each reachable commit from the branch tip
    ///                          (see {@link CheckpointGitReader#commitDistancesFromTip})
    /// @param defaultBranch the repository's default branch, or null if unknown
    /// @return the chosen commit and branch, or empty if no branch contains any of the commits
    public static Optional<Choice> choose(Collection<String> commitShas,
                                          Map<String, Map<String, Integer>> distancesByBranch,
                                          String defaultBranch) {
        List<Choice> candidates = new ArrayList<>();
        distancesByBranch.forEach((branch, distances) -> {
            for (String sha : commitShas) {
                Integer distance = distances.get(sha);
                if (distance != null) {
                    candidates.add(new Choice(sha, branch, distance));
                }
            }
        });
        return candidates.stream().min(Comparator
                .comparing((Choice c) -> !Objects.equals(c.branch(), defaultBranch))
                .thenComparingInt(Choice::distance)
                .thenComparing(Choice::branch)
                .thenComparing(Choice::commitSha));
    }
}

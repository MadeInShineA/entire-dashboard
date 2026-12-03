package com.mzfuture.entire.checkpoint.git;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Shares a commit's changed lines between the checkpoints it carries, so that a commit holding several
/// checkpoints (squashed or regrouped commits, a squash merge) is neither counted once per checkpoint nor
/// credited whole to one of them.
///
/// Rule, file by file:
/// 1. the file's lines go to the checkpoints whose files_touched lists it;
/// 2. when none lists it (edited by hand, or a path the metadata does not know), to all of the commit's checkpoints;
/// 3. lines are split evenly; the remainder goes one line each to the first checkpoints in trailer order, so the
///    shares always add up to the commit's totals and every sync computes the same ones.
public final class CommitLineSplitter {

    private CommitLineSplitter() {
    }

    /// @param fileStats the commit's line stats per changed file
    /// @param checkpointIds the commit's checkpoints, in trailer order, without duplicates
    /// @param filesTouched files_touched of each checkpoint (missing or empty: unknown)
    /// @return each checkpoint's share, in the order of checkpointIds; empty when checkpointIds is empty
    public static Map<String, CheckpointGitReader.LineStats> split(Map<String, CheckpointGitReader.LineStats> fileStats,
                                                                   List<String> checkpointIds,
                                                                   Map<String, Set<String>> filesTouched) {
        if (checkpointIds.isEmpty()) {
            return Map.of();
        }
        Map<String, int[]> totals = new LinkedHashMap<>();
        checkpointIds.forEach(id -> totals.put(id, new int[2]));
        fileStats.forEach((path, stats) -> {
            List<String> owners = new ArrayList<>();
            for (String id : checkpointIds) {
                if (filesTouched.getOrDefault(id, Set.of()).contains(path)) {
                    owners.add(id);
                }
            }
            if (owners.isEmpty()) {
                owners = checkpointIds;
            }
            int[] additions = evenShares(stats.additions(), owners.size());
            int[] deletions = evenShares(stats.deletions(), owners.size());
            for (int i = 0; i < owners.size(); i++) {
                int[] t = totals.get(owners.get(i));
                t[0] += additions[i];
                t[1] += deletions[i];
            }
        });
        Map<String, CheckpointGitReader.LineStats> result = new LinkedHashMap<>();
        totals.forEach((id, t) -> result.put(id, new CheckpointGitReader.LineStats(t[0], t[1])));
        return result;
    }

    /// value split into n integer parts that add up to value, the larger ones first
    private static int[] evenShares(int value, int n) {
        int[] shares = new int[n];
        for (int i = 0; i < n; i++) {
            shares[i] = value / n + (i < value % n ? 1 : 0);
        }
        return shares;
    }
}

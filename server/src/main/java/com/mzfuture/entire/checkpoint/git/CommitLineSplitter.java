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

    /// One of the commits a squash merge absorbed
    /// @param fileStats its line stats per changed file
    /// @param checkpointIds its checkpoints; empty when it has none
    public record Original(Map<String, CheckpointGitReader.LineStats> fileStats, List<String> checkpointIds) {}

    /// Shares a squash merge's changed lines according to the commits it absorbed. Each file's lines go to the
    /// checkpoints in proportion to the lines they changed in it in the original commits, themselves shared with
    /// {@link #split}. The part of original commits without a checkpoint goes to nobody. A file no original commit
    /// changed under that path (renamed on the way) is shared like in any other commit.
    ///
    /// @param fileStats the squash merge's line stats per changed file
    /// @param originals the commits it absorbed
    /// @return each checkpoint's share, in the order of checkpointIds
    public static Map<String, CheckpointGitReader.LineStats> splitSquash(Map<String, CheckpointGitReader.LineStats> fileStats,
                                                                         List<String> checkpointIds,
                                                                         Map<String, Set<String>> filesTouched,
                                                                         List<Original> originals) {
        Map<String, int[]> totals = new LinkedHashMap<>();
        checkpointIds.forEach(id -> totals.put(id, new int[2]));
        fileStats.forEach((path, stats) -> {
            // Lines each checkpoint changed in the original commits; the last entry is for those without a checkpoint
            int n = checkpointIds.size();
            long[] added = new long[n + 1];
            long[] deleted = new long[n + 1];
            for (Original o : originals) {
                CheckpointGitReader.LineStats s = o.fileStats().get(path);
                if (s == null) {
                    continue;
                }
                if (o.checkpointIds().isEmpty()) {
                    added[n] += s.additions();
                    deleted[n] += s.deletions();
                } else {
                    split(Map.of(path, s), o.checkpointIds(), filesTouched).forEach((id, share) -> {
                        int i = checkpointIds.indexOf(id);
                        added[i < 0 ? n : i] += share.additions();
                        deleted[i < 0 ? n : i] += share.deletions();
                    });
                }
            }
            long[] changed = new long[n + 1];
            java.util.Arrays.setAll(changed, i -> added[i] + deleted[i]);
            if (java.util.Arrays.stream(changed).sum() == 0) {
                split(Map.of(path, stats), checkpointIds, filesTouched).forEach((id, share) -> {
                    totals.get(id)[0] += share.additions();
                    totals.get(id)[1] += share.deletions();
                });
                return;
            }
            int[] additions = proportionalShares(stats.additions(), java.util.Arrays.stream(added).sum() > 0 ? added : changed);
            int[] deletions = proportionalShares(stats.deletions(), java.util.Arrays.stream(deleted).sum() > 0 ? deleted : changed);
            for (int i = 0; i < n; i++) {
                int[] t = totals.get(checkpointIds.get(i));
                t[0] += additions[i];
                t[1] += deletions[i];
            }
        });
        Map<String, CheckpointGitReader.LineStats> result = new LinkedHashMap<>();
        totals.forEach((id, t) -> result.put(id, new CheckpointGitReader.LineStats(t[0], t[1])));
        return result;
    }

    /// value split into integer parts in proportion to weights (not all 0) that add up to value: rounded down, then
    /// the remainder one each to the parts that lost most, the first ones on a tie
    private static int[] proportionalShares(int value, long[] weights) {
        long sum = java.util.Arrays.stream(weights).sum();
        int[] shares = new int[weights.length];
        int left = value;
        for (int i = 0; i < weights.length; i++) {
            shares[i] = (int) (value * weights[i] / sum);
            left -= shares[i];
        }
        List<Integer> byLoss = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            byLoss.add(i);
        }
        byLoss.sort(java.util.Comparator.comparingLong((Integer i) -> value * weights[i] % sum).reversed());
        for (int i = 0; i < left; i++) {
            shares[byLoss.get(i)]++;
        }
        return shares;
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

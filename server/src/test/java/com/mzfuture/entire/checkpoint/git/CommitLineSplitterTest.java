package com.mzfuture.entire.checkpoint.git;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitLineSplitterTest {

    private static CheckpointGitReader.LineStats stats(int additions, int deletions) {
        return new CheckpointGitReader.LineStats(additions, deletions);
    }

    @Test
    void aSingleCheckpointGetsTheWholeCommit() {
        Map<String, CheckpointGitReader.LineStats> files = Map.of("a.txt", stats(10, 2), "b.txt", stats(5, 0));
        assertEquals(Map.of("A", stats(15, 2)), CommitLineSplitter.split(files, List.of("A"), Map.of()));
    }

    @Test
    void eachFileGoesToTheCheckpointsThatTouchedIt() {
        Map<String, CheckpointGitReader.LineStats> files = new LinkedHashMap<>();
        files.put("tool.mjs", stats(100, 10));
        files.put("ui.vue", stats(40, 0));
        files.put("README.md", stats(7, 3));
        Map<String, Set<String>> touched = Map.of(
                "A", Set.of("tool.mjs"),
                "B", Set.of("tool.mjs", "ui.vue"));

        Map<String, CheckpointGitReader.LineStats> shares = CommitLineSplitter.split(files, List.of("A", "B"), touched);

        // tool.mjs split in two, ui.vue all B, README.md touched by none: split between both
        assertEquals(stats(50 + 4, 5 + 2), shares.get("A"));
        assertEquals(stats(50 + 40 + 3, 5 + 1), shares.get("B"));
    }

    @Test
    void sharesAlwaysAddUpToTheCommit() {
        Map<String, CheckpointGitReader.LineStats> files = Map.of("x", stats(10, 7), "y", stats(1, 1));
        Map<String, CheckpointGitReader.LineStats> shares = CommitLineSplitter.split(files, List.of("A", "B", "C"), Map.of());
        assertEquals(11, shares.values().stream().mapToInt(CheckpointGitReader.LineStats::additions).sum());
        assertEquals(8, shares.values().stream().mapToInt(CheckpointGitReader.LineStats::deletions).sum());
        // Remainders go to the first checkpoints in trailer order
        assertEquals(stats(4 + 1, 3 + 1), shares.get("A"));
        assertEquals(stats(3, 2), shares.get("C"));
        assertTrue(CommitLineSplitter.split(files, List.of(), Map.of()).isEmpty());
    }

    @Test
    void sharesASquashMergeLikeItsOriginalCommits() {
        var squash = Map.of("a", new CheckpointGitReader.LineStats(10, 1), "moved", new CheckpointGitReader.LineStats(4, 0));
        var originals = List.of(
                new CommitLineSplitter.Original(Map.of("a", new CheckpointGitReader.LineStats(12, 0)), List.of("A")),
                new CommitLineSplitter.Original(Map.of("a", new CheckpointGitReader.LineStats(4, 6)), List.of("B")),
                new CommitLineSplitter.Original(Map.of("a", new CheckpointGitReader.LineStats(4, 0)), List.of()));
        var shares = CommitLineSplitter.splitSquash(squash, List.of("A", "B"), Map.of(), originals);
        // a: 12, 4 and 4 (nobody) of 20 added lines; moved: in no original commit, shared evenly
        assertEquals(new CheckpointGitReader.LineStats(6 + 2, 0), shares.get("A"));
        assertEquals(new CheckpointGitReader.LineStats(2 + 2, 1), shares.get("B"));
    }
}

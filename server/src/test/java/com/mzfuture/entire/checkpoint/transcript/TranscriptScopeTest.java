package com.mzfuture.entire.checkpoint.transcript;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranscriptScopeTest {

    /// A transcript of n lines, line i written at time base + i
    private static List<Long> times(int n, long base) {
        List<Long> t = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            t.add(base + i);
        }
        return t;
    }

    @Test
    void recordedStartsAreKeptAndMissingOnesInferred() {
        // One session, as Entire CLI 0.13.2 saved it: five checkpoints in the first turn (lines 0-1015, saved at
        // the end of the turn), then one checkpoint per turn; some starts recorded, some missing
        List<TranscriptScope.Snapshot> s = List.of(
                new TranscriptScope.Snapshot("first", 500, "t1", null, times(1016, 0)),
                new TranscriptScope.Snapshot("build", 900, "t1", null, times(1016, 0)),
                new TranscriptScope.Snapshot("workflows", 1001, "t1", 1002, times(1016, 0)),
                new TranscriptScope.Snapshot("store", 1002, "t1", 1003, times(1016, 0)),
                new TranscriptScope.Snapshot("docs", 1003, "t1", 1003, times(1016, 0)),
                new TranscriptScope.Snapshot("detect", 1900, "t2", 1016, times(1937, 0)),
                new TranscriptScope.Snapshot("ui", 2100, "t3", null, times(2124, 0)),
                new TranscriptScope.Snapshot("diffs", 2400, "t4", null, times(2473, 0)));

        Map<String, TranscriptScope.Range> r = TranscriptScope.compute(s);

        assertEquals(new TranscriptScope.Range(0, 501, true), r.get("first"));
        // Same turn: from the first line written after the previous checkpoint
        assertEquals(new TranscriptScope.Range(501, 1002, true), r.get("build"));
        assertEquals(new TranscriptScope.Range(1002, 1003, false), r.get("workflows"));
        // Same start as the next one: both show the rest of the turn
        assertEquals(new TranscriptScope.Range(1003, 1016, false), r.get("store"));
        assertEquals(new TranscriptScope.Range(1003, 1016, false), r.get("docs"));
        assertEquals(new TranscriptScope.Range(1016, 1937, false), r.get("detect"));
        // New turn without a recorded start: where the previous checkpoint's transcript ended
        assertEquals(new TranscriptScope.Range(1937, 2124, true), r.get("ui"));
        assertEquals(new TranscriptScope.Range(2124, 2473, true), r.get("diffs"));
    }

    @Test
    void aLoneCheckpointShowsItsWholeTranscriptAndUnknownTurnsNeverMerge() {
        Map<String, TranscriptScope.Range> lone = TranscriptScope.compute(
                List.of(new TranscriptScope.Snapshot("only", 10, null, null, times(40, 0))));
        assertEquals(new TranscriptScope.Range(0, 40, true), lone.get("only"));

        Map<String, TranscriptScope.Range> r = TranscriptScope.compute(List.of(
                new TranscriptScope.Snapshot("a", 10, "", null, times(20, 0)),
                new TranscriptScope.Snapshot("b", 30, "", null, times(35, 0))));
        assertEquals(new TranscriptScope.Range(0, 20, true), r.get("a"));
        assertEquals(new TranscriptScope.Range(20, 35, true), r.get("b"));

        // A recorded start beyond the transcript is clamped to an empty part, not an error
        Map<String, TranscriptScope.Range> clamped = TranscriptScope.compute(
                List.of(new TranscriptScope.Snapshot("x", 1, "t", 99, times(10, 0))));
        assertEquals(new TranscriptScope.Range(10, 10, false), clamped.get("x"));
        assertFalse(clamped.get("x").inferred());
        assertTrue(lone.get("only").inferred());
    }
}

package com.mzfuture.entire.checkpoint.transcript;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Which lines of a session transcript belong to each of the session's checkpoints.
///
/// Entire CLI stores the whole session transcript so far in every checkpoint, so the checkpoints of one session
/// hold overlapping copies of the same conversation. It records where each checkpoint's own part starts
/// (`checkpoint_transcript_start`, a line of full.jsonl), but not always (CLI 0.13.2 leaves it out for some
/// checkpoints). Missing starts are inferred:
///
/// - the session's first checkpoint starts at line 0;
/// - a checkpoint in a new turn starts where the previous checkpoint's transcript ends: Entire saves a checkpoint's
///   transcript at the end of its turn, so that is where the previous turn ended;
/// - a checkpoint in the same turn as the previous one starts at the first line written after the previous
///   checkpoint was created.
///
/// A checkpoint's part ends where the next checkpoint of the same turn starts, else at the end of its own transcript.
public final class TranscriptScope {

    private TranscriptScope() {
    }

    /// One checkpoint's copy of the session transcript
    /// @param key identifies the checkpoint in the result
    /// @param createdAt when the checkpoint was saved (epoch ms)
    /// @param turnId the agent turn the checkpoint was saved in; null or blank when unknown
    /// @param recordedStart start line recorded by Entire, null when missing
    /// @param lineTimes time of each line of its transcript (epoch ms), null for lines without one
    public record Snapshot(String key, long createdAt, String turnId, Integer recordedStart, List<Long> lineTimes) {
        int length() {
            return lineTimes.size();
        }
    }

    /// Lines [start, end) of the checkpoint's own transcript; inferred when Entire did not record the start
    public record Range(int start, int end, boolean inferred) {}

    /// @param snapshots every checkpoint of one session, in any order
    /// @return each checkpoint's part, by key
    public static Map<String, Range> compute(List<Snapshot> snapshots) {
        List<Snapshot> ordered = new ArrayList<>(snapshots);
        ordered.sort(Comparator.comparingLong(Snapshot::createdAt).thenComparing(Snapshot::key));

        int n = ordered.size();
        int[] starts = new int[n];
        boolean[] inferred = new boolean[n];
        for (int i = 0; i < n; i++) {
            Snapshot s = ordered.get(i);
            if (s.recordedStart() != null) {
                starts[i] = s.recordedStart();
            } else if (i == 0) {
                starts[i] = 0;
                inferred[i] = true;
            } else if (!sameTurn(ordered.get(i - 1), s)) {
                starts[i] = ordered.get(i - 1).length();
                inferred[i] = true;
            } else {
                starts[i] = firstLineAfter(s, ordered.get(i - 1).createdAt(), starts[i - 1]);
                inferred[i] = true;
            }
            starts[i] = Math.max(0, Math.min(starts[i], s.length()));
        }

        Map<String, Range> result = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Snapshot s = ordered.get(i);
            int end = s.length();
            for (int j = i + 1; j < n && sameTurn(ordered.get(j - 1), ordered.get(j)); j++) {
                if (starts[j] > starts[i]) {
                    end = Math.min(end, starts[j]);
                    break;
                }
            }
            result.put(s.key(), new Range(starts[i], Math.max(starts[i], end), inferred[i]));
        }
        return result;
    }

    private static boolean sameTurn(Snapshot a, Snapshot b) {
        return a.turnId() != null && !a.turnId().isBlank() && Objects.equals(a.turnId(), b.turnId());
    }

    /// First line at or after from whose time is after the given time; the transcript's length if none
    private static int firstLineAfter(Snapshot s, long time, int from) {
        List<Long> times = s.lineTimes();
        for (int i = Math.max(0, from); i < times.size(); i++) {
            Long t = times.get(i);
            if (t != null && t > time) {
                return i;
            }
        }
        return times.size();
    }
}

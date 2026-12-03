package com.mzfuture.entire.checkpoint.git;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The `Entire-Checkpoint: <id>` trailers Entire CLI adds to commit messages. They survive rebases and
/// cherry-picks, so they link a commit to its checkpoints even when the SHA differs from the one recorded at
/// sync time.
///
/// A commit can carry several of them: squashing or regrouping commits keeps the trailers of every commit it
/// absorbs, and a GitHub squash merge concatenates the messages of all the merged commits. Every one counts:
/// keeping only the last would drop the other checkpoints and credit all the commit's lines to one session.
public final class CheckpointTrailer {

    /// Legacy CLI ids are 12 hex chars (e.g. c14692dbdbc6); CLI 0.13+ uses 26-char ULIDs (e.g. 01M7TAEQCJ7PEWZ0R86Y40ER61)
    private static final Pattern PATTERN = Pattern.compile("Entire-Checkpoint:\\s*([0-9A-Za-z]{12,32})\\b", Pattern.CASE_INSENSITIVE);

    private CheckpointTrailer() {
    }

    /// Every checkpoint id in a commit message, in order of appearance, without duplicates; empty when none
    public static List<String> checkpointIds(String fullMessage) {
        if (fullMessage == null) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        Matcher m = PATTERN.matcher(fullMessage);
        while (m.find()) {
            ids.add(m.group(1));
        }
        return List.copyOf(ids);
    }
}

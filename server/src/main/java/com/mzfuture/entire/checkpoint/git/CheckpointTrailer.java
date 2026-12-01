package com.mzfuture.entire.checkpoint.git;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The `Entire-Checkpoint: <id>` trailer Entire CLI adds to commit messages. It survives squash merges,
/// rebases and cherry-picks, so it links a commit to its checkpoint even when the SHA differs from
/// the one recorded at sync time.
public final class CheckpointTrailer {

    /// Legacy CLI ids are 12 hex chars (e.g. c14692dbdbc6); CLI 0.13+ uses 26-char ULIDs (e.g. 01M7TAEQCJ7PEWZ0R86Y40ER61)
    private static final Pattern PATTERN = Pattern.compile("Entire-Checkpoint:\\s*([0-9A-Za-z]{12,32})\\b", Pattern.CASE_INSENSITIVE);

    private CheckpointTrailer() {
    }

    /// The last checkpoint id in a commit message, or null when it has none
    public static String lastCheckpointId(String fullMessage) {
        if (fullMessage == null) {
            return null;
        }
        Matcher m = PATTERN.matcher(fullMessage);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        return last;
    }
}

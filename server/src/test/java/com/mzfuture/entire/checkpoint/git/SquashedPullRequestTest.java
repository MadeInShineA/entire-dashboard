package com.mzfuture.entire.checkpoint.git;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SquashedPullRequestTest {

    @Test
    void readsThePullRequestNumberFromTheTitleOnly() {
        assertEquals(Optional.of(8), CheckpointGitReader.pullRequestNumber("Add a page (#8)\n\n* fix (#7)"));
        assertEquals(Optional.empty(), CheckpointGitReader.pullRequestNumber("Fix #8\n\nAdd a page (#8)"));
        assertEquals(Optional.empty(), CheckpointGitReader.pullRequestNumber("Revert (#8) for now"));
        assertEquals(Optional.empty(), CheckpointGitReader.pullRequestNumber(null));
    }
}

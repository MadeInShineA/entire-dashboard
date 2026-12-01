package com.mzfuture.entire.checkpoint.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "Commit history of a repository's branches, with the AI checkpoints linked to each commit")
public class CommitGraphDTO {

    @Schema(description = "Local content branches available for this repository")
    private List<String> branches;

    @Schema(description = "Branch shown first: main, else master, else the first one")
    private String defaultBranch;

    @Schema(description = "Branches whose history is included")
    private List<String> shownBranches;

    @Schema(description = "Branch the repository's static site (GitHub Pages) is published from: as reported by the platform, else a local gh-pages branch; null when none")
    private String pagesBranch;

    @Schema(description = "Commits, newest first, in topological order (a commit comes after every commit built on it)")
    private List<GraphCommitDTO> commits;

    @Schema(description = "History was cut at the requested limit: older commits exist")
    private boolean truncated;

    @Data
    @Schema(description = "One commit of the graph")
    public static class GraphCommitDTO {

        @Schema(description = "Full commit SHA")
        private String sha;

        @Schema(description = "Parent SHAs, first parent first")
        private List<String> parents;

        @Schema(description = "First line of the commit message")
        private String subject;

        @Schema(description = "Rest of the commit message, without the subject, trimmed; null when empty")
        private String body;

        @Schema(description = "Author display name")
        private String authorName;

        @Schema(description = "Commit time (Unix epoch milliseconds)")
        private long commitTime;

        @Schema(description = "Shown branches whose head is this commit")
        private List<String> refs;

        @Schema(description = "AI checkpoints linked to this commit, by SHA or by Entire-Checkpoint trailer")
        private List<CheckpointDTO> checkpoints;

        @Schema(description = "Link to the commit on the repository's web interface, when known")
        private String commitUrl;
    }
}

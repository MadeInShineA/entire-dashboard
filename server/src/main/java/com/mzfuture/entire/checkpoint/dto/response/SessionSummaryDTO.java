package com.mzfuture.entire.checkpoint.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/// An agent session as a whole. Entire saves a session once per checkpoint made in it; this groups those saves.
@Data
@Schema(description = "Agent session with the checkpoints and commits made in it")
public class SessionSummaryDTO {

    @Schema(description = "Agent session ID")
    private String sessionId;

    private Long repoId;

    private String repoName;

    @Schema(description = "Prompt its first checkpoint opens with")
    private String prompt;

    @Schema(description = "Incomplete: only its prompts were recorded, without any reply of the agent")
    private boolean promptsOnly;

    @Schema(description = "Authors of its commits")
    private List<String> authors;

    @Schema(description = "Branches its checkpoints are on")
    private List<String> branches;

    private String agent;

    private String model;

    @Schema(description = "Time of its latest commit (Unix epoch milliseconds)")
    private Long lastCommitTime;

    @Schema(description = "Number of different files it touched")
    private Integer filesTouched;

    @Schema(description = "Input and output tokens, without the prompt cache")
    private Long tokenUsage;

    private Integer additions;

    private Integer deletions;

    @Schema(description = "Its checkpoints, oldest first")
    private List<CheckpointDTO> checkpoints;

    @Schema(description = "Its commits, latest first")
    private List<Commit> commits;

    @Schema(description = "Prompt each of its checkpoints opens with, oldest first; only when a single session is requested")
    private List<Prompt> prompts;

    @Schema(description = "Files it touched, by path; only when a single session is requested")
    private List<TouchedFile> files;

    /// @param checkpointId Checkpoint.id
    /// @param saveId Session.id of the session in that checkpoint
    public record Prompt(Long checkpointId, Long saveId, String prompt) {}

    /// @param additions lines its commits added to the file, credited to the session; 0 when it was not committed
    /// @param checkpointId Checkpoint.id of its last checkpoint that changed the file
    public record TouchedFile(String path, int additions, int deletions, Long checkpointId) {}

    @Data
    @Schema(description = "Commit holding work of the session")
    public static class Commit {
        private String sha;
        private String message;
        private Long commitTime;
        private String commitUrl;

        @Schema(description = "The session's checkpoints on this commit, with their share of its lines")
        private List<Share> shares;
    }

    /// @param checkpointId Checkpoint.id
    /// @param saveId Session.id of the session in that checkpoint
    public record Share(Long checkpointId, Long saveId, Integer additions, Integer deletions) {}
}

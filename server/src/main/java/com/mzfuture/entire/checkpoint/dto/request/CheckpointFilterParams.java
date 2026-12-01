package com.mzfuture.entire.checkpoint.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "Checkpoint filter params for the repos, commit-authors and branches dropdowns")
public class CheckpointFilterParams {

    @NotNull(message = "startTime is required")
    @Schema(description = "Start time (Unix epoch milliseconds)", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long startTime;

    @NotNull(message = "endTime is required")
    @Schema(description = "End time (Unix epoch milliseconds)", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long endTime;

    @Schema(description = "Repository IDs (ignored when listing repos)")
    private List<Long> repoIds;

    @Schema(description = "Commit author names (ignored when listing commit authors)")
    private List<String> commitAuthorNames;

    @Schema(description = "Branch names (ignored when listing branches)")
    private List<String> branches;

    @Schema(description = "Commit message (fuzzy)")
    private String commitMessage;
}

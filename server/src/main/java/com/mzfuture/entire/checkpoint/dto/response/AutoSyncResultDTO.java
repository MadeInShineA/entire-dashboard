package com.mzfuture.entire.checkpoint.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Schema(description = "Outcome of an automatic sync of the repositories that were not synced recently")
public class AutoSyncResultDTO {

    @Schema(description = "Repositories synced successfully")
    private List<Long> synced = new ArrayList<>();

    @Schema(description = "Repositories whose sync failed")
    private List<Failure> failed = new ArrayList<>();

    @Schema(description = "Repositories skipped: synced (or tried) recently, or a sync is already running")
    private int skipped;

    @Data
    @Schema(description = "A repository whose sync failed")
    public static class Failure {
        private Long repoId;
        private String repoName;
        private String message;
    }
}

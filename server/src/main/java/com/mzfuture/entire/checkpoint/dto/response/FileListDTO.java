package com.mzfuture.entire.checkpoint.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
@Schema(description = "Files of a repository branch, with how many AI sessions touched each")
public class FileListDTO {

    @Schema(description = "Local content branches available for this repository")
    private List<String> branches;

    @Schema(description = "Branch the file list was read from")
    private String branch;

    @Schema(description = "Files at the branch head, plus files touched by sessions and deleted since. Files moved since are listed once, under their current path")
    private List<FileEntryDTO> files;

    @Schema(description = "Paths sessions touched that were moved since: old path -> current path")
    private Map<String, String> moved;

    @Data
    @Schema(description = "One file entry")
    public static class FileEntryDTO {

        @Schema(description = "Repo-relative path")
        private String path;

        @Schema(description = "Number of agent sessions that touched this path, each counted once whatever its number of checkpoints")
        private int sessionCount;

        @Schema(description = "Number of checkpoints whose sessions touched this path")
        private int checkpointCount;

        @Schema(description = "Whether the file exists at the branch head")
        private boolean existsAtHead;
    }
}

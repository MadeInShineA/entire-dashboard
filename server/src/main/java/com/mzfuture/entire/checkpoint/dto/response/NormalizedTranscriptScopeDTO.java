package com.mzfuture.entire.checkpoint.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/// Which part of the session transcript a normalized transcript shows
@Data
@Schema(description = "Part of the session transcript shown: the checkpoint's own part, or the whole session so far")
public class NormalizedTranscriptScopeDTO {

    @Schema(description = "The whole session so far is shown, not only this checkpoint's part")
    private boolean fullSession;

    @Schema(description = "First transcript line shown (0-based)")
    private int startLine;

    @Schema(description = "Line after the last one shown")
    private int endLine;

    @Schema(description = "Lines in the checkpoint's copy of the session transcript")
    private int totalLines;

    @Schema(description = "The checkpoint's part was inferred: Entire did not record where it starts")
    private boolean inferred;

    @Schema(description = "When the checkpoint's part starts in the middle of a turn: the line of the user prompt that "
            + "started the turn, shown first; null when the part starts with its prompt")
    private Integer promptLine;

    @Schema(description = "Messages at the start of messages that come from the prompt line")
    private int promptMessages;

    @Schema(description = "Messages between the prompt and the checkpoint's part, left out: they belong to earlier "
            + "checkpoints of the same turn")
    private int skippedMessages;
}

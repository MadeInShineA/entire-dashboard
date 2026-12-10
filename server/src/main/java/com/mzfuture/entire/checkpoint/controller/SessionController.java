package com.mzfuture.entire.checkpoint.controller;

import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptDTO;
import com.mzfuture.entire.checkpoint.dto.response.SessionDTO;
import com.mzfuture.entire.checkpoint.dto.request.CheckpointFilterParams;
import com.mzfuture.entire.checkpoint.dto.response.SessionSummaryDTO;
import com.mzfuture.entire.checkpoint.service.SessionSearchService;
import com.mzfuture.entire.checkpoint.service.SessionService;
import com.mzfuture.entire.common.dto.PagerPayload;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import com.mzfuture.entire.common.dto.IdPayload;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/// Session API: list by checkpoint, get by id, get content (prompt/context/transcript from Git).
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/session")
@Tag(name = "Session", description = "Session list, get and content APIs")
public class SessionController {

    private final SessionService sessionService;
    private final SessionSearchService sessionSearchService;

    @GetMapping("/search")
    @Operation(summary = "Search agent sessions", description = "Agent sessions with at least one checkpoint matching the filters, with all their checkpoints and commits, latest commit first, paginated")
    public PagerPayload<SessionSummaryDTO> search(
            @ModelAttribute @Valid CheckpointFilterParams params,
            @PageableDefault(size = 20) Pageable pageable) {
        return new PagerPayload<>(sessionSearchService.search(params, pageable), pageable);
    }

    @GetMapping("/summary")
    @Operation(summary = "Get agent session", description = "One agent session of a repository with all its checkpoints and commits")
    public SessionSummaryDTO summary(
            @RequestParam Long repoId,
            @Parameter(description = "Agent session ID (Session.sessionId)")
            @RequestParam String sessionId) {
        return sessionSearchService.get(repoId, sessionId);
    }

    @GetMapping("/get")
    @Operation(summary = "Get session", description = "Get session by ID")
    public SessionDTO get(@ModelAttribute @Valid IdPayload payload) {
        return sessionService.get(payload.getId());
    }

    @GetMapping("/list")
    @Operation(summary = "List sessions by checkpoint", description = "List sessions for a checkpoint (Checkpoint.id), ordered by session_index")
    public List<SessionDTO> list(
            @Parameter(description = "Checkpoint ID (Checkpoint.id, not 12-char hex)")
            @RequestParam Long checkpointId) {
        return sessionService.listByCheckpointId(checkpointId);
    }

    @GetMapping(value = "/content", produces = {MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    @Operation(summary = "Get session content", description = "Get prompt.txt, context.md or full.jsonl (transcript) from Git for the session. Uses metadata branch.")
    public ResponseEntity<String> content(
            @Parameter(description = "Session ID")
            @RequestParam Long sessionId,
            @Parameter(description = "File: prompt, context, or transcript")
            @RequestParam String file) {
        return sessionService.getContent(sessionId, file)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping(value = "/transcript/normalized", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get normalized transcript", description = "Returns stable JSON for UI (OpenCode JSON, Cursor NDJSON, or unknown with warnings). Raw file unchanged; use /content?file=transcript for original text.")
    public ResponseEntity<NormalizedTranscriptDTO> normalizedTranscript(
            @Parameter(description = "Session ID")
            @RequestParam Long sessionId,
            @Parameter(description = "true: the whole session so far; false (default): only this checkpoint's part. Entire stores the whole session in every checkpoint")
            @RequestParam(defaultValue = "false") boolean fullSession) {
        return sessionService.getNormalizedTranscript(sessionId, fullSession)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
}

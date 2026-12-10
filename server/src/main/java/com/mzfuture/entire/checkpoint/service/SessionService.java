package com.mzfuture.entire.checkpoint.service;

import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptDTO;
import com.mzfuture.entire.checkpoint.dto.response.SessionDTO;

import java.util.List;
import java.util.Optional;

/// Session read and content API (sessions are synced from Git; no create/update via API).
public interface SessionService {

    /// Get single session by ID
    SessionDTO get(Long id);

    /// List sessions by checkpoint (Checkpoint.id), ordered by session_index
    List<SessionDTO> listByCheckpointId(Long checkpointId);

    /// Get session content from Git (prompt, context, or transcript). Uses metadata branch revision.
    /// @param file one of: prompt, context, transcript (maps to prompt.txt, context.md, full.jsonl)
    Optional<String> getContent(Long sessionId, String file);

    /// Parsed transcript for admin UI (OpenCode JSON, Cursor NDJSON, or unknown with warnings).
    /// @param fullSession true for the whole session so far, false for the checkpoint's own part
    Optional<NormalizedTranscriptDTO> getNormalizedTranscript(Long sessionId, boolean fullSession);

    /// What a session's own part of the conversation (this checkpoint's part, see TranscriptScope) holds
    /// @param promptPreview the complete prompt it opens with: its first prompt, or the prompt of the turn it
    ///                      starts in the middle of; null when there is none
    /// @param editedFiles repo-relative paths of the files its tool calls edited or wrote
    /// @param promptsOnly the whole transcript holds prompts but no reply of the agent
    /// @param toolInputs what its tool calls were given (commands, scripts...), except tools that only read files
    record OwnPart(String promptPreview, java.util.List<String> editedFiles, boolean promptsOnly, String toolInputs) {}

    /// The session's own part of the conversation; empty when the transcript cannot be read or split into lines
    Optional<OwnPart> ownPart(Long sessionId);
}

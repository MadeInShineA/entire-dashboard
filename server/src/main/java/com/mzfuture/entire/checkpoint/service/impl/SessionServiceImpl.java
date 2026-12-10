package com.mzfuture.entire.checkpoint.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptDTO;
import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptScopeDTO;
import com.mzfuture.entire.checkpoint.dto.response.TranscriptMessageViewDTO;
import com.mzfuture.entire.checkpoint.dto.response.SessionDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.mapper.SessionMapper;
import com.mzfuture.entire.checkpoint.parser.FilesTouched;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.SessionService;
import com.mzfuture.entire.checkpoint.transcript.TranscriptGitDiffer;
import com.mzfuture.entire.checkpoint.transcript.TranscriptNormalizer;
import com.mzfuture.entire.checkpoint.transcript.TranscriptScope;
import com.mzfuture.entire.common.exception.Errors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
@Service
public class SessionServiceImpl implements SessionService {

    private final SessionRepository sessionRepository;
    private final SessionMapper sessionMapper;
    private final CheckpointRepository checkpointRepository;
    private final CheckpointCommitRepository checkpointCommitRepository;
    private final CheckpointGitReader gitReader;
    private final TranscriptNormalizer transcriptNormalizer;
    private final TranscriptGitDiffer transcriptGitDiffer;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /// Each session's part of the transcript, by the session's checkpoints and their revisions
    private final Map<String, Map<Long, TranscriptScope.Range>> scopeCache = new java.util.concurrent.ConcurrentHashMap<>();

    public SessionServiceImpl(SessionRepository sessionRepository,
                               SessionMapper sessionMapper,
                               CheckpointRepository checkpointRepository,
                               CheckpointCommitRepository checkpointCommitRepository,
                               CheckpointGitReader gitReader,
                               TranscriptNormalizer transcriptNormalizer,
                               TranscriptGitDiffer transcriptGitDiffer) {
        this.sessionRepository = sessionRepository;
        this.sessionMapper = sessionMapper;
        this.checkpointRepository = checkpointRepository;
        this.checkpointCommitRepository = checkpointCommitRepository;
        this.gitReader = gitReader;
        this.transcriptNormalizer = transcriptNormalizer;
        this.transcriptGitDiffer = transcriptGitDiffer;
    }

    @Override
    public SessionDTO get(Long id) {
        Session entity = sessionRepository.findById(id)
                .orElseThrow(() -> Errors.NOT_FOUND.toException("Session not found, ID: " + id));
        return sessionMapper.toDTO(entity);
    }

    @Override
    public List<SessionDTO> listByCheckpointId(Long checkpointId) {
        List<Session> sessions = sessionRepository.findByCheckpointIdOrderBySessionIndexAsc(checkpointId);
        return sessionMapper.toRows(sessions);
    }

    @Override
    public Optional<String> getContent(Long sessionId, String file) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return Optional.empty();
        }
        Checkpoint checkpoint = checkpointRepository.findById(session.getCheckpointId()).orElse(null);
        if (checkpoint == null || checkpoint.getCheckpointId() == null) {
            return Optional.empty();
        }
        String pathSuffix = switch (file == null ? "" : file.toLowerCase()) {
            case "prompt" -> "prompt.txt";
            case "context" -> "context.md";
            case "transcript" -> "full.jsonl";
            default -> null;
        };
        if (pathSuffix == null) {
            return Optional.empty();
        }
        Long repoId = checkpoint.getRepoId();
        Optional<CheckpointGitReader.CheckpointLocation> locOpt = CheckpointGitReader.locateCheckpoint(
                checkpoint.getCheckpointId(), gitReader.listCheckpointRefs(repoId));
        if (locOpt.isEmpty()) {
            return Optional.empty();
        }
        String path = locOpt.get().basePath() + session.getSessionIndex() + "/" + pathSuffix;
        return gitReader.getFileContent(repoId, locOpt.get().revision(), path);
    }

    @Override
    public Optional<NormalizedTranscriptDTO> getNormalizedTranscript(Long sessionId, boolean fullSession) {
        Optional<String> raw = getContent(sessionId, "transcript");
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        Checkpoint checkpoint = session == null ? null : checkpointRepository.findById(session.getCheckpointId()).orElse(null);

        // Entire stores the whole session so far in every checkpoint: show the checkpoint's own part, unless asked
        // for the whole session. Only line-based transcripts (JSONL) can be split.
        List<String> lines = jsonLines(raw.get());
        NormalizedTranscriptScopeDTO scope = null;
        String shown = raw.get();
        if (lines != null) {
            scope = new NormalizedTranscriptScopeDTO();
            scope.setTotalLines(lines.size());
            scope.setFullSession(fullSession);
            scope.setEndLine(lines.size());
            TranscriptScope.Range range = fullSession || session == null || checkpoint == null
                    ? null : checkpointRange(session, checkpoint);
            if (range != null) {
                scope.setStartLine(range.start());
                scope.setEndLine(range.end());
                scope.setInferred(range.inferred());
                shown = String.join("\n", lines.subList(range.start(), range.end()));
                // A part starting in the middle of a turn begins with the prompt that started the turn; what lies
                // between belongs to earlier checkpoints of that turn and is only counted
                int prompt = promptBefore(lines, range.start(), range.end());
                if (prompt >= 0 && prompt < range.start()) {
                    scope.setPromptLine(prompt);
                }
            }
        }
        NormalizedTranscriptDTO dto = transcriptNormalizer.normalize(shown);
        if (scope != null && scope.getPromptLine() != null) {
            int prompt = scope.getPromptLine();
            List<TranscriptMessageViewDTO> promptMessages = transcriptNormalizer.normalize(lines.get(prompt)).getMessages();
            List<TranscriptMessageViewDTO> skipped = prompt + 1 < scope.getStartLine()
                    ? transcriptNormalizer.normalize(String.join("\n", lines.subList(prompt + 1, scope.getStartLine()))).getMessages()
                    : List.of();
            if (promptMessages != null && !promptMessages.isEmpty()) {
                List<TranscriptMessageViewDTO> messages = new ArrayList<>(promptMessages);
                if (dto.getMessages() != null) {
                    messages.addAll(dto.getMessages());
                }
                dto.setMessages(messages);
                dto.setStepsCount((dto.getStepsCount() != null ? dto.getStepsCount() : 0) + 1);
                scope.setPromptMessages(promptMessages.size());
                scope.setSkippedMessages(skipped == null ? 0 : skipped.size());
            } else {
                scope.setPromptLine(null);
            }
        }
        dto.setScope(scope);

        // Enrich with real file content from git so the UI can show unified diffs even
        // when the agent's transcript only stored edit fragments (Claude Code, Cursor, ...).
        if (checkpoint != null && checkpoint.getCommitSha() != null && checkpoint.getRepoId() != null) {
            List<String> commits = branchCommits(checkpoint);
            transcriptGitDiffer.enrich(dto, checkpoint.getRepoId(), commits);
            transcriptGitDiffer.addCommittedFiles(dto, checkpoint.getRepoId(), commits,
                    FilesTouched.parse(session.getFilesTouchedJson()));
        }
        return Optional.of(dto);
    }

    /// The prompt a part starting mid-turn should open with: the last user prompt before it, when the part's first
    /// message is a step of the agent. -1 when the part starts with a prompt of its own (possibly after bookkeeping
    /// lines: hook summaries, snapshots...), is empty, or no prompt precedes it.
    private int promptBefore(List<String> lines, int start, int end) {
        for (int i = start; i < end; i++) {
            if (isPrompt(lines.get(i))) {
                return -1;
            }
            if (isMessage(lines.get(i))) {
                break;
            }
        }
        if (start >= end) {
            return -1;
        }
        for (int i = Math.min(start, lines.size()) - 1; i >= 0; i--) {
            if (isPrompt(lines.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /// Whether a transcript line is a message of the conversation (a user or assistant turn, not bookkeeping)
    private boolean isMessage(String line) {
        try {
            JsonNode n = objectMapper.readTree(line);
            String type = n.path("type").asText(n.path("role").asText(""));
            return ("user".equals(type) || "assistant".equals(type)) && !n.path("isMeta").asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    /// Whether a transcript line is a prompt the user typed: a user message with text, not a tool result, nor a
    /// message the agent added itself (meta lines, compaction summaries, interruption notices, command output)
    boolean isPrompt(String line) {
        try {
            JsonNode n = objectMapper.readTree(line);
            String type = n.path("type").asText(n.path("role").asText(""));
            if (!"user".equals(type) || n.path("isMeta").asBoolean(false) || n.path("isCompactSummary").asBoolean(false)) {
                return false;
            }
            JsonNode content = n.has("message") ? n.path("message").path("content") : n.path("content");
            String text = null;
            if (content.isTextual()) {
                text = content.asText();
            } else if (content.isArray()) {
                for (JsonNode block : content) {
                    String blockType = block.path("type").asText("");
                    if ("tool_result".equals(blockType)) {
                        return false;
                    }
                    if (text == null && block.hasNonNull("text")) {
                        text = block.get("text").asText();
                    }
                }
            }
            if (text == null || text.isBlank()) {
                return false;
            }
            String t = text.stripLeading();
            return !t.startsWith("[Request interrupted") && !t.startsWith("<local-command") && !t.startsWith("Caveat:")
                    && !t.startsWith("<system-reminder>")
                    // /clear starts a session but asks nothing; other slash commands are prompts
                    && !t.startsWith("<command-name>/clear</command-name>");
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public Optional<OwnPart> ownPart(Long sessionId) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        Checkpoint checkpoint = session == null ? null : checkpointRepository.findById(session.getCheckpointId()).orElse(null);
        Optional<String> raw = session == null ? Optional.empty() : getContent(sessionId, "transcript");
        List<String> lines = raw.map(SessionServiceImpl::jsonLines).orElse(null);
        if (lines == null || checkpoint == null) {
            return Optional.empty();
        }
        TranscriptScope.Range range = checkpointRange(session, checkpoint);
        int start = range != null ? range.start() : 0;
        int end = range != null ? range.end() : lines.size();
        int prompt = promptBefore(lines, start, end);
        if (prompt < 0) {
            for (int i = start; i < end && prompt < 0; i++) {
                if (isPrompt(lines.get(i))) {
                    prompt = i;
                }
            }
        }
        NormalizedTranscriptDTO part = transcriptNormalizer.normalize(String.join("\n", lines.subList(start, end)));
        // Prompt lines are only recognized in Claude Code's format: for others (Codex...), the part's first prompt
        String preview = prompt >= 0 ? promptText(lines.get(prompt)) : firstPrompt(part);
        boolean promptsOnly = promptsOnly(part) && promptsOnly(transcriptNormalizer.normalize(raw.get()));

        // Files its tool calls edited: Entire's files_touched misses some (empty for some checkpoints)
        String root = part.getProjectRoot();
        java.util.Set<String> edited = new java.util.LinkedHashSet<>();
        if (part.getFileChanges() != null) {
            for (var change : part.getFileChanges()) {
                String path = repoRelative(change.getFile(), root);
                if (path != null) {
                    edited.add(path);
                }
            }
        }
        return Optional.of(new OwnPart(preview, List.copyOf(edited), promptsOnly, toolInputs(part)));
    }

    /// Tools that cannot change a file
    private static final java.util.Set<String> READ_TOOLS = java.util.Set.of("read", "grep", "glob", "ls");

    private static String toolInputs(NormalizedTranscriptDTO transcript) {
        StringBuilder inputs = new StringBuilder();
        if (transcript.getMessages() != null) {
            transcript.getMessages().stream()
                    .filter(m -> m.getTools() != null)
                    .flatMap(m -> m.getTools().stream())
                    .filter(t -> t.getInput() != null && t.getTool() != null && !READ_TOOLS.contains(t.getTool().toLowerCase()))
                    .forEach(t -> inputs.append(t.getInput()).append('\n'));
        }
        return inputs.toString();
    }

    private static String firstPrompt(NormalizedTranscriptDTO transcript) {
        return transcript.getMessages() == null ? null : transcript.getMessages().stream()
                .filter(m -> "user".equals(m.getRole()) && m.getText() != null && !m.getText().isBlank())
                .map(TranscriptMessageViewDTO::getText)
                .findFirst().orElse(null);
    }

    /// Whether a transcript holds prompts but no reply of the agent
    static boolean promptsOnly(NormalizedTranscriptDTO transcript) {
        List<TranscriptMessageViewDTO> messages = transcript.getMessages();
        return messages != null && !messages.isEmpty() && messages.stream().allMatch(m -> "user".equals(m.getRole()));
    }

    /// A tool's file path relative to the repository root; null for a file outside it (e.g. a scratch directory)
    private static String repoRelative(String path, String root) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String p = path.replace('\\', '/');
        if (p.startsWith("/") || p.matches("^[A-Za-z]:/.*")) {
            if (root == null || root.isBlank()) {
                return null;
            }
            String r = root.replace('\\', '/').replaceAll("/+$", "");
            return p.startsWith(r + "/") ? p.substring(r.length() + 1) : null;
        }
        return p.startsWith("./") ? p.substring(2) : p;
    }

    /// The complete text of a transcript's prompt line; null when it has none
    private String promptText(String line) {
        try {
            JsonNode n = objectMapper.readTree(line);
            return promptText(n.has("message") ? n.path("message").path("content") : n.path("content"));
        } catch (Exception e) {
            return null;
        }
    }

    /// The text of a prompt's content: a string, or blocks whose texts are joined (others, e.g. images, are skipped)
    static String promptText(JsonNode content) {
        List<String> texts = new java.util.ArrayList<>();
        if (content.isTextual()) {
            texts.add(content.asText());
        } else if (content.isArray()) {
            for (JsonNode block : content) {
                if (block.hasNonNull("text")) {
                    texts.add(block.get("text").asText());
                }
            }
        }
        String text = String.join("\n", texts).strip();
        return text.isEmpty() ? null : text;
    }

    /// Lines of a JSONL transcript; null when it is not one (a single JSON document, plain text...)
    private static List<String> jsonLines(String raw) {
        List<String> lines = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            if (!line.stripLeading().startsWith("{")) {
                return null;
            }
            lines.add(line);
        }
        return lines.size() > 1 ? lines : null;
    }

    /// This checkpoint's part of the session transcript, worked out from every checkpoint of the same session
    /// (see TranscriptScope); null when it cannot be (no session id, unreadable metadata)
    private TranscriptScope.Range checkpointRange(Session session, Checkpoint checkpoint) {
        if (session.getSessionId() == null || session.getSessionId().isBlank()) {
            return null;
        }
        Long repoId = checkpoint.getRepoId();
        List<Session> siblings = sessionRepository.findBySessionIdAndRepoId(session.getSessionId(), repoId);
        Map<Long, Checkpoint> checkpoints = new HashMap<>();
        checkpointRepository.findAllById(siblings.stream().map(Session::getCheckpointId).collect(Collectors.toSet()))
                .forEach(c -> checkpoints.put(c.getId(), c));
        Map<String, String> refs = gitReader.listCheckpointRefs(repoId);

        // Same checkpoints at the same revisions give the same parts: reuse them
        StringBuilder key = new StringBuilder(repoId + "|" + session.getSessionId());
        siblings.stream()
                .sorted(Comparator.comparing(Session::getId))
                .forEach(s -> {
                    Checkpoint c = checkpoints.get(s.getCheckpointId());
                    key.append('|').append(s.getId()).append('@').append(c == null ? "" : refs.get(c.getCheckpointId()));
                });
        Map<Long, TranscriptScope.Range> ranges = scopeCache.get(key.toString());
        if (ranges == null) {
            List<TranscriptScope.Snapshot> snapshots = new ArrayList<>();
            for (Session s : siblings) {
                Checkpoint c = checkpoints.get(s.getCheckpointId());
                String revision = c == null ? null : refs.get(c.getCheckpointId());
                if (revision == null) {
                    continue;
                }
                snapshot(repoId, revision, s).ifPresent(snapshots::add);
            }
            ranges = new HashMap<>();
            for (Map.Entry<String, TranscriptScope.Range> e : TranscriptScope.compute(snapshots).entrySet()) {
                ranges.put(Long.valueOf(e.getKey()), e.getValue());
            }
            if (scopeCache.size() > 200) {
                scopeCache.clear();
            }
            scopeCache.put(key.toString(), ranges);
        }
        return ranges.get(session.getId());
    }

    /// A session's copy of the transcript in one checkpoint: when it was saved, in which turn, the start Entire
    /// recorded, and the time of each line
    private Optional<TranscriptScope.Snapshot> snapshot(Long repoId, String revision, Session s) {
        String dir = s.getSessionIndex() + "/";
        Optional<String> meta = gitReader.getFileContent(repoId, revision, dir + "metadata.json");
        Optional<String> transcript = gitReader.getFileContent(repoId, revision, dir + "full.jsonl");
        if (meta.isEmpty() || transcript.isEmpty()) {
            return Optional.empty();
        }
        List<String> lines = jsonLines(transcript.get());
        if (lines == null) {
            return Optional.empty();
        }
        try {
            JsonNode m = objectMapper.readTree(meta.get());
            long createdAt = s.getSessionCreatedAt() != null ? s.getSessionCreatedAt()
                    : m.hasNonNull("created_at") ? Instant.parse(m.get("created_at").asText()).toEpochMilli() : 0L;
            String turnId = m.hasNonNull("turn_id") ? m.get("turn_id").asText() : null;
            Integer recorded = m.hasNonNull("checkpoint_transcript_start") ? m.get("checkpoint_transcript_start").asInt() : null;
            List<Long> times = new ArrayList<>(lines.size());
            for (String line : lines) {
                times.add(lineTime(line));
            }
            return Optional.of(new TranscriptScope.Snapshot(String.valueOf(s.getId()), createdAt, turnId, recorded, times));
        } catch (Exception e) {
            log.debug("Transcript scope: unreadable metadata for session {}: {}", s.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    /// Time of a transcript line (its top-level "timestamp" or "ts"), null when it has none
    private Long lineTime(String line) {
        try {
            JsonNode n = objectMapper.readTree(line);
            JsonNode t = n.hasNonNull("timestamp") ? n.get("timestamp") : n.get("ts");
            if (t == null || !t.isTextual()) {
                return null;
            }
            return Instant.parse(t.asText()).toEpochMilli();
        } catch (Exception e) {
            return null;
        }
    }

    /// The checkpoint's commits on its branch, oldest first (its work can be split over several commits);
    /// just its own commit when sync recorded none
    private List<String> branchCommits(Checkpoint checkpoint) {
        List<String> shas = checkpointCommitRepository.findByCheckpointId(checkpoint.getId()).stream()
                .filter(link -> Boolean.TRUE.equals(link.getOnBranch()))
                .sorted(Comparator.comparing(CheckpointCommit::getCommitTime, Comparator.nullsFirst(Long::compareTo)))
                .map(CheckpointCommit::getCommitSha)
                .toList();
        return shas.isEmpty() ? List.of(checkpoint.getCommitSha()) : shas;
    }
}

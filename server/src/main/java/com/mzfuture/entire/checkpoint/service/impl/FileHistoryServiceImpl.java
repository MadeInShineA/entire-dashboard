package com.mzfuture.entire.checkpoint.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mzfuture.entire.checkpoint.config.CheckpointSyncProperties;
import com.mzfuture.entire.checkpoint.dto.response.CheckpointDTO;
import com.mzfuture.entire.checkpoint.dto.response.FileHistoryDTO;
import com.mzfuture.entire.checkpoint.dto.response.FileListDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.mapper.SessionMapper;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.CheckpointService;
import com.mzfuture.entire.checkpoint.service.FileHistoryService;
import com.mzfuture.entire.common.exception.Errors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/// File-centric view: which AI sessions touched a file, and which checkpoint/session each current line comes from.
@Slf4j
@Service
public class FileHistoryServiceImpl implements FileHistoryService {

    /// Lines beyond this are not attributed (keeps responses small for generated / huge files)
    private static final int MAX_BLAME_LINES = 5000;

    /// A full or abbreviated commit SHA (rejects other revision syntax)
    private static final java.util.regex.Pattern COMMIT_SHA = java.util.regex.Pattern.compile("[0-9a-fA-F]{7,64}");

    private final CheckpointGitReader gitReader;
    private final CheckpointRepository checkpointRepository;
    private final SessionRepository sessionRepository;
    private final SessionMapper sessionMapper;
    private final CheckpointService checkpointService;
    private final CheckpointSyncProperties syncProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /// Rename maps by repo, branch head and the paths asked about (a head or sync change gives a new key)
    private final Map<String, Map<String, String>> renameCache = new java.util.concurrent.ConcurrentHashMap<>();

    public FileHistoryServiceImpl(CheckpointGitReader gitReader,
                                  CheckpointRepository checkpointRepository,
                                  SessionRepository sessionRepository,
                                  SessionMapper sessionMapper,
                                  CheckpointService checkpointService,
                                  CheckpointSyncProperties syncProperties) {
        this.gitReader = gitReader;
        this.checkpointRepository = checkpointRepository;
        this.sessionRepository = sessionRepository;
        this.sessionMapper = sessionMapper;
        this.checkpointService = checkpointService;
        this.syncProperties = syncProperties;
    }

    @Override
    public FileListDTO listFiles(Long repoId, String branch) {
        List<String> branches = contentBranches(repoId);
        String effectiveBranch = resolveBranch(branches, branch);

        Map<String, Set<Long>> sessionsByPath = new HashMap<>();
        for (Session s : sessionRepository.findAllByRepoId(repoId)) {
            for (String path : filesTouched(s)) {
                sessionsByPath.computeIfAbsent(path, p -> new HashSet<>()).add(s.getId());
            }
        }

        CheckpointGitReader.BranchFiles head = effectiveBranch != null
                ? gitReader.listFiles(repoId, effectiveBranch)
                : new CheckpointGitReader.BranchFiles(List.of(), Set.of());
        // Files moved since a session touched them count under their current path, once
        Set<String> headFiles = new HashSet<>(head.files());
        Map<String, String> renames = renamesToHead(repoId, effectiveBranch, missingPaths(sessionsByPath.keySet(), head));
        renames.forEach((oldPath, newPath) -> {
            Set<Long> moved = sessionsByPath.remove(oldPath);
            if (moved != null) {
                sessionsByPath.computeIfAbsent(newPath, p -> new HashSet<>()).addAll(moved);
            }
        });

        Map<String, FileListDTO.FileEntryDTO> entries = new TreeMap<>();
        for (String path : head.files()) {
            entries.put(path, entry(path, sessionsByPath.getOrDefault(path, Set.of()).size(), true));
        }
        // Files touched by sessions and deleted since: still useful to see which sessions touched them.
        // Submodule paths are not files (sessions list them when a submodule pointer changes).
        sessionsByPath.forEach((path, ids) -> {
            if (!head.submodules().contains(path) && !headFiles.contains(path)) {
                entries.put(path, entry(path, ids.size(), false));
            }
        });

        FileListDTO dto = new FileListDTO();
        dto.setBranches(branches);
        dto.setBranch(effectiveBranch);
        dto.setFiles(new ArrayList<>(entries.values()));
        dto.setMoved(new TreeMap<>(renames));
        return dto;
    }

    @Override
    public FileHistoryDTO getFileHistory(Long repoId, String branch, String path, String at) {
        if (path == null || path.isBlank()) {
            throw Errors.BAD_REQUEST.toException("path is required");
        }
        String atCommit = at == null || at.isBlank() ? null : at.trim();
        if (atCommit != null && !COMMIT_SHA.matcher(atCommit).matches()) {
            throw Errors.BAD_REQUEST.toException("at must be a commit SHA");
        }
        String effectiveBranch = resolveBranch(contentBranches(repoId), branch);

        FileHistoryDTO dto = new FileHistoryDTO();
        dto.setPath(path);
        dto.setBranch(effectiveBranch);
        dto.setAt(atCommit);
        dto.setLines(new ArrayList<>());

        // 1) Sessions whose files_touched lists the file, under this path or one it was moved from
        List<Session> repoSessions = sessionRepository.findAllByRepoId(repoId);
        Set<String> aliases = new HashSet<>(Set.of(path));
        if (effectiveBranch != null) {
            CheckpointGitReader.BranchFiles head = gitReader.listFiles(repoId, effectiveBranch);
            if (head.files().contains(path)) {
                Set<String> touched = new HashSet<>();
                repoSessions.forEach(s -> touched.addAll(filesTouched(s)));
                renamesToHead(repoId, effectiveBranch, missingPaths(touched, head)).forEach((oldPath, newPath) -> {
                    if (newPath.equals(path)) {
                        aliases.add(oldPath);
                    }
                });
            }
        }
        Map<Long, List<Session>> sessionsByCheckpoint = repoSessions.stream()
                .sorted(Comparator.comparing(Session::getSessionIndex, Comparator.nullsFirst(Integer::compareTo)))
                .collect(Collectors.groupingBy(Session::getCheckpointId, LinkedHashMap::new, Collectors.toList()));
        Set<Long> touchingSessionIds = new HashSet<>();
        for (Session s : repoSessions) {
            if (filesTouched(s).stream().anyMatch(aliases::contains)) {
                touchingSessionIds.add(s.getId());
            }
        }

        // 2) Line-by-line attribution of the branch head, or of the requested commit
        CheckpointGitReader.BlameData blame;
        dto.setVersionPath(path);
        if (atCommit != null) {
            blame = gitReader.blameAtCommit(repoId, atCommit, path, MAX_BLAME_LINES).orElse(null);
            // Before a move the file had one of its old paths
            for (String oldPath : aliases) {
                if (blame != null) {
                    break;
                }
                if (!oldPath.equals(path)) {
                    blame = gitReader.blameAtCommit(repoId, atCommit, oldPath, MAX_BLAME_LINES).orElse(null);
                    if (blame != null) {
                        dto.setVersionPath(oldPath);
                    }
                }
            }
        } else {
            blame = effectiveBranch == null ? null
                    : gitReader.blame(repoId, effectiveBranch, path, MAX_BLAME_LINES).orElse(null);
        }
        Map<String, Checkpoint> checkpointByCommit = new HashMap<>();
        if (blame != null) {
            dto.setExistsAtHead(true);
            dto.setHeadSha(blame.headSha());
            dto.setBinary(blame.binary());
            dto.setTruncated(blame.truncated());
            Set<String> shas = blame.lines().stream().map(CheckpointGitReader.BlameLine::commitSha)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            if (!shas.isEmpty()) {
                for (Checkpoint c : checkpointRepository.findByRepoIdAndCommitShaIn(repoId, shas)) {
                    checkpointByCommit.put(c.getCommitSha(), c);
                }
            }
            // Commits whose SHA is not the one recorded for the checkpoint but that carry its
            // Entire-Checkpoint trailer: squash merges, rebases, cherry-picks
            Map<String, String> trailerBySha = new HashMap<>();
            for (CheckpointGitReader.BlameLine bl : blame.lines()) {
                if (bl.commitSha() != null && bl.checkpointTrailer() != null && !checkpointByCommit.containsKey(bl.commitSha())) {
                    trailerBySha.put(bl.commitSha(), bl.checkpointTrailer());
                }
            }
            if (!trailerBySha.isEmpty()) {
                Map<String, Checkpoint> byCheckpointId = new HashMap<>();
                for (Checkpoint c : checkpointRepository.findByRepoIdAndCheckpointIdIn(repoId, new HashSet<>(trailerBySha.values()))) {
                    byCheckpointId.put(c.getCheckpointId(), c);
                }
                trailerBySha.forEach((sha, id) -> {
                    Checkpoint c = byCheckpointId.get(id);
                    if (c != null) {
                        checkpointByCommit.put(sha, c);
                    }
                });
            }
        }

        // For each blamed checkpoint, the session the lines are attributed to:
        // the last session that lists the file, else the last session of the checkpoint.
        Map<Long, Session> attributedSession = new HashMap<>();
        for (Checkpoint c : checkpointByCommit.values()) {
            List<Session> sessions = sessionsByCheckpoint.getOrDefault(c.getId(), List.of());
            Session pick = null;
            for (Session s : sessions) {
                if (touchingSessionIds.contains(s.getId())) {
                    pick = s;
                }
            }
            if (pick == null && !sessions.isEmpty()) {
                pick = sessions.get(sessions.size() - 1);
            }
            if (pick != null) {
                attributedSession.put(c.getId(), pick);
            }
        }

        // Key: session id, or -checkpointId when a checkpoint has no session
        Map<Long, Integer> linesPerKey = new HashMap<>();
        int checkpointLines = 0;
        if (blame != null) {
            int n = 1;
            for (CheckpointGitReader.BlameLine bl : blame.lines()) {
                FileHistoryDTO.FileLineDTO line = new FileHistoryDTO.FileLineDTO();
                line.setNumber(n++);
                line.setContent(bl.content());
                line.setCommitSha(bl.commitSha());
                line.setAuthorName(bl.authorName());
                line.setCommitTime(bl.commitTime());
                Checkpoint c = bl.commitSha() != null ? checkpointByCommit.get(bl.commitSha()) : null;
                if (c != null) {
                    checkpointLines++;
                    line.setCheckpointId(c.getId());
                    Session s = attributedSession.get(c.getId());
                    line.setSessionId(s != null ? s.getId() : null);
                    linesPerKey.merge(s != null ? s.getId() : -c.getId(), 1, Integer::sum);
                }
                dto.getLines().add(line);
            }
            dto.setTotalLines(blame.lines().size());
        }
        dto.setCheckpointLines(checkpointLines);

        // 3) Session list = sessions listing the file ∪ sessions/checkpoints that own current lines
        Set<Long> checkpointIds = new HashSet<>(checkpointByCommit.values().stream().map(Checkpoint::getId).toList());
        for (Session s : repoSessions) {
            if (touchingSessionIds.contains(s.getId())) {
                checkpointIds.add(s.getCheckpointId());
            }
        }
        Map<Long, CheckpointDTO> checkpointDtos = checkpointService
                .toDTOs(checkpointRepository.findAllById(checkpointIds)).stream()
                .collect(Collectors.toMap(CheckpointDTO::getId, c -> c));

        List<FileHistoryDTO.FileSessionDTO> rows = new ArrayList<>();
        for (Long checkpointId : checkpointIds) {
            CheckpointDTO cdto = checkpointDtos.get(checkpointId);
            if (cdto == null) {
                continue;
            }
            List<Session> sessions = sessionsByCheckpoint.getOrDefault(checkpointId, List.of());
            Session attributed = attributedSession.get(checkpointId);
            boolean anyRow = false;
            for (Session s : sessions) {
                boolean touched = touchingSessionIds.contains(s.getId());
                if (!touched && s != attributed) {
                    continue;
                }
                rows.add(row(cdto, s, touched, linesPerKey.getOrDefault(s.getId(), 0)));
                anyRow = true;
            }
            if (!anyRow) {
                rows.add(row(cdto, null, false, linesPerKey.getOrDefault(-checkpointId, 0)));
            }
        }
        rows.sort(Comparator.comparing((FileHistoryDTO.FileSessionDTO r) -> r.getCheckpoint().getCommitTime()).reversed()
                .thenComparing(r -> r.getSession() != null ? r.getSession().getSessionIndex() : 0));
        dto.setSessions(rows);
        return dto;
    }

    private FileHistoryDTO.FileSessionDTO row(CheckpointDTO checkpoint, Session session, boolean touched, int currentLines) {
        FileHistoryDTO.FileSessionDTO r = new FileHistoryDTO.FileSessionDTO();
        r.setCheckpoint(checkpoint);
        r.setSession(session != null ? sessionMapper.toDTO(session) : null);
        r.setTouchedFile(touched);
        r.setCurrentLines(currentLines);
        return r;
    }

    /// Paths sessions touched that are neither a file nor a submodule at the head
    private static Set<String> missingPaths(Set<String> touched, CheckpointGitReader.BranchFiles head) {
        Set<String> headFiles = new HashSet<>(head.files());
        Set<String> missing = new HashSet<>();
        for (String p : touched) {
            if (!headFiles.contains(p) && !head.submodules().contains(p)) {
                missing.add(p);
            }
        }
        return missing;
    }

    /// Old path -> current path for the given paths that were moved (cached per branch head)
    private Map<String, String> renamesToHead(Long repoId, String branch, Set<String> missing) {
        if (branch == null || missing.isEmpty()) {
            return Map.of();
        }
        String headSha = gitReader.resolveBranchCommitSha(repoId, branch).orElse(null);
        if (headSha == null) {
            return Map.of();
        }
        String key = repoId + "|" + branch + "|" + headSha + "|" + String.join("\n", new java.util.TreeSet<>(missing));
        if (renameCache.size() > 100) {
            renameCache.clear();
        }
        return renameCache.computeIfAbsent(key, k -> gitReader.findRenamesToHead(repoId, branch, missing));
    }

    private static FileListDTO.FileEntryDTO entry(String path, int sessionCount, boolean existsAtHead) {
        FileListDTO.FileEntryDTO e = new FileListDTO.FileEntryDTO();
        e.setPath(path);
        e.setSessionCount(sessionCount);
        e.setExistsAtHead(existsAtHead);
        return e;
    }

    private List<String> contentBranches(Long repoId) {
        String metadataBranch = syncProperties.getBranch();
        return gitReader.listLocalBranchNames(repoId).stream()
                .filter(b -> !b.equals(metadataBranch))
                .toList();
    }

    /// Requested branch if it exists locally, else main, else master, else the first one
    private static String resolveBranch(List<String> branches, String requested) {
        if (requested != null && branches.contains(requested)) {
            return requested;
        }
        for (String preferred : List.of("main", "master")) {
            if (branches.contains(preferred)) {
                return preferred;
            }
        }
        return branches.isEmpty() ? null : branches.get(0);
    }

    private List<String> filesTouched(Session s) {
        String json = s.getFilesTouchedJson();
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            log.debug("Bad files_touched_json for session {}: {}", s.getId(), e.getMessage());
            return Collections.emptyList();
        }
    }
}

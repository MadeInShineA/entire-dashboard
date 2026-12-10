package com.mzfuture.entire.checkpoint.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mzfuture.entire.checkpoint.dto.response.CheckpointDTO;
import com.mzfuture.entire.checkpoint.dto.response.FileHistoryDTO;
import com.mzfuture.entire.checkpoint.dto.response.FileListDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.mapper.SessionMapper;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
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
import java.util.Optional;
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
    private final CheckpointCommitRepository checkpointCommitRepository;
    private final SessionRepository sessionRepository;
    private final SessionMapper sessionMapper;
    private final CheckpointService checkpointService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /// Rename maps by repo, branch head and the paths asked about (a head or sync change gives a new key)
    private final Map<String, Map<String, String>> renameCache = new java.util.concurrent.ConcurrentHashMap<>();

    public FileHistoryServiceImpl(CheckpointGitReader gitReader,
                                  CheckpointRepository checkpointRepository,
                                  CheckpointCommitRepository checkpointCommitRepository,
                                  SessionRepository sessionRepository,
                                  SessionMapper sessionMapper,
                                  CheckpointService checkpointService) {
        this.gitReader = gitReader;
        this.checkpointRepository = checkpointRepository;
        this.checkpointCommitRepository = checkpointCommitRepository;
        this.sessionRepository = sessionRepository;
        this.sessionMapper = sessionMapper;
        this.checkpointService = checkpointService;
    }

    @Override
    public FileListDTO listFiles(Long repoId, String branch) {
        List<String> branches = contentBranches(repoId);
        String effectiveBranch = resolveBranch(branches, branch);

        Map<String, Set<Session>> sessionsByPath = new HashMap<>();
        for (Session s : sessionRepository.findAllByRepoId(repoId)) {
            for (String path : filesTouched(s)) {
                sessionsByPath.computeIfAbsent(path, p -> new HashSet<>()).add(s);
            }
        }

        CheckpointGitReader.BranchFiles head = effectiveBranch != null
                ? gitReader.listFiles(repoId, effectiveBranch)
                : new CheckpointGitReader.BranchFiles(List.of(), Set.of());
        // Files moved since a session touched them count under their current path, once
        Set<String> headFiles = new HashSet<>(head.files());
        Map<String, String> renames = renamesToHead(repoId, effectiveBranch, missingPaths(sessionsByPath.keySet(), head));
        renames.forEach((oldPath, newPath) -> {
            Set<Session> moved = sessionsByPath.remove(oldPath);
            if (moved != null) {
                sessionsByPath.computeIfAbsent(newPath, p -> new HashSet<>()).addAll(moved);
            }
        });

        Map<String, FileListDTO.FileEntryDTO> entries = new TreeMap<>();
        for (String path : head.files()) {
            entries.put(path, entry(path, sessionsByPath.getOrDefault(path, Set.of()), true));
        }
        // Files touched by sessions and deleted since: still useful to see which sessions touched them.
        // Submodule paths are not files (sessions list them when a submodule pointer changes).
        sessionsByPath.forEach((path, sessions) -> {
            if (!head.submodules().contains(path) && !headFiles.contains(path)) {
                entries.put(path, entry(path, sessions, false));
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
        // Checkpoint each blamed commit is credited to. A commit can carry several checkpoints (squashed or
        // regrouped commits, squash merges); git cannot tell which of them wrote a given line, so the line goes to
        // the latest of those whose sessions touched the file, and the others are listed with it.
        Map<String, Checkpoint> checkpointByCommit = new HashMap<>();
        Map<String, List<Checkpoint>> sharedByCommit = new HashMap<>();
        // Each line as it was in the original commits: differs from the blame for lines of a squash merge
        List<CheckpointGitReader.BlameLine> origins = blame == null ? List.of() : originalLines(repoId, blame.lines());
        if (blame != null) {
            dto.setExistsAtHead(true);
            dto.setHeadSha(blame.headSha());
            dto.setBinary(blame.binary());
            dto.setTruncated(blame.truncated());
            Map<String, List<String>> trailersBySha = new HashMap<>();
            for (CheckpointGitReader.BlameLine bl : origins) {
                if (bl.commitSha() != null) {
                    trailersBySha.putIfAbsent(bl.commitSha(), bl.checkpointIds());
                }
            }
            Map<String, Map<Long, Checkpoint>> candidates = checkpointsByCommit(repoId, trailersBySha);
            Map<Long, Long> recency = new HashMap<>();
            for (Session s : repoSessions) {
                if (s.getSessionCreatedAt() != null) {
                    recency.merge(s.getCheckpointId(), s.getSessionCreatedAt(), Math::max);
                }
            }
            Set<Long> touchingCheckpointIds = new HashSet<>();
            for (Session s : repoSessions) {
                if (touchingSessionIds.contains(s.getId())) {
                    touchingCheckpointIds.add(s.getCheckpointId());
                }
            }
            candidates.forEach((sha, byId) -> {
                List<Checkpoint> pool = byId.values().stream().filter(c -> touchingCheckpointIds.contains(c.getId())).toList();
                if (pool.isEmpty()) {
                    pool = List.copyOf(byId.values());
                }
                List<Checkpoint> ordered = pool.stream()
                        .sorted(Comparator.comparing((Checkpoint c) -> recency.getOrDefault(c.getId(), 0L))
                                .thenComparing(Checkpoint::getCheckpointId)
                                .reversed())
                        .toList();
                checkpointByCommit.put(sha, ordered.get(0));
                if (ordered.size() > 1) {
                    sharedByCommit.put(sha, ordered.subList(1, ordered.size()));
                }
            });
        }

        // For each blamed checkpoint, the session the lines are attributed to:
        // the last session that lists the file, else the last session of the checkpoint.
        Map<Long, Session> attributedSession = new HashMap<>();
        List<Checkpoint> blamed = new ArrayList<>(checkpointByCommit.values());
        sharedByCommit.values().forEach(blamed::addAll);
        for (Checkpoint c : blamed) {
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
                String originSha = origins.get(line.getNumber() - 1).commitSha();
                line.setOriginalCommitSha(java.util.Objects.equals(originSha, bl.commitSha()) ? null : originSha);
                Checkpoint c = originSha != null ? checkpointByCommit.get(originSha) : null;
                if (c != null) {
                    checkpointLines++;
                    line.setCheckpointId(c.getId());
                    line.setSharedCheckpointIds(sharedByCommit.getOrDefault(originSha, List.of()).stream()
                            .map(Checkpoint::getId).toList());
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
        sharedByCommit.values().forEach(shared -> shared.forEach(c -> checkpointIds.add(c.getId())));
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
        rows.sort(Comparator.comparing((FileHistoryDTO.FileSessionDTO r) -> r.getCheckpoint().getCommitTime())
                // Checkpoints of a squashed commit share its time: their ids (ULID) give the order they were made in
                .thenComparing(r -> r.getCheckpoint().getCheckpointId()).reversed()
                .thenComparing(r -> r.getSession() != null ? r.getSession().getSessionIndex() : 0));
        dto.setSessions(rows);
        return dto;
    }

    /// Traces the lines of squash merges back to the commits of their pull request: the pull request ended with the same
    /// files, so each line is at the same place there. The line can turn out to be older than the pull request, possibly
    /// from another squash merge, which is then traced too. Other lines are returned as they are.
    private List<CheckpointGitReader.BlameLine> originalLines(Long repoId, List<CheckpointGitReader.BlameLine> lines) {
        Map<String, Optional<CheckpointGitReader.SquashedPullRequest>> pullRequests = new HashMap<>();
        Map<String, List<CheckpointGitReader.BlameLine>> blames = new HashMap<>();
        List<CheckpointGitReader.BlameLine> result = new ArrayList<>(lines.size());
        for (CheckpointGitReader.BlameLine line : lines) {
            CheckpointGitReader.BlameLine current = line;
            // A pull request's history never contains its own squash merge, so this ends
            while (current.commitSha() != null) {
                CheckpointGitReader.SquashedPullRequest pr = pullRequests.computeIfAbsent(current.commitSha(),
                        sha -> gitReader.findSquashedPullRequest(repoId, sha)).orElse(null);
                if (pr == null) {
                    break;
                }
                String path = current.sourcePath();
                List<CheckpointGitReader.BlameLine> there = blames.computeIfAbsent(pr.headSha() + ":" + path,
                        k -> gitReader.blameAtCommit(repoId, pr.headSha(), path, Integer.MAX_VALUE)
                                .map(CheckpointGitReader.BlameData::lines).orElse(List.of()));
                if (current.sourceLine() >= there.size()) {
                    break;
                }
                current = there.get(current.sourceLine());
            }
            result.add(current);
        }
        return result;
    }

    /// Checkpoints linked to each commit: recorded by sync (every one, a commit can carry several), else named by
    /// the commit's Entire-Checkpoint trailers (commits made or rewritten since the last sync)
    /// @param trailersBySha the commits, each with its trailer checkpoint ids
    private Map<String, Map<Long, Checkpoint>> checkpointsByCommit(Long repoId, Map<String, List<String>> trailersBySha) {
        Map<String, Map<Long, Checkpoint>> result = new HashMap<>();
        if (trailersBySha.isEmpty()) {
            return result;
        }
        Map<String, Set<Long>> linkedIdsBySha = new HashMap<>();
        for (CheckpointCommit link : checkpointCommitRepository.findByRepoIdAndCommitShaIn(repoId, trailersBySha.keySet())) {
            linkedIdsBySha.computeIfAbsent(link.getCommitSha(), k -> new HashSet<>()).add(link.getCheckpointId());
        }
        Set<Long> linkedIds = new HashSet<>();
        linkedIdsBySha.values().forEach(linkedIds::addAll);
        Map<Long, Checkpoint> byId = new HashMap<>();
        checkpointRepository.findAllById(linkedIds).forEach(c -> byId.put(c.getId(), c));
        linkedIdsBySha.forEach((sha, ids) -> ids.forEach(id -> {
            Checkpoint c = byId.get(id);
            if (c != null) {
                result.computeIfAbsent(sha, k -> new LinkedHashMap<>()).put(c.getId(), c);
            }
        }));
        // Checkpoints synced before commit links were recorded only have their own commit SHA
        for (Checkpoint c : checkpointRepository.findByRepoIdAndCommitShaIn(repoId, trailersBySha.keySet())) {
            result.computeIfAbsent(c.getCommitSha(), k -> new LinkedHashMap<>()).put(c.getId(), c);
        }
        Set<String> trailerIds = new HashSet<>();
        trailersBySha.values().forEach(trailerIds::addAll);
        if (!trailerIds.isEmpty()) {
            Map<String, Checkpoint> byCheckpointId = new HashMap<>();
            for (Checkpoint c : checkpointRepository.findByRepoIdAndCheckpointIdIn(repoId, trailerIds)) {
                byCheckpointId.put(c.getCheckpointId(), c);
            }
            trailersBySha.forEach((sha, ids) -> ids.forEach(id -> {
                Checkpoint c = byCheckpointId.get(id);
                if (c != null) {
                    result.computeIfAbsent(sha, k -> new LinkedHashMap<>()).put(c.getId(), c);
                }
            }));
        }
        return result;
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

    private static FileListDTO.FileEntryDTO entry(String path, Set<Session> sessions, boolean existsAtHead) {
        FileListDTO.FileEntryDTO e = new FileListDTO.FileEntryDTO();
        e.setPath(path);
        e.setSessionCount((int) sessions.stream()
                .map(s -> s.getSessionId() != null ? s.getSessionId() : "save-" + s.getId()).distinct().count());
        e.setCheckpointCount((int) sessions.stream().map(Session::getCheckpointId).distinct().count());
        e.setExistsAtHead(existsAtHead);
        return e;
    }

    private List<String> contentBranches(Long repoId) {
        // A clone made by an earlier version may still have the legacy checkpoint branch until its next sync
        return gitReader.listLocalBranchNames(repoId).stream()
                .filter(b -> !b.equals(CheckpointGitReader.LEGACY_METADATA_BRANCH))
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

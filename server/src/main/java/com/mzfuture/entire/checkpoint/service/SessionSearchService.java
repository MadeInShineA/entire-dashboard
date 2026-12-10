package com.mzfuture.entire.checkpoint.service;

import com.mzfuture.entire.checkpoint.dto.request.CheckpointFilterParams;
import com.mzfuture.entire.checkpoint.dto.response.SessionSummaryDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.git.CommitLineSplitter;
import com.mzfuture.entire.checkpoint.parser.FilesTouched;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointFilterRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.common.exception.Errors;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import com.mzfuture.entire.gitsync.adapter.GitPlatformAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/// Lists agent sessions as a whole (Sessions page): Entire saves a session once per checkpoint made in it
@Service
@RequiredArgsConstructor
public class SessionSearchService {

    private final CheckpointFilterRepository filterRepository;
    private final SessionRepository sessionRepository;
    private final CheckpointRepository checkpointRepository;
    private final CheckpointCommitRepository checkpointCommitRepository;
    private final RepoRepository repoRepository;
    private final CheckpointService checkpointService;
    private final CheckpointGitReader gitReader;
    private final List<GitPlatformAdapter> platformAdapters;

    /// Sessions with at least one checkpoint matching the filters, latest commit first. Each is returned complete,
    /// including its checkpoints that do not match.
    public Page<SessionSummaryDTO> search(CheckpointFilterParams params, Pageable pageable) {
        List<CheckpointFilterRepository.SessionKey> keys = filterRepository.findSessionKeys(params);
        List<SessionSummaryDTO> rows = keys.stream()
                .skip(pageable.getOffset())
                .limit(pageable.getPageSize())
                .map(key -> summarize(key, false))
                .toList();
        return new PageImpl<>(rows, pageable, keys.size());
    }

    /// One agent session of a repository, with its prompts and files
    public SessionSummaryDTO get(Long repoId, String sessionId) {
        return summarize(new CheckpointFilterRepository.SessionKey(sessionId, repoId), true);
    }

    private SessionSummaryDTO summarize(CheckpointFilterRepository.SessionKey key, boolean withDetails) {
        List<Session> saves = sessionRepository.findBySessionIdAndRepoId(key.sessionId(), key.repoId());
        if (saves.isEmpty()) {
            throw Errors.NOT_FOUND.toException("Session not found: " + key.sessionId());
        }
        // Checkpoints of a squashed commit share its time: their ids (ULID) then give the order they were made in
        List<Checkpoint> checkpoints = checkpointRepository
                .findAllById(saves.stream().map(Session::getCheckpointId).distinct().toList()).stream()
                .sorted(Comparator.comparing(Checkpoint::getCommitTime, Comparator.nullsFirst(Long::compareTo))
                        .thenComparing(Checkpoint::getCheckpointId))
                .toList();
        Map<Long, List<Session>> savesByCheckpoint = saves.stream().collect(Collectors.groupingBy(Session::getCheckpointId));
        List<Session> ordered = checkpoints.stream().flatMap(c -> savesByCheckpoint.get(c.getId()).stream()).toList();
        Repo repo = repoRepository.findById(key.repoId()).orElse(null);

        SessionSummaryDTO dto = new SessionSummaryDTO();
        dto.setSessionId(key.sessionId());
        dto.setRepoId(key.repoId());
        dto.setRepoName(repo != null ? repo.getName() : null);
        dto.setPrompt(first(ordered, Session::getPromptPreview));
        dto.setPromptsOnly(ordered.stream().allMatch(s -> Boolean.TRUE.equals(s.getPromptsOnly())));
        dto.setAgent(first(ordered, Session::getAgent));
        dto.setModel(first(ordered, Session::getModel));
        dto.setAuthors(distinct(checkpoints, Checkpoint::getCommitAuthorName));
        dto.setBranches(distinct(checkpoints, Checkpoint::getBranch));
        dto.setLastCommitTime(checkpoints.get(checkpoints.size() - 1).getCommitTime());
        dto.setFilesTouched((int) ordered.stream()
                .flatMap(s -> FilesTouched.parse(s.getFilesTouchedJson()).stream()).distinct().count());
        dto.setTokenUsage(ordered.stream().mapToLong(s -> orZero(s.getInputTokens()) + orZero(s.getOutputTokens())).sum());
        dto.setAdditions((int) checkpoints.stream().mapToLong(c -> orZero(c.getAdditions())).sum());
        dto.setDeletions((int) checkpoints.stream().mapToLong(c -> orZero(c.getDeletions())).sum());
        dto.setCheckpoints(checkpointService.toDTOs(checkpoints));
        dto.setCommits(commits(checkpoints, savesByCheckpoint, repo));
        if (withDetails) {
            dto.setPrompts(ordered.stream()
                    .map(s -> new SessionSummaryDTO.Prompt(s.getCheckpointId(), s.getId(), s.getPromptPreview()))
                    .toList());
            dto.setFiles(files(key.repoId(), ordered, dto.getCommits()));
        }
        return dto;
    }

    /// The files the session touched, with the lines its commits changed in them. In a commit shared with other
    /// checkpoints, the session gets its checkpoints' share of each file (see CommitLineSplitter).
    /// @param saves the session in each of its checkpoints, oldest first
    /// @param commits the session's commits, latest first
    private List<SessionSummaryDTO.TouchedFile> files(Long repoId, List<Session> saves, List<SessionSummaryDTO.Commit> commits) {
        Map<String, Long> lastCheckpoint = new TreeMap<>();
        saves.forEach(s -> FilesTouched.parse(s.getFilesTouchedJson()).forEach(path -> lastCheckpoint.put(path, s.getCheckpointId())));

        // Squash merges: the commits they absorbed, which tell whose lines are whose
        Map<String, List<String>> originalsBySha = new HashMap<>();
        commits.forEach(c -> gitReader.findSquashedPullRequest(repoId, c.getSha()).ifPresent(pr ->
                originalsBySha.put(c.getSha(), pr.commits().stream().map(CheckpointGitReader.CommitInfo::commitSha).toList())));
        List<String> shas = new ArrayList<>(commits.stream().map(SessionSummaryDTO.Commit::getSha).toList());
        originalsBySha.values().forEach(shas::addAll);

        Map<String, List<String>> sharersBySha = new HashMap<>();
        Set<Long> sharerIds = new HashSet<>();
        if (!commits.isEmpty()) {
            checkpointCommitRepository.findByRepoIdAndCommitShaIn(repoId, shas)
                    .stream().sorted(Comparator.comparing(CheckpointCommit::getCheckpointId))
                    .forEach(link -> {
                        sharersBySha.computeIfAbsent(link.getCommitSha(), k -> new ArrayList<>()).add(link.getCheckpointId().toString());
                        sharerIds.add(link.getCheckpointId());
                    });
        }
        Map<String, Set<String>> touched = new HashMap<>();
        if (!sharerIds.isEmpty()) {
            sessionRepository.findByCheckpointIdIn(sharerIds).forEach(s -> touched
                    .computeIfAbsent(s.getCheckpointId().toString(), k -> new HashSet<>())
                    .addAll(FilesTouched.parse(s.getFilesTouchedJson())));
        }

        Map<String, int[]> lines = new HashMap<>();
        for (SessionSummaryDTO.Commit commit : commits) {
            List<String> own = commit.getShares().stream().map(share -> share.checkpointId().toString()).toList();
            List<String> sharers = sharersBySha.getOrDefault(commit.getSha(), own);
            List<CommitLineSplitter.Original> originals = originalsBySha.getOrDefault(commit.getSha(), List.of()).stream()
                    .map(sha -> new CommitLineSplitter.Original(gitReader.getCommitFileLineStats(repoId, sha).orElse(Map.of()),
                            sharersBySha.getOrDefault(sha, List.of())))
                    .toList();
            gitReader.getCommitFileLineStats(repoId, commit.getSha()).orElse(Map.of()).forEach((path, stats) -> {
                if (!lastCheckpoint.containsKey(path)) {
                    return;
                }
                int[] total = lines.computeIfAbsent(path, k -> new int[2]);
                Map<String, CheckpointGitReader.LineStats> shares = originals.isEmpty()
                        ? CommitLineSplitter.split(Map.of(path, stats), sharers, touched)
                        : CommitLineSplitter.splitSquash(Map.of(path, stats), sharers, touched, originals);
                shares.forEach((id, share) -> {
                    if (own.contains(id)) {
                        total[0] += share.additions();
                        total[1] += share.deletions();
                    }
                });
            });
        }
        return lastCheckpoint.entrySet().stream()
                .map(e -> {
                    int[] total = lines.getOrDefault(e.getKey(), new int[2]);
                    return new SessionSummaryDTO.TouchedFile(e.getKey(), total[0], total[1], e.getValue());
                })
                .toList();
    }

    /// The commits of the checkpoints on their branch, latest first
    private List<SessionSummaryDTO.Commit> commits(List<Checkpoint> checkpoints,
                                                   Map<Long, List<Session>> savesByCheckpoint, Repo repo) {
        Map<Long, List<CheckpointCommit>> linksByCheckpoint = checkpointCommitRepository
                .findByCheckpointIdIn(checkpoints.stream().map(Checkpoint::getId).toList()).stream()
                .filter(link -> Boolean.TRUE.equals(link.getOnBranch()))
                .collect(Collectors.groupingBy(CheckpointCommit::getCheckpointId));
        Map<String, SessionSummaryDTO.Commit> bySha = new LinkedHashMap<>();
        for (Checkpoint c : checkpoints) {
            List<CheckpointCommit> links = linksByCheckpoint.get(c.getId());
            Long saveId = savesByCheckpoint.get(c.getId()).get(0).getId();
            if (links != null) {
                links.forEach(link -> bySha.computeIfAbsent(link.getCommitSha(), sha -> commit(sha, link.getCommitTime(), c, repo))
                        .getShares().add(new SessionSummaryDTO.Share(c.getId(), saveId, link.getAdditions(), link.getDeletions())));
            } else if (c.getCommitSha() != null) {
                // Stored before commit links were recorded: only its main commit is known
                bySha.computeIfAbsent(c.getCommitSha(), sha -> commit(sha, c.getCommitTime(), c, repo))
                        .getShares().add(new SessionSummaryDTO.Share(c.getId(), saveId, c.getAdditions(), c.getDeletions()));
            }
        }
        return bySha.values().stream()
                .sorted(Comparator.comparing(SessionSummaryDTO.Commit::getCommitTime,
                        Comparator.nullsFirst(Long::compareTo)).reversed())
                .toList();
    }

    private SessionSummaryDTO.Commit commit(String sha, Long time, Checkpoint checkpoint, Repo repo) {
        SessionSummaryDTO.Commit dto = new SessionSummaryDTO.Commit();
        dto.setSha(sha);
        dto.setCommitTime(time);
        // A checkpoint only stores the message of its main commit
        dto.setMessage(sha.equals(checkpoint.getCommitSha())
                ? checkpoint.getCommitMessage()
                : gitReader.getCommitInfo(checkpoint.getRepoId(), sha).map(CheckpointGitReader.CommitInfo::fullMessage).orElse(null));
        if (repo != null) {
            platformAdapters.stream().filter(a -> a.getPlatform() == repo.getPlatform()).findFirst()
                    .ifPresent(a -> dto.setCommitUrl(a.buildCommitUrl(repo.getWebUrl(), sha)));
        }
        dto.setShares(new ArrayList<>());
        return dto;
    }

    private static <T> String first(List<T> items, Function<T, String> field) {
        return items.stream().map(field).filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
    }

    private static <T> List<String> distinct(List<T> items, Function<T, String> field) {
        return items.stream().map(field).filter(Objects::nonNull).distinct().toList();
    }

    private static long orZero(Number n) {
        return n == null ? 0 : n.longValue();
    }
}

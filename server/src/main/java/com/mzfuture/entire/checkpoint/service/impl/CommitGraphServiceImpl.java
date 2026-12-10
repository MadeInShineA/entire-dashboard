package com.mzfuture.entire.checkpoint.service.impl;

import com.mzfuture.entire.checkpoint.dto.response.CheckpointDTO;
import com.mzfuture.entire.checkpoint.dto.response.CommitGraphDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.git.CheckpointTrailer;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.CheckpointService;
import com.mzfuture.entire.checkpoint.service.CommitGraphService;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import com.mzfuture.entire.gitsync.adapter.GitPlatformAdapter;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Commit graph of a repository: the history of its branches, each commit with the checkpoints linked to it
@Service
public class CommitGraphServiceImpl implements CommitGraphService {

    /// Upper bound on commits per request, whatever the caller asks for
    private static final int MAX_LIMIT = 2000;

    /// Conventional GitHub Pages branch, used when the platform does not say
    private static final String GH_PAGES = "gh-pages";

    /// How long a Pages branch lookup on the platform is reused
    private static final long PAGES_TTL_MS = 60 * 60 * 1000L;

    private final Map<String, PagesLookup> pagesCache = new java.util.concurrent.ConcurrentHashMap<>();

    private final CheckpointGitReader gitReader;
    private final CheckpointRepository checkpointRepository;
    private final CheckpointCommitRepository checkpointCommitRepository;
    private final SessionRepository sessionRepository;
    private final CheckpointService checkpointService;
    private final RepoRepository repoRepository;
    private final List<GitPlatformAdapter> platformAdapters;

    public CommitGraphServiceImpl(CheckpointGitReader gitReader,
                                  CheckpointRepository checkpointRepository,
                                  CheckpointCommitRepository checkpointCommitRepository,
                                  SessionRepository sessionRepository,
                                  CheckpointService checkpointService,
                                  RepoRepository repoRepository,
                                  List<GitPlatformAdapter> platformAdapters) {
        this.gitReader = gitReader;
        this.checkpointRepository = checkpointRepository;
        this.checkpointCommitRepository = checkpointCommitRepository;
        this.sessionRepository = sessionRepository;
        this.checkpointService = checkpointService;
        this.repoRepository = repoRepository;
        this.platformAdapters = platformAdapters;
    }

    @Override
    public CommitGraphDTO getGraph(Long repoId, List<String> branches, int limit, boolean hidePages) {
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_LIMIT));
        // A clone made by an earlier version may still have the legacy checkpoint branch until its next sync
        List<String> available = gitReader.listLocalBranchNames(repoId).stream()
                .filter(b -> !b.equals(CheckpointGitReader.LEGACY_METADATA_BRANCH))
                .toList();
        Repo repo = repoRepository.findById(repoId).orElse(null);
        GitPlatformAdapter adapter = null;
        if (repo != null) {
            for (GitPlatformAdapter a : platformAdapters) {
                if (a.getPlatform() == repo.getPlatform()) {
                    adapter = a;
                }
            }
        }
        String pagesBranch = pagesBranch(repo, adapter, available);
        List<String> shown = (branches == null || branches.isEmpty()
                ? available
                : branches.stream().filter(available::contains).distinct().toList())
                .stream()
                .filter(b -> !(hidePages && b.equals(pagesBranch)))
                .toList();

        CheckpointGitReader.GraphWalk walk = gitReader.walkGraph(repoId, shown, effectiveLimit);

        // Checkpoints linked to each commit: those sync recorded for it (all of them: a commit can carry several),
        // plus those named by its Entire-Checkpoint trailers, for commits made or rewritten since the last sync
        Set<String> shas = new HashSet<>();
        Map<String, List<String>> trailersBySha = new HashMap<>();
        for (CheckpointGitReader.GraphCommit c : walk.commits()) {
            shas.add(c.commitSha());
            List<String> trailers = CheckpointTrailer.checkpointIds(c.fullMessage());
            if (!trailers.isEmpty()) {
                trailersBySha.put(c.commitSha(), trailers);
            }
        }
        Map<String, Map<Long, Checkpoint>> checkpointsBySha = new HashMap<>();
        // Each checkpoint's share of each commit's lines, as recorded by sync
        Map<String, Map<Long, CheckpointCommit>> linkBySha = new HashMap<>();
        if (!shas.isEmpty()) {
            Map<String, Set<Long>> linkedIdsBySha = new HashMap<>();
            for (CheckpointCommit link : checkpointCommitRepository.findByRepoIdAndCommitShaIn(repoId, shas)) {
                linkedIdsBySha.computeIfAbsent(link.getCommitSha(), k -> new HashSet<>()).add(link.getCheckpointId());
                linkBySha.computeIfAbsent(link.getCommitSha(), k -> new HashMap<>()).put(link.getCheckpointId(), link);
            }
            Set<Long> linkedIds = new HashSet<>();
            linkedIdsBySha.values().forEach(linkedIds::addAll);
            Map<Long, Checkpoint> byId = new HashMap<>();
            checkpointRepository.findAllById(linkedIds).forEach(cp -> byId.put(cp.getId(), cp));
            linkedIdsBySha.forEach((sha, ids) -> ids.forEach(id -> {
                Checkpoint cp = byId.get(id);
                if (cp != null) {
                    checkpointsBySha.computeIfAbsent(sha, k -> new LinkedHashMap<>()).put(cp.getId(), cp);
                }
            }));
            // Checkpoints synced before commit links were recorded only have their own commit SHA
            for (Checkpoint cp : checkpointRepository.findByRepoIdAndCommitShaIn(repoId, shas)) {
                checkpointsBySha.computeIfAbsent(cp.getCommitSha(), k -> new LinkedHashMap<>()).put(cp.getId(), cp);
            }
        }
        if (!trailersBySha.isEmpty()) {
            Set<String> ids = new HashSet<>();
            trailersBySha.values().forEach(ids::addAll);
            Map<String, Checkpoint> byCheckpointId = new HashMap<>();
            for (Checkpoint cp : checkpointRepository.findByRepoIdAndCheckpointIdIn(repoId, ids)) {
                byCheckpointId.put(cp.getCheckpointId(), cp);
            }
            trailersBySha.forEach((sha, trailers) -> trailers.forEach(id -> {
                Checkpoint cp = byCheckpointId.get(id);
                if (cp != null) {
                    checkpointsBySha.computeIfAbsent(sha, k -> new LinkedHashMap<>()).put(cp.getId(), cp);
                }
            }));
        }
        List<Checkpoint> linked = checkpointsBySha.values().stream().flatMap(m -> m.values().stream()).distinct().toList();
        // Every commit each shown checkpoint is linked to, to share its tokens between them
        Map<Long, List<CheckpointCommit>> linksByCheckpoint = new HashMap<>();
        if (!linked.isEmpty()) {
            for (CheckpointCommit link : checkpointCommitRepository.findByCheckpointIdIn(linked.stream().map(Checkpoint::getId).toList())) {
                linksByCheckpoint.computeIfAbsent(link.getCheckpointId(), k -> new ArrayList<>()).add(link);
            }
        }
        Map<Long, Set<String>> sessionIdsByCheckpoint = new HashMap<>();
        // Checkpoints with at least one session holding the agent's replies
        Set<Long> withReplies = new HashSet<>();
        if (!linked.isEmpty()) {
            for (Session s : sessionRepository.findByCheckpointIdIn(linked.stream().map(Checkpoint::getId).toList())) {
                if (!Boolean.TRUE.equals(s.getPromptsOnly())) {
                    withReplies.add(s.getCheckpointId());
                }
                if (s.getSessionId() != null) {
                    sessionIdsByCheckpoint.computeIfAbsent(s.getCheckpointId(), k -> new LinkedHashSet<>()).add(s.getSessionId());
                }
            }
        }
        Map<Long, CheckpointDTO> dtoById = new HashMap<>();
        for (CheckpointDTO dto : checkpointService.toDTOs(new ArrayList<>(linked))) {
            dtoById.put(dto.getId(), dto);
        }

        Map<String, List<String>> refsBySha = new HashMap<>();
        walk.heads().forEach((branch, sha) -> refsBySha.computeIfAbsent(sha, k -> new ArrayList<>()).add(branch));

        String webUrl = repo != null ? repo.getWebUrl() : null;

        List<CommitGraphDTO.GraphCommitDTO> commits = new ArrayList<>(walk.commits().size());
        for (CheckpointGitReader.GraphCommit c : walk.commits()) {
            CommitGraphDTO.GraphCommitDTO dto = new CommitGraphDTO.GraphCommitDTO();
            dto.setSha(c.commitSha());
            dto.setParents(c.parents());
            String message = c.fullMessage() == null ? "" : c.fullMessage().strip();
            int nl = message.indexOf('\n');
            dto.setSubject(nl < 0 ? message : message.substring(0, nl).strip());
            String body = nl < 0 ? "" : message.substring(nl + 1).strip();
            dto.setBody(body.isEmpty() ? null : body);
            dto.setAuthorName(c.authorName());
            dto.setCommitTime(c.commitTime());
            dto.setRefs(refsBySha.getOrDefault(c.commitSha(), List.of()));
            List<CheckpointDTO> cps = new ArrayList<>();
            for (Long id : checkpointsBySha.getOrDefault(c.commitSha(), Map.of()).keySet()) {
                CheckpointDTO cp = dtoById.get(id);
                if (cp != null) {
                    cps.add(cp);
                }
            }
            // In the order they were made: ULIDs (CLI 0.13+) sort by creation time
            cps.sort(Comparator.comparing(CheckpointDTO::getCheckpointId, Comparator.nullsLast(String::compareTo)));
            dto.setCheckpoints(cps);
            dto.setSessionIds(cps.stream()
                    .flatMap(cp -> sessionIdsByCheckpoint.getOrDefault(cp.getId(), Set.of()).stream())
                    .distinct().toList());
            dto.setPromptsOnly(!dto.getSessionIds().isEmpty() && cps.stream().noneMatch(cp -> withReplies.contains(cp.getId())));
            List<CommitGraphDTO.CheckpointShareDTO> shares = new ArrayList<>();
            Map<Long, CheckpointCommit> links = linkBySha.getOrDefault(c.commitSha(), Map.of());
            for (CheckpointDTO cp : cps) {
                CheckpointCommit link = links.get(cp.getId());
                if (link != null && link.getAdditions() != null) {
                    CommitGraphDTO.CheckpointShareDTO share = new CommitGraphDTO.CheckpointShareDTO();
                    share.setCheckpointId(cp.getId());
                    share.setAdditions(link.getAdditions());
                    share.setDeletions(link.getDeletions() != null ? link.getDeletions() : 0);
                    tokenShare(cp, link, linksByCheckpoint.getOrDefault(cp.getId(), List.of()), share);
                    shares.add(share);
                }
            }
            dto.setCheckpointShares(shares);
            if (adapter != null && webUrl != null) {
                dto.setCommitUrl(adapter.buildCommitUrl(webUrl, c.commitSha()));
            }
            commits.add(dto);
        }

        CommitGraphDTO dto = new CommitGraphDTO();
        dto.setBranches(available);
        dto.setDefaultBranch(available.contains("main") ? "main"
                : available.contains("master") ? "master"
                : available.isEmpty() ? null : available.get(0));
        dto.setShownBranches(new ArrayList<>(walk.heads().keySet()));
        dto.setPagesBranch(pagesBranch);
        dto.setCommits(commits);
        dto.setTruncated(walk.truncated());
        return dto;
    }

    /// A checkpoint's tokens credited to one of its commits. A checkpoint on a single commit keeps all of them.
    /// One spread over several commits shares them like its lines: in proportion to its lines in each commit,
    /// evenly when it changed no lines. Summed over its commits on its branch, the shares give its tokens back.
    private static void tokenShare(CheckpointDTO cp, CheckpointCommit link, List<CheckpointCommit> links,
                                   CommitGraphDTO.CheckpointShareDTO share) {
        long tokens = cp.getTokenUsage() != null ? cp.getTokenUsage() : 0L;
        List<CheckpointCommit> onBranch = links.stream().filter(l -> Boolean.TRUE.equals(l.getOnBranch())).toList();
        if (onBranch.size() <= 1) {
            share.setTokens(tokens);
            return;
        }
        long total = onBranch.stream()
                .mapToLong(l -> (l.getAdditions() != null ? l.getAdditions() : 0) + (l.getDeletions() != null ? l.getDeletions() : 0))
                .sum();
        long lines = (long) share.getAdditions() + share.getDeletions();
        share.setTokens(total > 0 ? Math.round((double) tokens * lines / total) : tokens / onBranch.size());
        share.setTokensEstimated(true);
    }

    /// The branch the repository's static site is published from, if it exists locally: as reported by the
    /// platform (cached), else a branch named gh-pages
    private String pagesBranch(Repo repo, GitPlatformAdapter adapter, List<String> available) {
        String reported = null;
        if (repo != null && adapter != null) {
            String key = repo.getId() + "|" + repo.getWebUrl();
            PagesLookup cached = pagesCache.get(key);
            if (cached == null || System.currentTimeMillis() - cached.at() > PAGES_TTL_MS) {
                GitPlatformAdapter a = adapter;
                cached = new PagesLookup(a.findPagesBranch(repo.getWebUrl(), repo.getAccessToken()).orElse(null),
                        System.currentTimeMillis());
                pagesCache.put(key, cached);
            }
            reported = cached.branch();
        }
        if (reported != null && available.contains(reported)) {
            return reported;
        }
        return available.contains(GH_PAGES) ? GH_PAGES : null;
    }

    private record PagesLookup(String branch, long at) {}
}

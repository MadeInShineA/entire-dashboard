package com.mzfuture.entire.checkpoint.service.impl;

import com.mzfuture.entire.checkpoint.dto.response.CheckpointDTO;
import com.mzfuture.entire.checkpoint.dto.response.CommitGraphDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.git.CheckpointTrailer;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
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
    private final CheckpointService checkpointService;
    private final RepoRepository repoRepository;
    private final List<GitPlatformAdapter> platformAdapters;

    public CommitGraphServiceImpl(CheckpointGitReader gitReader,
                                  CheckpointRepository checkpointRepository,
                                  CheckpointService checkpointService,
                                  RepoRepository repoRepository,
                                  List<GitPlatformAdapter> platformAdapters) {
        this.gitReader = gitReader;
        this.checkpointRepository = checkpointRepository;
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

        // Checkpoints linked by the recorded commit SHA, else by the commit's Entire-Checkpoint trailer
        // (squash merges, rebases and cherry-picks give the commit a new SHA)
        Set<String> shas = new HashSet<>();
        Map<String, String> trailerBySha = new HashMap<>();
        for (CheckpointGitReader.GraphCommit c : walk.commits()) {
            shas.add(c.commitSha());
            String trailer = CheckpointTrailer.lastCheckpointId(c.fullMessage());
            if (trailer != null) {
                trailerBySha.put(c.commitSha(), trailer);
            }
        }
        Map<String, Map<Long, Checkpoint>> checkpointsBySha = new HashMap<>();
        if (!shas.isEmpty()) {
            for (Checkpoint cp : checkpointRepository.findByRepoIdAndCommitShaIn(repoId, shas)) {
                checkpointsBySha.computeIfAbsent(cp.getCommitSha(), k -> new LinkedHashMap<>()).put(cp.getId(), cp);
            }
        }
        if (!trailerBySha.isEmpty()) {
            Map<String, Checkpoint> byCheckpointId = new HashMap<>();
            for (Checkpoint cp : checkpointRepository.findByRepoIdAndCheckpointIdIn(repoId, new HashSet<>(trailerBySha.values()))) {
                byCheckpointId.put(cp.getCheckpointId(), cp);
            }
            trailerBySha.forEach((sha, id) -> {
                Checkpoint cp = byCheckpointId.get(id);
                if (cp != null) {
                    checkpointsBySha.computeIfAbsent(sha, k -> new LinkedHashMap<>()).put(cp.getId(), cp);
                }
            });
        }
        List<Checkpoint> linked = checkpointsBySha.values().stream().flatMap(m -> m.values().stream()).distinct().toList();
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
            cps.sort(Comparator.comparing(CheckpointDTO::getCommitTime, Comparator.nullsLast(Long::compareTo)));
            dto.setCheckpoints(cps);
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

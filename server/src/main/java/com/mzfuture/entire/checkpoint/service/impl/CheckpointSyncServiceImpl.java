package com.mzfuture.entire.checkpoint.service.impl;

import cn.hutool.core.util.StrUtil;
import com.mzfuture.entire.checkpoint.config.CheckpointSyncProperties;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.CheckpointSyncState;
import com.mzfuture.entire.checkpoint.git.CheckpointBranchChooser;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.git.CheckpointTrailer;
import com.mzfuture.entire.checkpoint.git.CommitLineSplitter;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.parser.CheckpointMetadataParser;
import com.mzfuture.entire.checkpoint.parser.CheckpointParseResult;
import com.mzfuture.entire.checkpoint.parser.FilesTouched;
import com.mzfuture.entire.checkpoint.parser.SessionMetadataParser;
import com.mzfuture.entire.checkpoint.parser.SessionParseResult;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointSyncStateRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.CheckpointSyncService;
import com.mzfuture.entire.checkpoint.service.SessionService;
import com.mzfuture.entire.common.exception.AppException;
import com.mzfuture.entire.common.exception.Errors;
import com.mzfuture.entire.common.util.SecretMasker;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import com.mzfuture.entire.gitsync.service.GitSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
public class CheckpointSyncServiceImpl implements CheckpointSyncService {

    private final RepoRepository repoRepository;
    private final CheckpointSyncStateRepository syncStateRepository;
    private final CheckpointRepository checkpointRepository;
    private final CheckpointCommitRepository checkpointCommitRepository;
    private final SessionRepository sessionRepository;
    private final GitSyncService gitSyncService;
    private final CheckpointGitReader gitReader;
    private final CheckpointMetadataParser metadataParser;
    private final SessionMetadataParser sessionMetadataParser;
    private final CheckpointSyncProperties syncProperties;
    private final SessionService sessionService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    public CheckpointSyncServiceImpl(
            RepoRepository repoRepository,
            CheckpointSyncStateRepository syncStateRepository,
            CheckpointRepository checkpointRepository,
            CheckpointCommitRepository checkpointCommitRepository,
            SessionRepository sessionRepository,
            GitSyncService gitSyncService,
            CheckpointGitReader gitReader,
            CheckpointMetadataParser metadataParser,
            SessionMetadataParser sessionMetadataParser,
            CheckpointSyncProperties syncProperties,
            SessionService sessionService) {
        this.repoRepository = repoRepository;
        this.syncStateRepository = syncStateRepository;
        this.checkpointRepository = checkpointRepository;
        this.checkpointCommitRepository = checkpointCommitRepository;
        this.sessionRepository = sessionRepository;
        this.gitSyncService = gitSyncService;
        this.gitReader = gitReader;
        this.metadataParser = metadataParser;
        this.sessionMetadataParser = sessionMetadataParser;
        this.syncProperties = syncProperties;
        this.sessionService = sessionService;
    }

    @Override
    @Transactional
    public void syncRepo(Long repoId, boolean fullScan) {
        // Every failure below throws instead of returning: a silent return looks like success to the caller
        // (the UI said "synced successfully" while nothing was written and lastSuccessfulSyncAt stayed null).
        Repo repo = repoRepository.findById(repoId)
                .orElseThrow(() -> Errors.NOT_FOUND.toException("Repository does not exist: {}", repoId));
        // Entire CLI (0.13+) stores each checkpoint as its own ref under refs/entire/checkpoints/.
        // The older entire/checkpoints/v1 metadata branch is not read.
        boolean hasCheckpointRefs;
        try {
            hasCheckpointRefs = !gitSyncService.listRemoteRefs(repoId, CheckpointGitReader.CHECKPOINT_REFS_PREFIX).isEmpty();
        } catch (Exception e) {
            log.warn("Checkpoint sync: list remote refs failed for repoId={}, error={}", repoId, SecretMasker.mask(e.getMessage()));
            throw failure("Could not read the remote repository", e);
        }
        if (!hasCheckpointRefs) {
            log.info("Checkpoint sync: repo {} has no {} refs, skip", repoId, CheckpointGitReader.CHECKPOINT_REFS_PREFIX);
            throw Errors.NO_CHECKPOINTS.toException(
                    "No Entire checkpoints on the remote: no {}* refs exist."
                            + " Make sure Entire (0.13 or later) is enabled in this repository and its checkpoints"
                            + " have been pushed. If Entire pushes checkpoints to a separate repository"
                            + " (checkpoint_remote in .entire/settings.json), set it as this repository's"
                            + " checkpoint repository.",
                    CheckpointGitReader.CHECKPOINT_REFS_PREFIX);
        }

        // A shallow clone is replaced by a full one during git sync; walk everything again in that case
        if (gitReader.isShallow(repoId) && syncProperties.getCloneDepth() == 0) {
            fullScan = true;
        }
        String defaultBranch;
        try {
            defaultBranch = gitSyncService.syncRepositoryAllBranchesForCheckpoint(repoId, syncProperties.getCloneDepth())
                    .getDefaultBranch();
        } catch (Exception e) {
            log.error("Checkpoint sync: Git sync failed, repoId={}, error={}", repoId, SecretMasker.mask(e.getMessage()));
            throw failure("Git sync failed", e);
        }

        try {
            gitSyncService.fetchRefsByPrefix(repoId, CheckpointGitReader.CHECKPOINT_REFS_PREFIX);
        } catch (Exception e) {
            log.error("Checkpoint sync: fetch checkpoint refs failed, repoId={}, error={}", repoId, SecretMasker.mask(e.getMessage()));
            throw failure("Fetching checkpoint refs failed", e);
        }
        Map<String, String> checkpointRefs = gitReader.listCheckpointRefs(repoId);
        if (checkpointRefs.isEmpty()) {
            log.warn("Checkpoint sync: no checkpoint metadata available locally, repoId={}", repoId);
            throw Errors.INTERNAL_ERROR.toException(
                    "Checkpoint data was found on the remote but could not be read after fetching");
        }
        // The fetch above prunes: a checkpoint deleted upstream (entire checkpoint delete) has lost its ref.
        // The checkpoints it shared commits with get its share of their lines: walk everything again.
        if (pruneDeletedCheckpoints(repoId, checkpointRefs.keySet())) {
            fullScan = true;
        }

        List<String> contentBranches = gitReader.listLocalBranchNames(repoId);
        if (contentBranches.isEmpty()) {
            // Not an error: there is simply nothing to walk; fall through so the sync is recorded as successful
            log.info("Checkpoint sync: repo {} has no branches, nothing to walk", repoId);
        }
        // Forget the progress of branches deleted on the remote (their local copy was just removed)
        List<CheckpointSyncState> staleStates = syncStateRepository.findByRepoId(repoId).stream()
                .filter(s -> !contentBranches.contains(s.getBranch()))
                .toList();
        if (!staleStates.isEmpty()) {
            syncStateRepository.deleteAll(staleStates);
        }

        if (defaultBranch == null || !contentBranches.contains(defaultBranch)) {
            defaultBranch = contentBranches.contains("main") ? "main" : contentBranches.contains("master") ? "master" : null;
        }

        // Incremental walk by branch: each branch uses its own lastProcessedCommitSha as stopAtSha
        List<CheckpointGitReader.CommitInfo> allCommits = new ArrayList<>();
        // Branch each commit was first found on: only a fallback when no branch can be chosen (see below)
        Map<String, String> commitBranch = new HashMap<>();
        for (String branchName : contentBranches) {
            String stopAtSha = fullScan ? null : getLastProcessedCommitSha(repoId, branchName);
            log.debug("Checkpoint sync: processing branch {}, repoId={}", branchName, repoId);
            List<CheckpointGitReader.CommitInfo> commits = gitReader.walkCommitsFromBranch(repoId, branchName, stopAtSha);
            allCommits.addAll(commits);
            commits.forEach(c -> commitBranch.putIfAbsent(c.commitSha(), branchName));
            log.debug("Checkpoint sync: branch {} done, commits={}, repoId={}", branchName, commits.size(), repoId);
        }
        Collections.reverse(allCommits);

        // A squash merge mixes the work of all its checkpoints: get the original commits of its pull request
        Set<Integer> pullRequests = new java.util.TreeSet<>();
        allCommits.forEach(c -> CheckpointGitReader.pullRequestNumber(c.fullMessage()).ifPresent(pullRequests::add));
        try {
            gitSyncService.fetchPullRequestHeads(repoId, pullRequests);
        } catch (Exception e) {
            log.error("Checkpoint sync: fetch pull requests failed, repoId={}, error={}", repoId, SecretMasker.mask(e.getMessage()));
            throw failure("Fetching pull requests failed", e);
        }
        Map<String, List<CheckpointGitReader.CommitInfo>> originalsBySha = new HashMap<>();

        // Metadata of every checkpoint, read once: linked_commits, files_touched and the checkpoint itself
        Map<String, String> metadataById = new HashMap<>();
        checkpointRefs.forEach((id, refSha) -> CheckpointGitReader.locateCheckpoint(id, checkpointRefs)
                .flatMap(loc -> gitReader.getFileContent(repoId, loc.revision(), loc.basePath() + "metadata.json"))
                .ifPresent(json -> metadataById.put(id, json)));

        // Commits a checkpoint lists under linked_commits: a reset or squash can leave them without a trailer
        Map<String, Set<String>> linkedIdsBySha = new HashMap<>();
        metadataById.forEach((id, json) -> metadataParser.parseLinkedCommitShas(json)
                .forEach(sha -> linkedIdsBySha.computeIfAbsent(sha, k -> new LinkedHashSet<>()).add(id)));
        CheckpointLinks links = new CheckpointLinks(linkedIdsBySha, metadataById.keySet(),
                sha -> originalsBySha.computeIfAbsent(sha, k -> gitReader.findSquashedPullRequest(repoId, k)
                        .map(CheckpointGitReader.SquashedPullRequest::commits).orElse(List.of())));

        // Group the commits by checkpoint. A commit can carry several checkpoints (squashed or regrouped commits,
        // squash merges) and a checkpoint can be on several commits (its work split over several commits, or
        // copied by a rebase or cherry-pick, possibly on several branches). It is stored once, on one branch.
        Map<String, Map<String, CheckpointGitReader.CommitInfo>> commitsByCheckpoint = new LinkedHashMap<>();
        for (CheckpointGitReader.CommitInfo commit : allCommits) {
            for (String checkpointId : links.idsOf(commit)) {
                commitsByCheckpoint.computeIfAbsent(checkpointId, k -> new LinkedHashMap<>())
                        .putIfAbsent(commit.commitSha(), commit);
            }
        }

        // Distance of every commit from each branch tip, computed once and only if a checkpoint needs it
        Map<String, Map<String, Integer>> distancesByBranch = new LinkedHashMap<>();
        // Per-file line stats of each commit, read once even when it carries several checkpoints
        Map<String, Map<String, CheckpointGitReader.LineStats>> fileStatsBySha = new HashMap<>();
        List<Long> syncedSessionIds = new ArrayList<>();
        // Links of each checkpoint stored in this pass; their line shares are worked out once every session is saved
        Map<Checkpoint, List<LinkDraft>> drafts = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, CheckpointGitReader.CommitInfo>> entry : commitsByCheckpoint.entrySet()) {
            String checkpointId = entry.getKey();
            Map<String, CheckpointGitReader.CommitInfo> commits = entry.getValue();
            Optional<CheckpointGitReader.CheckpointLocation> locOpt =
                    CheckpointGitReader.locateCheckpoint(checkpointId, checkpointRefs);
            String metaJson = metadataById.get(checkpointId);
            if (locOpt.isEmpty() || metaJson == null) {
                log.debug("Checkpoint metadata not found: repoId={}, checkpointId={}", repoId, checkpointId);
                continue;
            }
            String checkpointRevision = locOpt.get().revision();
            CheckpointParseResult parsed = metadataParser.parseCheckpointMetadata(metaJson);
            if (parsed == null || parsed.getCheckpointId() == null) {
                continue;
            }

            // The commits stored by earlier syncs compete too: an incremental walk only sees new commits
            Optional<Checkpoint> existing = checkpointRepository.findByRepoIdAndCheckpointId(repoId, parsed.getCheckpointId());
            if (existing.isPresent()) {
                Set<String> known = new LinkedHashSet<>();
                if (existing.get().getCommitSha() != null) {
                    known.add(existing.get().getCommitSha());
                }
                checkpointCommitRepository.findByCheckpointId(existing.get().getId())
                        .forEach(link -> known.add(link.getCommitSha()));
                known.stream()
                        .filter(sha -> !commits.containsKey(sha))
                        .forEach(sha -> gitReader.getCommitInfo(repoId, sha).ifPresent(c -> commits.put(c.commitSha(), c)));
            }
            if (distancesByBranch.isEmpty()) {
                contentBranches.forEach(b -> distancesByBranch.put(b, gitReader.commitDistancesFromTip(repoId, b)));
            }
            // Commits no branch contains any more (rewritten history, deleted branch) are dropped
            Map<String, CheckpointGitReader.CommitInfo> reachable = new LinkedHashMap<>();
            commits.forEach((sha, c) -> {
                if (distancesByBranch.values().stream().anyMatch(d -> d.containsKey(sha))) {
                    reachable.put(sha, c);
                }
            });
            if (reachable.isEmpty()) {
                // Should not happen: the walked commits are reachable. Keep what was found rather than nothing.
                reachable.putAll(commits);
            }

            Optional<CheckpointBranchChooser.Choice> choice =
                    CheckpointBranchChooser.choose(reachable.keySet(), distancesByBranch, defaultBranch);
            CheckpointGitReader.CommitInfo commit;
            Set<String> onBranch;
            if (choice.isPresent()) {
                commit = reachable.get(choice.get().commitSha());
                parsed.setBranch(choice.get().branch());
                Map<String, Integer> branchDistances = distancesByBranch.getOrDefault(choice.get().branch(), Map.of());
                onBranch = new HashSet<>();
                reachable.keySet().stream().filter(branchDistances::containsKey).forEach(onBranch::add);
            } else {
                // No branch contains any of the commits (should not happen: they were just walked)
                commit = reachable.values().iterator().next();
                if (StrUtil.isBlank(parsed.getBranch())) {
                    parsed.setBranch(commitBranch.get(commit.commitSha()));
                }
                onBranch = new HashSet<>(reachable.keySet());
            }

            // The commits it is linked to; each one's share of lines is set below, once all sessions are known
            List<LinkDraft> linkDrafts = new ArrayList<>();
            for (CheckpointGitReader.CommitInfo c : reachable.values()) {
                List<String> sharers = links.idsOf(c);
                CheckpointCommit link = new CheckpointCommit();
                link.setRepoId(repoId);
                link.setCommitSha(c.commitSha());
                link.setCommitTime(c.commitTime());
                link.setOnBranch(onBranch.contains(c.commitSha()));
                link.setCheckpointCount(Math.max(1, sharers.size()));
                linkDrafts.add(new LinkDraft(link, sharers, links.originalsOf(c)));
            }

            String lastSessionPath = metadataParser.getLastSessionMetadataPath(metaJson);
            if (StrUtil.isNotBlank(lastSessionPath)) {
                Optional<String> sessionMeta = gitReader.getFileContent(repoId, checkpointRevision, lastSessionPath);
                parsed.setAgent(sessionMeta.map(metadataParser::parseSessionAgent).orElse(null));
            }
            Checkpoint savedCheckpoint = upsertCheckpoint(repoId, commit.commitSha(), commit.fullMessage(), commit.authorName(), commit.commitTime(), parsed, null);
            linkDrafts.forEach(d -> d.link().setCheckpointId(savedCheckpoint.getId()));
            drafts.put(savedCheckpoint, linkDrafts);
            syncedSessionIds.addAll(upsertSessionsForCheckpoint(repoId, checkpointRevision, metaJson, savedCheckpoint.getId()));
        }

        // Each session's own part of the conversation (Entire stores the whole session in every checkpoint):
        // - label it with the prompt that part opens with; prompt.txt's last prompt can be a bare answer ("1",
        //   "yes"), its first can date back to earlier checkpoints of the session;
        // - add the files that part edited to files_touched, which Entire leaves incomplete (empty for some
        //   checkpoints): line shares and the Files page rely on it.
        Map<Long, Set<String>> changedByCheckpoint = new HashMap<>();
        Map<Long, String> branchByCheckpoint = new HashMap<>();
        drafts.forEach((checkpoint, linkDrafts) -> {
            Set<String> changed = new HashSet<>(metadataParser.parseFilesTouched(metadataById.get(checkpoint.getCheckpointId())));
            linkDrafts.forEach(d -> d.sourcesOf(checkpoint.getCheckpointId())
                    .forEach(source -> changed.addAll(gitReader.getChangedPaths(repoId, source.sha()))));
            changedByCheckpoint.put(checkpoint.getId(), changed);
            branchByCheckpoint.put(checkpoint.getId(), checkpoint.getBranch());
        });
        Map<String, Set<String>> filesByBranch = new HashMap<>();
        // What the tool calls of each checkpoint (Checkpoint.id) were given
        Map<Long, String> toolInputs = new HashMap<>();
        for (Long sessionId : syncedSessionIds) {
            sessionService.ownPart(sessionId).ifPresent(part -> sessionRepository.findById(sessionId).ifPresent(s -> {
                if (part.promptPreview() != null) {
                    s.setPromptPreview(part.promptPreview());
                }
                s.setPromptsOnly(part.promptsOnly());
                toolInputs.merge(s.getCheckpointId(), part.toolInputs(), String::concat);
                String branch = branchByCheckpoint.get(s.getCheckpointId());
                Set<String> existing = branch == null ? Set.of() : filesByBranch.computeIfAbsent(branch,
                        name -> new HashSet<>(gitReader.listFiles(repoId, name).files()));
                addFiles(s, FilesTouched.inRepository(part.editedFiles(),
                        changedByCheckpoint.getOrDefault(s.getCheckpointId(), Set.of()), existing));
                sessionRepository.save(s);
            }));
        }

        // Each checkpoint's share of each commit's lines; its totals count the commits on its branch only
        Map<String, Set<String>> touchedById = new HashMap<>();
        java.util.function.Function<String, Set<String>> touchedOf = id -> touchedById.computeIfAbsent(id,
                k -> filesTouchedBy(repoId, k, metadataById.get(k)));
        // Files taken from the commits of the checkpoints Entire lists none for. Added to their sessions only after
        // the loop: the shares must rest on what each checkpoint is known to have touched, not on these guesses.
        Map<Long, Set<String>> committedFiles = new LinkedHashMap<>();
        for (Map.Entry<Checkpoint, List<LinkDraft>> e : drafts.entrySet()) {
            Checkpoint checkpoint = e.getKey();
            int additions = 0;
            int deletions = 0;
            boolean anyStats = false;
            for (LinkDraft d : e.getValue()) {
                CheckpointCommit link = d.link();
                CheckpointGitReader.LineStats share = shareOf(repoId, link.getCommitSha(), checkpoint.getCheckpointId(),
                        d.sharers(), d.originals(), fileStatsBySha, touchedOf);
                link.setAdditions(share != null ? share.additions() : null);
                link.setDeletions(share != null ? share.deletions() : null);
                if (share != null && Boolean.TRUE.equals(link.getOnBranch())) {
                    additions += share.additions();
                    deletions += share.deletions();
                    anyStats = true;
                }
            }
            checkpoint.setAdditions(anyStats ? additions : null);
            checkpoint.setDeletions(anyStats ? deletions : null);
            if (metadataParser.parseFilesTouched(metadataById.get(checkpoint.getCheckpointId())).isEmpty()) {
                Set<String> files = committedFiles(checkpoint.getCheckpointId(), e.getValue(), fileStatsBySha, touchedOf,
                        toolInputs.getOrDefault(checkpoint.getId(), ""));
                checkpoint.setFilesTouched(files.size());
                committedFiles.put(checkpoint.getId(), files);
            }
            checkpointRepository.save(checkpoint);
            checkpointCommitRepository.deleteByCheckpointId(checkpoint.getId());
            List<CheckpointCommit> stored = new ArrayList<>(e.getValue().stream().map(LinkDraft::link).toList());
            stored.addAll(originalLinks(repoId, checkpoint, e.getValue(), fileStatsBySha, touchedOf));
            checkpointCommitRepository.saveAll(stored);
        }
        committedFiles.forEach(this::addFilesToSessions);

        // Consistency: update state by branch only after all success (within transaction, any step failure rolls back entirely)
        long now = System.currentTimeMillis();
        for (String branchName : contentBranches) {
            String headSha = gitReader.resolveBranchCommitSha(repoId, branchName).orElse(null);
            if (headSha != null) {
                updateSyncStateSuccess(repoId, branchName, headSha, now);
            }
        }
        // Update repository table last successful sync time
        repo.setLastSuccessfulSyncAt(now);
        repoRepository.save(repo);
        log.info("Checkpoint sync done: repoId={}, contentBranches={}, processed={}", repoId, contentBranches.size(), allCommits.size());
    }

    @Override
    public void syncAllRepos(boolean fullScan) {
        List<Repo> repos = repoRepository.findAll();
        for (Repo repo : repos) {
            try {
                syncRepo(repo.getId(), fullScan);
            } catch (AppException e) {
                // Expected failures (no checkpoints, rejected token...) already carry a clear, masked message
                log.warn("Checkpoint sync failed for repoId={}: {}", repo.getId(), e.getMessage());
            } catch (Exception e) {
                log.error("Checkpoint sync failed for repoId={}: {}", repo.getId(), SecretMasker.mask(e.getMessage()), e);
            }
        }
    }

    /// Wrap a sync step failure, keeping its status/code (e.g. GIT_REMOTE_ERROR) and masking any token
    /// Removes the checkpoints of a repository whose ref no longer exists on the remote, with their sessions and
    /// commit links. Checkpoints with a legacy 12-char id came from the entire/checkpoints/v1 branch, which is no
    /// longer read: they never have a ref and are kept.
    ///
    /// @param refIds ids of the checkpoints that still have a ref after the pruning fetch (never empty)
    /// @return whether any checkpoint was removed
    private boolean pruneDeletedCheckpoints(Long repoId, Set<String> refIds) {
        List<Long> gone = checkpointRepository.findByRepoId(repoId).stream()
                .filter(c -> c.getCheckpointId() != null && c.getCheckpointId().length() > LEGACY_ID_LENGTH)
                .filter(c -> !refIds.contains(c.getCheckpointId()))
                .map(Checkpoint::getId)
                .toList();
        if (gone.isEmpty()) {
            return false;
        }
        sessionRepository.deleteByCheckpointIdIn(gone);
        checkpointCommitRepository.deleteByCheckpointIdIn(gone);
        checkpointRepository.deleteAllByIdInBatch(gone);
        log.info("Checkpoint sync: removed {} checkpoint(s) deleted on the remote, repoId={}", gone.size(), repoId);
        return true;
    }

    /// Length of the checkpoint ids of the legacy Entire CLI (12-char hex)
    private static final int LEGACY_ID_LENGTH = 12;

    private static AppException failure(String step, Exception e) {
        String message = step + ": " + SecretMasker.mask(e.getMessage());
        if (e instanceof AppException app) {
            return new AppException(app.getStatus(), app.getCode(), message);
        }
        return Errors.INTERNAL_ERROR.toException("{}", message);
    }

    /// Which checkpoints each commit carries: its Entire-Checkpoint trailers, then the checkpoints listing it under
    /// linked_commits, then for a squash merge those of the commits it absorbed. Only checkpoints whose data was
    /// fetched count: a trailer naming a checkpoint that was never pushed has nothing to show, and must not take a
    /// share of the commit's lines.
    /// @param squashedCommits the commits a squash merge absorbed, by its SHA; empty for other commits
    private record CheckpointLinks(Map<String, Set<String>> linkedIdsBySha, Set<String> knownIds,
                                   java.util.function.Function<String, List<CheckpointGitReader.CommitInfo>> squashedCommits) {

        List<String> idsOf(CheckpointGitReader.CommitInfo commit) {
            Set<String> ids = new LinkedHashSet<>(ownIdsOf(commit));
            originalsOf(commit).forEach(o -> ids.addAll(o.ids()));
            return List.copyOf(ids);
        }

        /// The commits a squash merge absorbed, with their checkpoints
        List<SourceCommit> originalsOf(CheckpointGitReader.CommitInfo commit) {
            return squashedCommits.apply(commit.commitSha()).stream()
                    .map(o -> new SourceCommit(o.commitSha(), o.commitTime(), ownIdsOf(o))).toList();
        }

        private List<String> ownIdsOf(CheckpointGitReader.CommitInfo commit) {
            Set<String> ids = new LinkedHashSet<>(CheckpointTrailer.checkpointIds(commit.fullMessage()));
            ids.addAll(linkedIdsBySha.getOrDefault(commit.commitSha(), Set.of()));
            ids.retainAll(knownIds);
            return List.copyOf(ids);
        }
    }

    /// A commit and the checkpoints it carries
    private record SourceCommit(String sha, long time, List<String> ids) {}

    /// A commit link of a checkpoint, before its share of lines is known: sharers are the commit's checkpoints,
    /// originals the commits it absorbed when it is a squash merge whose pull request is known (else empty)
    private record LinkDraft(CheckpointCommit link, List<String> sharers, List<SourceCommit> originals) {

        /// Where a checkpoint's work is: its original commits in a squash merge, else the commit itself
        List<SourceCommit> sourcesOf(String checkpointId) {
            List<SourceCommit> own = originals.stream().filter(o -> o.ids().contains(checkpointId)).toList();
            return own.isEmpty() ? List.of(new SourceCommit(link.getCommitSha(), 0L, sharers)) : own;
        }
    }

    /// Links of a checkpoint to its original commits, when they were squashed. They are on no branch, and only tell
    /// which checkpoints each line of the squash merge can come from.
    private List<CheckpointCommit> originalLinks(Long repoId, Checkpoint checkpoint, List<LinkDraft> linkDrafts,
                                                 Map<String, Map<String, CheckpointGitReader.LineStats>> fileStatsBySha,
                                                 java.util.function.Function<String, Set<String>> touchedOf) {
        Set<String> known = new HashSet<>(linkDrafts.stream().map(d -> d.link().getCommitSha()).toList());
        List<CheckpointCommit> result = new ArrayList<>();
        for (LinkDraft d : linkDrafts) {
            for (SourceCommit o : d.originals()) {
                if (!o.ids().contains(checkpoint.getCheckpointId()) || !known.add(o.sha())) {
                    continue;
                }
                CheckpointGitReader.LineStats share = shareOf(repoId, o.sha(), checkpoint.getCheckpointId(), o.ids(),
                        List.of(), fileStatsBySha, touchedOf);
                CheckpointCommit link = new CheckpointCommit();
                link.setCheckpointId(checkpoint.getId());
                link.setRepoId(repoId);
                link.setCommitSha(o.sha());
                link.setCommitTime(o.time());
                link.setOnBranch(false);
                link.setCheckpointCount(o.ids().size());
                link.setAdditions(share != null ? share.additions() : null);
                link.setDeletions(share != null ? share.deletions() : null);
                result.add(link);
            }
        }
        return result;
    }

    /// Files a checkpoint touched: its metadata's files_touched plus its sessions' (which sync completes with the
    /// files their part of the conversation edited)
    private Set<String> filesTouchedBy(Long repoId, String checkpointId, String metadataJson) {
        Set<String> files = new HashSet<>(metadataJson != null ? metadataParser.parseFilesTouched(metadataJson) : List.of());
        checkpointRepository.findByRepoIdAndCheckpointId(repoId, checkpointId).ifPresent(c ->
                sessionRepository.findByCheckpointIdOrderBySessionIndexAsc(c.getId()).forEach(s -> files.addAll(sessionFiles(s))));
        return files;
    }

    /// The files a checkpoint changed according to its commits on its branch, for a checkpoint Entire lists no files
    /// for (e.g. edited by a script run in the shell). In a commit it shares with other checkpoints, only the files its
    /// conversation edited, and those its tool calls name that no other checkpoint is known to have touched.
    private static Set<String> committedFiles(String checkpointId, List<LinkDraft> linkDrafts,
                                              Map<String, Map<String, CheckpointGitReader.LineStats>> fileStatsBySha,
                                              java.util.function.Function<String, Set<String>> touchedOf,
                                              String toolInputs) {
        Set<String> files = new LinkedHashSet<>();
        for (LinkDraft d : linkDrafts) {
            Map<String, CheckpointGitReader.LineStats> fileStats = fileStatsBySha.get(d.link().getCommitSha());
            if (fileStats == null || !Boolean.TRUE.equals(d.link().getOnBranch())) {
                continue;
            }
            for (SourceCommit source : d.sourcesOf(checkpointId)) {
                boolean alone = source.ids().stream().allMatch(checkpointId::equals);
                for (String path : fileStatsBySha.getOrDefault(source.sha(), Map.of()).keySet()) {
                    // A file changed then restored before the squash merge is not in it
                    if (fileStats.containsKey(path) && (alone || touchedOf.apply(checkpointId).contains(path)
                            || FilesTouched.names(toolInputs, path)
                            && source.ids().stream().noneMatch(id -> touchedOf.apply(id).contains(path)))) {
                        files.add(path);
                    }
                }
            }
        }
        return files;
    }

    /// Add files to a checkpoint's sessions, except those one of them already lists. With several sessions nothing
    /// tells which one changed the others: they are added to all.
    private void addFilesToSessions(Long checkpointId, Set<String> files) {
        List<Session> sessions = sessionRepository.findByCheckpointIdOrderBySessionIndexAsc(checkpointId);
        Set<String> missing = new LinkedHashSet<>(files);
        sessions.forEach(s -> sessionFiles(s).forEach(missing::remove));
        if (missing.isEmpty()) {
            return;
        }
        for (Session s : sessions) {
            addFiles(s, missing);
            sessionRepository.save(s);
        }
    }

    /// Add files to a session's files_touched; the caller saves it
    private void addFiles(Session s, java.util.Collection<String> added) {
        Set<String> files = new LinkedHashSet<>(sessionFiles(s));
        if (files.addAll(added)) {
            try {
                s.setFilesTouchedJson(objectMapper.writeValueAsString(files));
                s.setFilesTouchedCount(files.size());
            } catch (Exception e) {
                log.debug("files_touched update failed for session {}: {}", s.getId(), e.getMessage());
            }
        }
    }

    /// A session's files_touched list
    private List<String> sessionFiles(Session s) {
        String json = s.getFilesTouchedJson();
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    /// A checkpoint's share of a commit's changed lines (see CommitLineSplitter), or null if the commit cannot be read
    /// @param originals the commits it absorbed when it is a squash merge, else empty
    private CheckpointGitReader.LineStats shareOf(Long repoId, String commitSha, String checkpointId, List<String> sharers,
                                                 List<SourceCommit> originals,
                                                 Map<String, Map<String, CheckpointGitReader.LineStats>> fileStatsBySha,
                                                 java.util.function.Function<String, Set<String>> touchedOf) {
        java.util.function.Function<String, Map<String, CheckpointGitReader.LineStats>> statsOf = commit ->
                fileStatsBySha.computeIfAbsent(commit, sha -> gitReader.getCommitFileLineStats(repoId, sha).orElse(null));
        Map<String, CheckpointGitReader.LineStats> fileStats = statsOf.apply(commitSha);
        if (fileStats == null) {
            return null;
        }
        if (sharers.size() <= 1 && originals.isEmpty()) {
            return CommitLineSplitter.split(fileStats, List.of(checkpointId), Map.of()).get(checkpointId);
        }
        Map<String, Set<String>> touched = new HashMap<>();
        for (String id : sharers) {
            touched.put(id, touchedOf.apply(id));
        }
        if (originals.isEmpty()) {
            return CommitLineSplitter.split(fileStats, sharers, touched).get(checkpointId);
        }
        List<CommitLineSplitter.Original> parts = originals.stream()
                .map(o -> new CommitLineSplitter.Original(Optional.ofNullable(statsOf.apply(o.sha())).orElse(Map.of()), o.ids()))
                .toList();
        return CommitLineSplitter.splitSquash(fileStats, sharers, touched, parts).get(checkpointId);
    }

    private String getLastProcessedCommitSha(Long repoId, String branch) {
        return syncStateRepository.findByRepoIdAndBranch(repoId, branch)
                .map(CheckpointSyncState::getLastProcessedCommitSha)
                .orElse(null);
    }

    @Transactional
    protected Checkpoint upsertCheckpoint(Long repoId, String commitSha, String commitMessage, String commitAuthorName, long commitTime, CheckpointParseResult parsed, CheckpointGitReader.LineStats lineStats) {
        Checkpoint entity = checkpointRepository.findByRepoIdAndCheckpointId(repoId, parsed.getCheckpointId())
                .orElse(new Checkpoint());
        Repo repo = repoRepository.findById(repoId).orElse(null);
        entity.setCheckpointId(parsed.getCheckpointId());
        entity.setRepoId(repoId);
        entity.setRepoName(repo != null ? repo.getName() : null);
        entity.setBranch(parsed.getBranch());
        entity.setCommitSha(commitSha);
        entity.setCommitMessage(commitMessage);
        entity.setCommitAuthorName(commitAuthorName);
        entity.setCommitTime(commitTime);
        entity.setCheckpointsCount(parsed.getCheckpointsCount());
        entity.setFilesTouched(parsed.getFilesTouched());
        entity.setAdditions(lineStats != null ? lineStats.additions() : null);
        entity.setDeletions(lineStats != null ? lineStats.deletions() : null);
        entity.setTokenUsage(parsed.getTokenUsage());
        entity.setAgent(parsed.getAgent());
        return checkpointRepository.save(entity);
    }

    /// Upsert sessions for a checkpoint from metadata branch. Sessions array only (tasks/ excluded).
    /// @return the ids of the sessions saved
    private List<Long> upsertSessionsForCheckpoint(Long repoId, String metadataRevision, String checkpointMetaJson, Long checkpointId) {
        List<Long> saved = new ArrayList<>();
        List<String> metadataPaths = metadataParser.getSessionMetadataPaths(checkpointMetaJson);
        for (int i = 0; i < metadataPaths.size(); i++) {
            String metaPath = metadataPaths.get(i);
            Optional<String> metaOpt = gitReader.getFileContent(repoId, metadataRevision, metaPath);
            if (metaOpt.isEmpty()) {
                log.debug("Session metadata not found: repoId={}, path={}", repoId, metaPath);
                continue;
            }
            SessionParseResult parsed = sessionMetadataParser.parse(metaOpt.get());
            if (parsed == null) {
                continue;
            }
            parsed.setSessionIndex(i);
            String promptPath = metadataParser.getSessionPromptPath(checkpointMetaJson, i);
            String promptPreview = null;
            if (StrUtil.isNotBlank(promptPath)) {
                Optional<String> promptOpt = gitReader.getFileContent(repoId, metadataRevision, promptPath);
                promptPreview = sessionMetadataParser.getLastPrompt(promptOpt.orElse(null));
            }
            parsed.setPromptPreview(promptPreview);

            Session session = sessionRepository.findByCheckpointIdAndSessionIndex(checkpointId, i).orElse(new Session());
            session.setCheckpointId(checkpointId);
            session.setSessionIndex(i);
            copyParseResultToSession(parsed, session);
            saved.add(sessionRepository.save(session).getId());
        }
        return saved;
    }

    private void copyParseResultToSession(SessionParseResult from, Session to) {
        to.setSessionId(from.getSessionId());
        to.setStrategy(from.getStrategy());
        to.setSessionCreatedAt(from.getSessionCreatedAt());
        to.setBranch(from.getBranch());
        to.setCheckpointsCount(from.getCheckpointsCount());
        to.setFilesTouchedCount(from.getFilesTouchedCount());
        to.setFilesTouchedJson(from.getFilesTouchedJson());
        to.setAgent(from.getAgent());
        to.setInputTokens(from.getInputTokens());
        to.setOutputTokens(from.getOutputTokens());
        to.setCacheCreationTokens(from.getCacheCreationTokens());
        to.setCacheReadTokens(from.getCacheReadTokens());
        to.setModel(from.getModel());
        to.setTurnCount(from.getTurnCount());
        to.setApiCallCount(from.getApiCallCount());
        to.setAgentLines(from.getAgentLines());
        to.setHumanAdded(from.getHumanAdded());
        to.setHumanModified(from.getHumanModified());
        to.setHumanRemoved(from.getHumanRemoved());
        to.setTotalCommitted(from.getTotalCommitted());
        to.setAgentPercentage(from.getAgentPercentage());
        to.setPromptPreview(from.getPromptPreview());
    }

    private void updateSyncStateSuccess(Long repoId, String branch, String lastProcessedCommitSha, long now) {
        CheckpointSyncState state = syncStateRepository.findByRepoIdAndBranch(repoId, branch).orElseGet(() -> {
            CheckpointSyncState s = new CheckpointSyncState();
            s.setRepoId(repoId);
            s.setBranch(branch);
            s.setCreatedAt(now);
            return s;
        });
        state.setLastProcessedCommitSha(lastProcessedCommitSha);
        state.setLastSyncAt(now);
        state.setLastError(null);
        state.setUpdatedAt(now);
        syncStateRepository.save(state);
    }
}

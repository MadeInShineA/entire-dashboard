package com.mzfuture.entire.checkpoint.service.impl;

import cn.hutool.core.util.StrUtil;
import com.mzfuture.entire.checkpoint.config.CheckpointSyncProperties;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointSyncState;
import com.mzfuture.entire.checkpoint.git.CheckpointBranchChooser;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.git.CheckpointTrailer;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.parser.CheckpointMetadataParser;
import com.mzfuture.entire.checkpoint.parser.CheckpointParseResult;
import com.mzfuture.entire.checkpoint.parser.SessionMetadataParser;
import com.mzfuture.entire.checkpoint.parser.SessionParseResult;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointSyncStateRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.CheckpointSyncService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
public class CheckpointSyncServiceImpl implements CheckpointSyncService {

    private final RepoRepository repoRepository;
    private final CheckpointSyncStateRepository syncStateRepository;
    private final CheckpointRepository checkpointRepository;
    private final SessionRepository sessionRepository;
    private final GitSyncService gitSyncService;
    private final CheckpointGitReader gitReader;
    private final CheckpointMetadataParser metadataParser;
    private final SessionMetadataParser sessionMetadataParser;
    private final CheckpointSyncProperties syncProperties;

    public CheckpointSyncServiceImpl(
            RepoRepository repoRepository,
            CheckpointSyncStateRepository syncStateRepository,
            CheckpointRepository checkpointRepository,
            SessionRepository sessionRepository,
            GitSyncService gitSyncService,
            CheckpointGitReader gitReader,
            CheckpointMetadataParser metadataParser,
            SessionMetadataParser sessionMetadataParser,
            CheckpointSyncProperties syncProperties) {
        this.repoRepository = repoRepository;
        this.syncStateRepository = syncStateRepository;
        this.checkpointRepository = checkpointRepository;
        this.sessionRepository = sessionRepository;
        this.gitSyncService = gitSyncService;
        this.gitReader = gitReader;
        this.metadataParser = metadataParser;
        this.sessionMetadataParser = sessionMetadataParser;
        this.syncProperties = syncProperties;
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

        // Commits a checkpoint lists under linked_commits: a reset or squash can leave them without a trailer
        Map<String, String> linkedCheckpointBySha = new HashMap<>();
        checkpointRefs.forEach((id, refSha) -> gitReader.getFileContent(repoId, refSha, "metadata.json")
                .ifPresent(json -> metadataParser.parseLinkedCommitShas(json)
                        .forEach(sha -> linkedCheckpointBySha.putIfAbsent(sha, id))));

        // Group the commits by checkpoint: one checkpoint can be on several commits (rebase, cherry-pick) and a
        // commit on several branches, but it is stored once, so its commit and branch are chosen below
        Map<String, Map<String, CheckpointGitReader.CommitInfo>> commitsByCheckpoint = new LinkedHashMap<>();
        for (CheckpointGitReader.CommitInfo commit : allCommits) {
            String checkpointId = parseTrailer(commit.fullMessage());
            if (checkpointId == null) {
                checkpointId = linkedCheckpointBySha.get(commit.commitSha());
            }
            if (checkpointId != null) {
                commitsByCheckpoint.computeIfAbsent(checkpointId, k -> new LinkedHashMap<>())
                        .putIfAbsent(commit.commitSha(), commit);
            }
        }

        // Distance of every commit from each branch tip, computed once and only if a checkpoint needs it
        Map<String, Map<String, Integer>> distancesByBranch = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, CheckpointGitReader.CommitInfo>> entry : commitsByCheckpoint.entrySet()) {
            String checkpointId = entry.getKey();
            Map<String, CheckpointGitReader.CommitInfo> commits = entry.getValue();
            Optional<CheckpointGitReader.CheckpointLocation> locOpt =
                    CheckpointGitReader.locateCheckpoint(checkpointId, checkpointRefs);
            if (locOpt.isEmpty()) {
                log.debug("Checkpoint storage not found: repoId={}, checkpointId={}", repoId, checkpointId);
                continue;
            }
            String checkpointRevision = locOpt.get().revision();
            String path = locOpt.get().basePath() + "metadata.json";
            Optional<String> metaOpt = gitReader.getFileContent(repoId, checkpointRevision, path);
            if (metaOpt.isEmpty()) {
                log.debug("Checkpoint metadata not found: repoId={}, checkpointId={}, path={}", repoId, checkpointId, path);
                continue;
            }
            String metaJson = metaOpt.get();
            CheckpointParseResult parsed = metadataParser.parseCheckpointMetadata(metaJson);
            if (parsed == null || parsed.getCheckpointId() == null) {
                continue;
            }

            // The commit stored by an earlier sync competes too: an incremental walk only sees new commits
            checkpointRepository.findByRepoIdAndCheckpointId(repoId, parsed.getCheckpointId())
                    .filter(existing -> existing.getCommitSha() != null && !commits.containsKey(existing.getCommitSha()))
                    .ifPresent(existing -> commits.put(existing.getCommitSha(), new CheckpointGitReader.CommitInfo(
                            existing.getCommitSha(), existing.getCommitMessage(), existing.getCommitAuthorName(),
                            existing.getCommitTime() != null ? existing.getCommitTime() : 0L)));
            if (distancesByBranch.isEmpty()) {
                contentBranches.forEach(b -> distancesByBranch.put(b, gitReader.commitDistancesFromTip(repoId, b)));
            }
            Optional<CheckpointBranchChooser.Choice> choice =
                    CheckpointBranchChooser.choose(commits.keySet(), distancesByBranch, defaultBranch);
            CheckpointGitReader.CommitInfo commit;
            if (choice.isPresent()) {
                commit = commits.get(choice.get().commitSha());
                parsed.setBranch(choice.get().branch());
            } else {
                // No branch contains any of the commits (should not happen: they were just walked)
                commit = commits.values().iterator().next();
                if (StrUtil.isBlank(parsed.getBranch())) {
                    parsed.setBranch(commitBranch.get(commit.commitSha()));
                }
            }

            String lastSessionPath = metadataParser.getLastSessionMetadataPath(metaJson);
            if (StrUtil.isNotBlank(lastSessionPath)) {
                Optional<String> sessionMeta = gitReader.getFileContent(repoId, checkpointRevision, lastSessionPath);
                parsed.setAgent(sessionMeta.map(metadataParser::parseSessionAgent).orElse(null));
            }
            CheckpointGitReader.LineStats lineStats = gitReader.getCommitLineStats(repoId, commit.commitSha()).orElse(null);
            Checkpoint savedCheckpoint = upsertCheckpoint(repoId, commit.commitSha(), commit.fullMessage(), commit.authorName(), commit.commitTime(), parsed, lineStats);
            upsertSessionsForCheckpoint(repoId, checkpointRevision, metaJson, savedCheckpoint.getId());
        }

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
    private static AppException failure(String step, Exception e) {
        String message = step + ": " + SecretMasker.mask(e.getMessage());
        if (e instanceof AppException app) {
            return new AppException(app.getStatus(), app.getCode(), message);
        }
        return Errors.INTERNAL_ERROR.toException("{}", message);
    }

    private String parseTrailer(String fullMessage) {
        return CheckpointTrailer.lastCheckpointId(fullMessage);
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
    private void upsertSessionsForCheckpoint(Long repoId, String metadataRevision, String checkpointMetaJson, Long checkpointId) {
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
                promptPreview = sessionMetadataParser.getFirstLineOfPrompt(promptOpt.orElse(null));
            }
            parsed.setPromptPreview(promptPreview);

            Session session = sessionRepository.findByCheckpointIdAndSessionIndex(checkpointId, i).orElse(new Session());
            session.setCheckpointId(checkpointId);
            session.setSessionIndex(i);
            copyParseResultToSession(parsed, session);
            sessionRepository.save(session);
        }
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

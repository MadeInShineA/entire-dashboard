package com.mzfuture.entire.checkpoint.service;

import com.mzfuture.entire.checkpoint.dto.response.AutoSyncResultDTO;
import com.mzfuture.entire.common.exception.AppException;
import com.mzfuture.entire.common.util.SecretMasker;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/// Entry point for every checkpoint sync (scheduled job, manual Sync, automatic sync on dashboard load).
/// Serializes syncs per repository so two never work on the same clone at once. The lock is taken
/// outside {@link CheckpointSyncService#syncRepo}'s transaction, so it is only released after the commit.
@Slf4j
@Service
public class CheckpointSyncCoordinator {

    private final CheckpointSyncService syncService;
    private final RepoRepository repoRepository;
    private final Map<Long, ReentrantLock> locks = new ConcurrentHashMap<>();
    /// Last automatic attempt per repository, successful or not, so a failing repository is not retried on every page load
    private final Map<Long, Long> lastAutoAttempt = new ConcurrentHashMap<>();
    /// Last failure per repository, still reported while the repository is skipped (cleared by a successful sync)
    private final Map<Long, String> lastFailure = new ConcurrentHashMap<>();

    public CheckpointSyncCoordinator(CheckpointSyncService syncService, RepoRepository repoRepository) {
        this.syncService = syncService;
        this.repoRepository = repoRepository;
    }

    /// Sync one repository, waiting for a sync of it already running. Throws like {@link CheckpointSyncService#syncRepo}.
    public void syncRepo(Long repoId, boolean fullScan) {
        ReentrantLock lock = lockOf(repoId);
        lock.lock();
        try {
            syncService.syncRepo(repoId, fullScan);
            lastFailure.remove(repoId);
        } catch (RuntimeException e) {
            lastFailure.put(repoId, e instanceof AppException ? e.getMessage() : SecretMasker.mask(e.getMessage()));
            throw e;
        } finally {
            lock.unlock();
        }
    }

    /// Sync every repository; a failing one is logged and the others still run.
    public void syncAllRepos(boolean fullScan) {
        for (Repo repo : repoRepository.findAll()) {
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

    /// Sync the repositories neither synced nor tried in the last `minAgeMs`; one already syncing is waited for
    /// and its outcome reported.
    /// Cheap to call often (e.g. on every dashboard load): recent repositories are not touched.
    public AutoSyncResultDTO syncStale(long minAgeMs) {
        AutoSyncResultDTO result = new AutoSyncResultDTO();
        long now = System.currentTimeMillis();
        for (Repo repo : repoRepository.findAll()) {
            Long id = repo.getId();
            long lastSync = repo.getLastSuccessfulSyncAt() != null ? repo.getLastSuccessfulSyncAt() : 0L;
            long lastTry = lastAutoAttempt.getOrDefault(id, 0L);
            if (now - Math.max(lastSync, lastTry) < minAgeMs) {
                result.setSkipped(result.getSkipped() + 1);
                String failure = lastFailure.get(id);
                if (failure != null) {
                    result.getFailed().add(failure(repo, failure));
                }
                continue;
            }
            ReentrantLock lock = lockOf(id);
            if (!lock.tryLock()) {
                // Another sync of this repository is running (scheduled job, startup, Sync button):
                // wait for it and report its outcome instead of syncing again
                lock.lock();
                try {
                    Long after = repoRepository.findById(id).map(Repo::getLastSuccessfulSyncAt).orElse(null);
                    String failure = lastFailure.get(id);
                    if (after != null && after > lastSync) {
                        result.getSynced().add(id);
                    } else if (failure != null) {
                        result.getFailed().add(failure(repo, failure));
                    } else {
                        result.setSkipped(result.getSkipped() + 1);
                    }
                } finally {
                    lock.unlock();
                }
                continue;
            }
            try {
                lastAutoAttempt.put(id, now);
                syncService.syncRepo(id, false);
                lastFailure.remove(id);
                result.getSynced().add(id);
            } catch (Exception e) {
                String message = e instanceof AppException ? e.getMessage() : SecretMasker.mask(e.getMessage());
                log.warn("Automatic checkpoint sync failed for repoId={}: {}", id, message);
                lastFailure.put(id, message);
                result.getFailed().add(failure(repo, message));
            } finally {
                lock.unlock();
            }
        }
        return result;
    }

    private static AutoSyncResultDTO.Failure failure(Repo repo, String message) {
        AutoSyncResultDTO.Failure f = new AutoSyncResultDTO.Failure();
        f.setRepoId(repo.getId());
        f.setRepoName(repo.getName());
        f.setMessage(message);
        return f;
    }

    private ReentrantLock lockOf(Long repoId) {
        return locks.computeIfAbsent(repoId, k -> new ReentrantLock());
    }
}

package com.mzfuture.entire.gitsync.service.impl;

import cn.hutool.core.io.FileUtil;
import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitsync.dto.response.GitStatusDTO;
import com.mzfuture.entire.gitsync.dto.response.PullResult;
import com.mzfuture.entire.gitsync.service.GitOperationService;
import com.mzfuture.entire.common.exception.AppException;
import com.mzfuture.entire.common.exception.Errors;
import com.mzfuture.entire.common.util.SecretMasker;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PullCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/// Git operation service implementation
@Slf4j
@Service
public class GitOperationServiceImpl implements GitOperationService {

    private final GitProperties gitProperties;

    // Repository operation lock, preventing concurrent operations on the same repository
    private final ConcurrentHashMap<Long, ReentrantLock> repoLocks = new ConcurrentHashMap<>();

    public GitOperationServiceImpl(GitProperties gitProperties) {
        this.gitProperties = gitProperties;
    }

    @Override
    public String cloneRepository(Long repoId, String authUrl, String branch) {
        return cloneRepository(repoId, authUrl, branch, -1);
    }

    @Override
    public String cloneRepository(Long repoId, String authUrl, String branch, int depth) {
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            String localPath = getLocalRepositoryPath(repoId);
            File repoDir = new File(localPath);

            // If directory already exists, delete first
            if (repoDir.exists()) {
                FileUtil.del(repoDir);
            }

            // Create directory
            repoDir.mkdirs();

            int effectiveDepth = depth < 0 ? gitProperties.getCloneDepth() : depth;
            log.info("Starting to clone repository: repoId={}, branch={}, path={}, depth={}", repoId, branch, localPath, effectiveDepth);

            // Parse token for authentication
            CredentialsProvider credentials = parseCredentials(authUrl);

            // Clone from the URL without its credentials: JGit stores the clone URL as remote.origin.url,
            // and a token there would sit in .git/config in clear text
            CloneCommand clone = Git.cloneRepository()
                    .setURI(withoutCredentials(authUrl))
                    .setDirectory(repoDir)
                    .setBranch(branch)
                    .setBranchesToClone(List.of("refs/heads/" + branch))
                    .setTimeout(gitProperties.getTimeoutSeconds());
            if (effectiveDepth > 0) {
                clone.setDepth(effectiveDepth);
            }

            if (credentials != null) {
                clone.setCredentialsProvider(credentials);
            }

            clone.call();

            log.info("Repository cloned successfully: repoId={}, path={}", repoId, localPath);
            return localPath;

        } catch (GitAPIException e) {
            throw gitFailure("Failed to clone repository", "repoId=" + repoId, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public PullResult pullRepository(Long repoId, String authUrl, String branch) {
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            String localPath = getLocalRepositoryPath(repoId);
            File repoDir = new File(localPath);

            if (!repoDir.exists()) {
                throw Errors.INTERNAL_ERROR.toException("Local repository does not exist: " + localPath);
            }

            log.info("Starting to pull repository updates: repoId={}, branch={}", repoId, branch);

            // Parse token for authentication
            CredentialsProvider credentials = parseCredentials(authUrl);

            try (Git git = Git.open(repoDir)) {
                // First checkout target branch
                git.checkout().setName(branch).call();

                // Pull updates
                PullCommand pull = git.pull()
                        .setRemoteBranchName(branch)
                        .setTimeout(gitProperties.getTimeoutSeconds());

                if (credentials != null) {
                    pull.setCredentialsProvider(credentials);
                }

                org.eclipse.jgit.api.PullResult pullResult = pull.call();

                // Get latest commit information
                RevCommit latestCommit = getLatestCommit(git);

                boolean hasUpdate = pullResult.getMergeResult() != null
                        && pullResult.getMergeResult().getMergeStatus().isSuccessful();

                log.info("Repository pull completed: repoId={}, hasUpdate={}", repoId, hasUpdate);

                return PullResult.builder()
                        .updated(hasUpdate)
                        .commitId(latestCommit != null ? latestCommit.getName() : null)
                        .commitMessage(latestCommit != null ? latestCommit.getShortMessage() : null)
                        .author(latestCommit != null ? latestCommit.getAuthorIdent().getName() : null)
                        .commitTime(latestCommit != null ? latestCommit.getCommitTime() * 1000L : null)
                        .build();
            }

        } catch (IOException | GitAPIException e) {
            throw gitFailure("Failed to pull repository", "repoId=" + repoId, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public GitStatusDTO getRepositoryStatus(Long repoId) {
        String localPath = getLocalRepositoryPath(repoId);
        File repoDir = new File(localPath);

        GitStatusDTO status = new GitStatusDTO();
        status.setRepoId(repoId);
        status.setLocalPath(localPath);
        status.setExists(repoDir.exists() && new File(localPath + "/.git").exists());

        if (!status.getExists()) {
            return status;
        }

        try (Git git = Git.open(repoDir)) {
            Repository repository = git.getRepository();

            // Get current branch
            Ref head = repository.exactRef("HEAD");
            if (head != null && head.isSymbolic()) {
                String branchName = Repository.shortenRefName(head.getTarget().getName());
                status.setCurrentBranch(branchName);
            }

            // Get latest commit
            RevCommit latestCommit = getLatestCommit(git);
            if (latestCommit != null) {
                status.setCommitId(latestCommit.getName());
                status.setCommitMessage(latestCommit.getShortMessage());
                status.setLastCommitTime(latestCommit.getCommitTime() * 1000L);
            }

        } catch (IOException e) {
            log.warn("Failed to get repository status: repoId={}, error={}", repoId, e.getMessage());
        }

        return status;
    }

    @Override
    public boolean isRepositoryExists(Long repoId) {
        String localPath = getLocalRepositoryPath(repoId);
        File repoDir = new File(localPath);
        File gitDir = new File(localPath + "/.git");
        return repoDir.exists() && gitDir.exists();
    }

    @Override
    public boolean isShallow(Long repoId) {
        return new File(getLocalRepositoryPath(repoId), ".git/shallow").exists();
    }

    @Override
    public String getLocalRepositoryPath(Long repoId) {
        String dataPath = gitProperties.getDataPath();
        // Ensure path ends with /
        if (!dataPath.endsWith("/") && !dataPath.endsWith("\\")) {
            dataPath = dataPath + "/";
        }
        return dataPath + repoId;
    }

    @Override
    public boolean deleteRepository(Long repoId) {
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            String localPath = getLocalRepositoryPath(repoId);
            File repoDir = new File(localPath);

            if (!repoDir.exists()) {
                return true;
            }

            log.info("Deleting local repository: repoId={}, path={}", repoId, localPath);
            return FileUtil.del(repoDir);

        } finally {
            lock.unlock();
        }
    }

    @Override
    public void fetchBranches(Long repoId, String authUrl, List<String> branchNames) {
        if (branchNames == null || branchNames.isEmpty()) {
            return;
        }
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            String localPath = getLocalRepositoryPath(repoId);
            File repoDir = new File(localPath);
            if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
                throw Errors.INTERNAL_ERROR.toException("Local repository does not exist: " + localPath);
            }
            CredentialsProvider credentials = parseCredentials(authUrl);
            List<RefSpec> refSpecs = new ArrayList<>();
            for (String branch : branchNames) {
                // Force ("+"): a rewritten/force-pushed remote branch must replace the local copy
                refSpecs.add(new RefSpec("+refs/heads/" + branch + ":refs/heads/" + branch));
            }
            try (Git git = Git.open(repoDir)) {
                removeCredentialsFromOrigin(git.getRepository());
                // Fetch from the given URL, not the clone's "origin": checkpoints may live in a separate
                // repository (Entire CLI checkpoint_remote). The token goes through the credentials provider
                // only: a URL carrying it would be written to .git/FETCH_HEAD
                FetchCommand fetch = git.fetch()
                        .setRemote(withoutCredentials(authUrl))
                        .setRefSpecs(refSpecs)
                        .setTimeout(gitProperties.getTimeoutSeconds());
                if (credentials != null) {
                    fetch.setCredentialsProvider(credentials);
                }
                fetch.call();
                log.info("Fetch branches completed: repoId={}, branches={}", repoId, branchNames.size());
            }
        } catch (IOException | GitAPIException e) {
            throw gitFailure("Failed to fetch branches", "repoId=" + repoId, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<String> deleteLocalBranchesExcept(Long repoId, Collection<String> branchesToKeep) {
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            File repoDir = new File(getLocalRepositoryPath(repoId));
            if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
                return List.of();
            }
            List<String> deleted = new ArrayList<>();
            try (Git git = Git.open(repoDir)) {
                Repository repository = git.getRepository();
                String current = repository.getFullBranch();
                for (Ref ref : repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
                    String name = Repository.shortenRefName(ref.getName());
                    if (branchesToKeep.contains(name)) {
                        continue;
                    }
                    if (ref.getName().equals(current)) {
                        // A checked-out branch cannot be deleted: detach HEAD at its commit first
                        RefUpdate detach = repository.updateRef(Constants.HEAD, true);
                        detach.setNewObjectId(ref.getObjectId());
                        detach.forceUpdate();
                    }
                    RefUpdate update = repository.updateRef(ref.getName());
                    update.setForceUpdate(true);
                    RefUpdate.Result result = update.delete();
                    if (result == RefUpdate.Result.FORCED || result == RefUpdate.Result.FAST_FORWARD
                            || result == RefUpdate.Result.NO_CHANGE) {
                        deleted.add(name);
                    } else {
                        log.warn("Could not delete local branch: repoId={}, branch={}, result={}", repoId, name, result);
                    }
                }
            }
            if (!deleted.isEmpty()) {
                log.info("Deleted local branches gone from the remote: repoId={}, branches={}", repoId, deleted);
            }
            return deleted;
        } catch (IOException e) {
            throw gitFailure("Failed to delete local branches", "repoId=" + repoId, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void fetchRefSpecs(Long repoId, String authUrl, List<String> refSpecs) {
        if (refSpecs == null || refSpecs.isEmpty()) {
            return;
        }
        ReentrantLock lock = getRepoLock(repoId);
        lock.lock();
        try {
            String localPath = getLocalRepositoryPath(repoId);
            File repoDir = new File(localPath);
            if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
                throw Errors.INTERNAL_ERROR.toException("Local repository does not exist: " + localPath);
            }
            CredentialsProvider credentials = parseCredentials(authUrl);
            List<RefSpec> specs = refSpecs.stream().map(RefSpec::new).toList();
            try (Git git = Git.open(repoDir)) {
                // Fetch from the given URL, not the clone's "origin" (see fetchBranches)
                FetchCommand fetch = git.fetch()
                        .setRemote(withoutCredentials(authUrl))
                        .setRefSpecs(specs)
                        .setRemoveDeletedRefs(true)
                        .setTimeout(gitProperties.getTimeoutSeconds());
                if (credentials != null) {
                    fetch.setCredentialsProvider(credentials);
                }
                fetch.call();
                log.info("Fetch refspecs completed: repoId={}, refSpecs={}", repoId, refSpecs);
            }
        } catch (IOException | GitAPIException e) {
            throw gitFailure("Failed to fetch refs", "repoId=" + repoId, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<String> listRemoteRefs(String authUrl, String prefix) {
        try {
            CredentialsProvider credentials = parseCredentials(authUrl);
            // heads=false and tags=false means no filtering: every advertised ref is returned
            Collection<Ref> refs = Git.lsRemoteRepository()
                    .setRemote(withoutCredentials(authUrl))
                    .setCredentialsProvider(credentials)
                    .setHeads(false)
                    .setTags(false)
                    .setTimeout(gitProperties.getTimeoutSeconds())
                    .call();
            return refs.stream()
                    .map(Ref::getName)
                    .filter(name -> prefix == null || name.startsWith(prefix))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (GitAPIException e) {
            throw gitFailure("Failed to list remote refs", "prefix=" + prefix, e);
        }
    }

    @Override
    public List<String> listRemoteBranches(String authUrl) {
        try {
            CredentialsProvider credentials = parseCredentials(authUrl);
            Collection<Ref> refs = Git.lsRemoteRepository()
                    .setRemote(withoutCredentials(authUrl))
                    .setCredentialsProvider(credentials)
                    .setHeads(true)
                    .setTags(false)
                    .setTimeout(gitProperties.getTimeoutSeconds())
                    .call();

            return refs.stream()
                    .map(ref -> Repository.shortenRefName(ref.getName()))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (GitAPIException e) {
            throw gitFailure("Failed to get remote branch list", null, e);
        }
    }

    @Override
    public Optional<String> getRemoteDefaultBranch(String authUrl) {
        try {
            Map<String, Ref> refs = Git.lsRemoteRepository()
                    .setRemote(withoutCredentials(authUrl))
                    .setCredentialsProvider(parseCredentials(authUrl))
                    .setTimeout(gitProperties.getTimeoutSeconds())
                    .callAsMap();
            Ref head = refs.get(Constants.HEAD);
            if (head == null) {
                return Optional.empty();
            }
            if (head.isSymbolic()) {
                return Optional.of(Repository.shortenRefName(head.getTarget().getName()));
            }
            // The server did not say which branch HEAD is: pick among the branches at HEAD's commit
            List<String> atHead = refs.values().stream()
                    .filter(r -> r.getName().startsWith(Constants.R_HEADS))
                    .filter(r -> head.getObjectId() != null && head.getObjectId().equals(r.getObjectId()))
                    .map(r -> Repository.shortenRefName(r.getName()))
                    .sorted()
                    .toList();
            for (String preferred : List.of("main", "master")) {
                if (atHead.contains(preferred)) {
                    return Optional.of(preferred);
                }
            }
            return atHead.stream().findFirst();
        } catch (GitAPIException e) {
            log.warn("Could not read the remote default branch: {}", SecretMasker.mask(e.getMessage()));
            return Optional.empty();
        }
    }

    /// Log a git failure and convert it to an AppException that is safe to show to the user.
    ///
    /// JGit copies the auth URL (token included) into its messages, all along the cause chain, so the message
    /// is masked and the raw exception is never logged or attached as a cause.
    private AppException gitFailure(String action, String context, Exception e) {
        String detail = SecretMasker.mask(e.getMessage());
        log.error("{}{}: error={}", action, context != null ? " (" + context + ")" : "", detail);
        boolean remote = e instanceof TransportException;
        String message = action + ": " + detail + (remote ? accessHint(detail) : "");
        return (remote ? Errors.GIT_REMOTE_ERROR : Errors.INTERNAL_ERROR).toException("{}", message);
    }

    /// Explain the usual cause of a rejected git request: a token that is valid but cannot read the repository
    private static String accessHint(String detail) {
        String lower = detail == null ? "" : detail.toLowerCase();
        boolean denied = lower.contains("not permitted") || lower.contains("not authorized")
                || lower.contains("authentication is required") || lower.contains("auth fail")
                || lower.contains("repository not found") || lower.contains("403") || lower.contains("401");
        return denied
                ? ". The access token was rejected or cannot read this repository: check that it has access to it"
                  + " with read permission on its contents (GitHub fine-grained token: add the repository under"
                  + " Repository access and set Contents to Read-only)."
                : "";
    }

    /// Get repository operation lock
    private ReentrantLock getRepoLock(Long repoId) {
        return repoLocks.computeIfAbsent(repoId, k -> new ReentrantLock());
    }

    /// The URL without its user info (the token): credentials travel through the CredentialsProvider instead,
    /// so they never land in .git/config, .git/FETCH_HEAD or JGit error messages
    static String withoutCredentials(String authUrl) {
        try {
            URIish uri = new URIish(authUrl);
            if (uri.getUser() == null && uri.getPass() == null) {
                return authUrl;
            }
            return uri.setUser(null).setPass(null).toString();
        } catch (URISyntaxException e) {
            return authUrl;
        }
    }

    /// Clones made before credentials were kept out of the URL have the token in remote.origin.url: remove it
    private static void removeCredentialsFromOrigin(Repository repository) {
        StoredConfig config = repository.getConfig();
        String url = config.getString("remote", "origin", "url");
        if (url == null) {
            return;
        }
        String clean = withoutCredentials(url);
        if (clean.equals(url)) {
            return;
        }
        config.setString("remote", "origin", "url", clean);
        try {
            config.save();
            log.info("Removed credentials from remote.origin.url: {}", repository.getDirectory());
        } catch (IOException e) {
            log.warn("Could not remove credentials from remote.origin.url: {}", e.getMessage());
        }
    }

    /// Parse authentication information
    private CredentialsProvider parseCredentials(String authUrl) {
        // Parse token from URL
        // Format: https://oauth2:token@host/path or https://token@host/path
        try {
            java.net.URL url = new java.net.URL(authUrl);
            String userInfo = url.getUserInfo();
            if (userInfo != null && !userInfo.isEmpty()) {
                String[] parts = userInfo.split(":");
                if (parts.length >= 2) {
                    // oauth2:token format
                    return new UsernamePasswordCredentialsProvider(parts[0], parts[1]);
                } else {
                    // Token-only format
                    return new UsernamePasswordCredentialsProvider(userInfo, "");
                }
            }
        } catch (java.net.MalformedURLException e) {
            log.warn("Failed to parse URL: {}", SecretMasker.mask(authUrl));
        }
        return null;
    }

    /// Get latest commit
    private RevCommit getLatestCommit(Git git) throws IOException {
        try {
            Iterable<RevCommit> commits = git.log().setMaxCount(1).call();
            for (RevCommit commit : commits) {
                return commit;
            }
        } catch (GitAPIException e) {
            log.warn("Failed to get latest commit: {}", e.getMessage());
        }
        return null;
    }
}

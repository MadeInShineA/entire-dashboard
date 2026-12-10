package com.mzfuture.entire.gitsync.service;

import com.mzfuture.entire.gitsync.dto.request.GitSyncParams;
import com.mzfuture.entire.gitsync.dto.request.TokenValidateParams;
import com.mzfuture.entire.gitsync.dto.response.GitBranchesDTO;
import com.mzfuture.entire.gitsync.dto.response.GitSyncResult;
import com.mzfuture.entire.gitsync.dto.response.TokenValidateResult;

import java.util.List;

/// Git sync service interface
/// Provides high-level sync functionality including retry, error handling, etc.
public interface GitSyncService {

    /// Sync repository code
    ///
    /// @param params sync parameters
    /// @return sync result
    GitSyncResult syncRepository(GitSyncParams params);

    /// Sync by Repo ID (using configuration stored in database)
    ///
    /// @param repoId repository ID
    /// @return sync result
    GitSyncResult syncRepositoryById(Long repoId);

    /// Sync by Repo ID with specified branch and clone depth (used for checkpoint sync, etc.)
    ///
    /// @param repoId repository ID
    /// @param branch branch name, null uses default
    /// @param cloneDepth clone depth, 0=full, >0=shallow clone; negative uses global default
    /// @return sync result
    GitSyncResult syncRepositoryById(Long repoId, String branch, int cloneDepth);

    /// Get all branches of repository
    ///
    /// @param repoId repository ID
    /// @return branch list information
    GitBranchesDTO getBranches(Long repoId);

    /// Bring every branch of the repository into the local clone for checkpoint sync (clone first if missing),
    /// and delete local branches the remote no longer has. The legacy entire/checkpoints/v1 branch is skipped.
    ///
    /// @param repoId repository ID
    /// @param cloneDepth clone depth, 0=full, >0=shallow clone; negative uses global default
    /// @return sync result
    GitSyncResult syncRepositoryAllBranchesForCheckpoint(Long repoId, int cloneDepth);

    /// List checkpoint remote ref names under a prefix (e.g. "refs/entire/checkpoints/", used by the Entire CLI "refs" checkpoint backend)
    ///
    /// @param repoId repository ID
    /// @param prefix ref prefix, must end with "/"
    /// @return full ref names
    List<String> listRemoteRefs(Long repoId, String prefix);

    /// Fetch (force-update and prune) every checkpoint remote ref under a prefix into the same local namespace
    ///
    /// @param repoId repository ID
    /// @param prefix ref prefix, must end with "/"
    void fetchRefsByPrefix(Long repoId, String prefix);

    /// Fetch the last commit of pull requests, with their history, as refs/pull/<number>/head. The platform keeps them
    /// after a squash merge, even when the branch is deleted. Numbers that are not pull requests are ignored; does
    /// nothing on platforms other than GitHub.
    ///
    /// @param repoId repository ID
    /// @param numbers pull request numbers
    void fetchPullRequestHeads(Long repoId, java.util.Collection<Integer> numbers);

    /// Validate access token validity (calls platform API)
    ///
    /// @param params webUrl, platform, accessToken
    /// @return validation result
    TokenValidateResult validateToken(TokenValidateParams params);
}

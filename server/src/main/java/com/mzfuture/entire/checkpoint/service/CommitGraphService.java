package com.mzfuture.entire.checkpoint.service;

import com.mzfuture.entire.checkpoint.dto.response.CommitGraphDTO;

import java.util.List;

public interface CommitGraphService {

    /// Commit history of the given branches (all local branches when empty) with linked checkpoints
    /// @param limit maximum number of commits
    /// @param hidePages leave out the branch the repository's static site (GitHub Pages) is published from
    CommitGraphDTO getGraph(Long repoId, List<String> branches, int limit, boolean hidePages);
}

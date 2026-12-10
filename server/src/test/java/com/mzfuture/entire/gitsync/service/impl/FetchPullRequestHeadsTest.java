package com.mzfuture.entire.gitsync.service.impl;

import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.enums.RepositoryPlatform;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import com.mzfuture.entire.gitsync.adapter.GitPlatformAdapter;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FetchPullRequestHeadsTest {

    @Test
    void fetchesTheRequestedPullRequestsThatExist(@TempDir Path tmp) throws Exception {
        Path remote = tmp.resolve("remote");
        RevCommit head;
        try (Git git = Git.init().setDirectory(remote.toFile()).setInitialBranch("main").call()) {
            head = git.commit().setAllowEmpty(true).setMessage("c").setAuthor("t", "t@t").setCommitter("t", "t@t").call();
            for (int number : List.of(8, 9)) {
                RefUpdate ref = git.getRepository().updateRef("refs/pull/" + number + "/head");
                ref.setNewObjectId(head);
                ref.update();
            }
        }
        Git.init().setDirectory(tmp.resolve("data/1").toFile()).call().close();

        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        Repo repo = new Repo();
        repo.setId(1L);
        repo.setPlatform(RepositoryPlatform.GITHUB);
        repo.setWebUrl("unused");
        repo.setAccessToken("token");
        RepoRepository repos = mock(RepoRepository.class);
        when(repos.findById(1L)).thenReturn(Optional.of(repo));
        GitPlatformAdapter adapter = mock(GitPlatformAdapter.class);
        when(adapter.getPlatform()).thenReturn(RepositoryPlatform.GITHUB);
        when(adapter.buildAuthUrl(any(), any())).thenReturn(remote.toUri().toString());

        // 7 is an issue, not a pull request
        new GitSyncServiceImpl(repos, new GitOperationServiceImpl(props), props, List.of(adapter))
                .fetchPullRequestHeads(1L, List.of(7, 8));

        try (Git git = Git.open(tmp.resolve("data/1").toFile())) {
            assertEquals(head, git.getRepository().exactRef("refs/pull/8/head").getObjectId());
            assertNull(git.getRepository().exactRef("refs/pull/9/head"));
        }
    }
}

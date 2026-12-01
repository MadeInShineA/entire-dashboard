package com.mzfuture.entire.gitsync.service.impl;

import com.mzfuture.entire.config.GitProperties;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeleteLocalBranchesTest {

    @TempDir
    Path tmp;

    @Test
    void deletesBranchesGoneFromTheRemoteIncludingTheCheckedOutOne() throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("feature/old").call()) {
            git.commit().setMessage("first").setAllowEmpty(true).setSign(false).call();
            git.branchCreate().setName("main").call();
            git.branchCreate().setName("feature/kept").call();
        }
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        GitOperationServiceImpl ops = new GitOperationServiceImpl(props);

        List<String> deleted = ops.deleteLocalBranchesExcept(1L, List.of("main", "feature/kept"));

        assertEquals(List.of("feature/old"), deleted);
        try (Git git = Git.open(repoDir)) {
            Repository repo = git.getRepository();
            List<String> left = repo.getRefDatabase().getRefsByPrefix(Constants.R_HEADS).stream()
                    .map(Ref::getName).sorted().toList();
            assertEquals(List.of("refs/heads/feature/kept", "refs/heads/main"), left);
            assertTrue(headIsDetached(repo), "HEAD should be detached at the deleted branch's commit");
        }
    }

    private static boolean headIsDetached(Repository repo) throws Exception {
        Ref head = repo.exactRef(Constants.HEAD);
        return head != null && !head.isSymbolic() && head.getObjectId() != null;
    }
}

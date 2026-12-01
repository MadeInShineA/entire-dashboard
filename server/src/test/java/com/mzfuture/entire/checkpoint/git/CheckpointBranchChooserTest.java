package com.mzfuture.entire.checkpoint.git;

import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitsync.service.impl.GitOperationServiceImpl;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// The situation that showed a checkpoint on the wrong branch: feature/croissance-edit built on feature/v0.01,
/// and alphabetically first, took the checkpoint made on feature/v0.01.
class CheckpointBranchChooserTest {

    private static final String V001 = "feature/v0.01";
    private static final String CROISSANCE = "feature/croissance-edit";

    @TempDir
    Path tmp;

    private Git git;
    private CheckpointGitReader reader;
    private RevCommit base;

    @BeforeEach
    void setUp() throws Exception {
        git = Git.init().setDirectory(tmp.resolve("data/1").toFile()).setInitialBranch("main").call();
        base = commit("Set up project structure");
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        reader = new CheckpointGitReader(new GitOperationServiceImpl(props));
    }

    @Test
    void branchBuiltOnAnotherDoesNotTakeItsCheckpoint() throws Exception {
        git.checkout().setCreateBranch(true).setName(V001).call();
        RevCommit first = commit("Add timeline\n\nEntire-Checkpoint: FIRST");
        git.checkout().setCreateBranch(true).setName(CROISSANCE).call();
        RevCommit second = commit("Add stacked chart\n\nEntire-Checkpoint: SECOND");

        assertEquals(V001, choose(Set.of(first.getName())).branch());
        assertEquals(CROISSANCE, choose(Set.of(second.getName())).branch());
    }

    @Test
    void rebasedCopyDoesNotTakeTheOriginalsBranch() throws Exception {
        git.checkout().setCreateBranch(true).setName(V001).call();
        RevCommit original = commit("Add timeline\n\nEntire-Checkpoint: FIRST");
        // croissance-edit rebased onto main: its copy of the commit carries the same trailer
        git.checkout().setCreateBranch(true).setName(CROISSANCE).setStartPoint(base).call();
        // A rebase rewrites the committer time, so the copy is a different commit
        PersonIdent later = new PersonIdent(new PersonIdent("Dev", "dev@example.com"), Instant.now().plusSeconds(60));
        RevCommit copy = git.commit().setMessage("Add timeline\n\nEntire-Checkpoint: FIRST").setCommitter(later)
                .setAllowEmpty(true).setSign(false).call();
        commit("Add stacked chart\n\nEntire-Checkpoint: SECOND");

        CheckpointBranchChooser.Choice choice = choose(Set.of(original.getName(), copy.getName()));
        assertEquals(V001, choice.branch());
        assertEquals(original.getName(), choice.commitSha());
    }

    @Test
    void defaultBranchWinsOnceMerged() throws Exception {
        git.checkout().setCreateBranch(true).setName(V001).call();
        RevCommit first = commit("Add timeline\n\nEntire-Checkpoint: FIRST");
        git.checkout().setCreateBranch(true).setName(CROISSANCE).call();
        commit("Add stacked chart\n\nEntire-Checkpoint: SECOND");
        // Fast-forward main to the top branch, branches not deleted yet
        git.checkout().setName("main").call();
        git.merge().include(git.getRepository().resolve(CROISSANCE)).call();

        assertEquals("main", choose(Set.of(first.getName())).branch());
    }

    @Test
    void noBranchContainsTheCommit() {
        assertTrue(CheckpointBranchChooser.choose(Set.of("0".repeat(40)), distances(), "main").isEmpty());
    }

    private CheckpointBranchChooser.Choice choose(Set<String> shas) {
        return CheckpointBranchChooser.choose(shas, distances(), "main").orElseThrow();
    }

    private Map<String, Map<String, Integer>> distances() {
        Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
        for (String branch : reader.listLocalBranchNames(1L)) {
            result.put(branch, reader.commitDistancesFromTip(1L, branch));
        }
        return result;
    }

    private RevCommit commit(String message) throws Exception {
        return git.commit().setMessage(message).setAllowEmpty(true).setSign(false).call();
    }

    @AfterEach
    void tearDown() {
        git.close();
    }
}

package com.mzfuture.entire.checkpoint.git;

import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitsync.service.impl.GitOperationServiceImpl;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckpointGitReaderBlameTest {

    @Test
    void listFilesAndBlameAttributeLinesToCommits(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        RevCommit first;
        RevCommit second;
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(repoDir.toPath().resolve("a.txt"), "one\ntwo\nthree\n");
            Files.createDirectories(repoDir.toPath().resolve("src"));
            Files.write(repoDir.toPath().resolve("src/bin.dat"), new byte[]{0, 1, 2, 0});
            git.add().addFilepattern(".").call();
            first = git.commit().setMessage("first").setAuthor("alice", "a@a").setCommitter("alice", "a@a").call();

            Files.writeString(repoDir.toPath().resolve("a.txt"), "one\nTWO\nthree\nfour\n");
            git.add().addFilepattern("a.txt").call();
            second = git.commit().setMessage("second").setAuthor("bob", "b@b").setCommitter("bob", "b@b").call();
        }

        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        CheckpointGitReader reader = new CheckpointGitReader(new GitOperationServiceImpl(props));

        assertEquals(List.of("a.txt", "src/bin.dat"), reader.listFiles(1L, "main").files());
        assertFalse(reader.isShallow(1L));

        CheckpointGitReader.BlameData blame = reader.blame(1L, "main", "a.txt", 1000).orElseThrow();
        assertFalse(blame.binary());
        assertEquals(second.getName(), blame.headSha());
        List<String> shas = blame.lines().stream().map(CheckpointGitReader.BlameLine::commitSha).toList();
        assertEquals(List.of(first.getName(), second.getName(), first.getName(), second.getName()), shas);
        assertEquals("TWO", blame.lines().get(1).content());
        assertEquals("bob", blame.lines().get(1).authorName());

        CheckpointGitReader.BlameData truncated = reader.blame(1L, "main", "a.txt", 2).orElseThrow();
        assertTrue(truncated.truncated());
        assertEquals(2, truncated.lines().size());

        assertTrue(reader.blame(1L, "main", "src/bin.dat", 1000).orElseThrow().binary());
        assertTrue(reader.blame(1L, "main", "missing.txt", 1000).isEmpty());
        assertTrue(reader.blame(1L, "main", "src", 1000).isEmpty());

        // The file as it was at an earlier commit, including the line changed since
        CheckpointGitReader.BlameData atFirst = reader.blameAtCommit(1L, first.getName(), "a.txt", 1000).orElseThrow();
        assertEquals(first.getName(), atFirst.headSha());
        assertEquals(List.of("one", "two", "three"), atFirst.lines().stream().map(CheckpointGitReader.BlameLine::content).toList());
        assertTrue(atFirst.lines().stream().allMatch(l -> first.getName().equals(l.commitSha())));
        assertEquals(first.getName(), reader.blameAtCommit(1L, first.getName().substring(0, 7), "a.txt", 1000).orElseThrow().headSha());
        assertTrue(reader.blameAtCommit(1L, "0000000000000000000000000000000000000000", "a.txt", 1000).isEmpty());
        assertTrue(blame.lines().stream().allMatch(l -> l.checkpointIds().isEmpty()));
    }

    @Test
    void findRenamesToHeadFollowsMovesAndIgnoresDeletions(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("Dockerfile"), "FROM alpine\nRUN echo one\nRUN echo two\n");
            Files.writeString(root.resolve("notes.txt"), "a\nb\nc\nd\n");
            Files.writeString(root.resolve("gone.txt"), "x\ny\nz\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("a", "a@a").setCommitter("a", "a@a").call();

            // Moved into a subfolder (as in a squash-merged restructure)
            Files.createDirectories(root.resolve("tools/db-viewer"));
            Files.move(root.resolve("Dockerfile"), root.resolve("tools/db-viewer/Dockerfile"));
            // Moved twice
            Files.createDirectories(root.resolve("docs"));
            Files.move(root.resolve("notes.txt"), root.resolve("docs/notes.txt"));
            // Deleted
            Files.delete(root.resolve("gone.txt"));
            git.add().addFilepattern(".").call();
            git.rm().addFilepattern("Dockerfile").addFilepattern("notes.txt").addFilepattern("gone.txt").call();
            git.commit().setMessage("restructure").setAuthor("a", "a@a").setCommitter("a", "a@a").call();

            Files.move(root.resolve("docs/notes.txt"), root.resolve("docs/README-notes.txt"));
            git.add().addFilepattern(".").call();
            git.rm().addFilepattern("docs/notes.txt").call();
            git.commit().setMessage("rename again").setAuthor("a", "a@a").setCommitter("a", "a@a").call();
        }
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        CheckpointGitReader reader = new CheckpointGitReader(new GitOperationServiceImpl(props));

        assertEquals(
                java.util.Map.of("Dockerfile", "tools/db-viewer/Dockerfile", "notes.txt", "docs/README-notes.txt"),
                reader.findRenamesToHead(1L, "main", List.of("Dockerfile", "notes.txt", "gone.txt")));
    }

    @Test
    void blameExposesTheCheckpointTrailerOfSquashedCommits(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(repoDir.toPath().resolve("a.txt"), "one\n");
            git.add().addFilepattern(".").call();
            // A squash merge: new SHA, same Entire-Checkpoint trailer as the branch commit
            git.commit().setMessage("Squashed (#1)\n\nEntire-Checkpoint: 01M8E76RA7EPN915FJHD0ZV2JT\n\n"
                            + "* second commit\n\nEntire-Checkpoint: 01M8YJ4MEFWXFZNK1PKFMH1W5S\n\nCo-authored-by: x <x@x>")
                    .setAuthor("alice", "a@a").setCommitter("alice", "a@a").call();
        }
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        CheckpointGitReader reader = new CheckpointGitReader(new GitOperationServiceImpl(props));

        CheckpointGitReader.BlameData blame = reader.blame(1L, "main", "a.txt", 1000).orElseThrow();
        assertEquals(List.of("01M8E76RA7EPN915FJHD0ZV2JT", "01M8YJ4MEFWXFZNK1PKFMH1W5S"), blame.lines().get(0).checkpointIds());
    }

    @Test
    void perFileLineStatsAndChangedPaths(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        RevCommit second;
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("a.txt"), "one\ntwo\n");
            Files.writeString(root.resolve("gone.txt"), "x\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("a", "a@a").setCommitter("a", "a@a").call();
            Files.writeString(root.resolve("a.txt"), "one\nTWO\nthree\n");
            Files.writeString(root.resolve("b.txt"), "new\n");
            Files.write(root.resolve("data.db"), new byte[]{0, 1, 10, 2, 0, 10, 3});
            Files.delete(root.resolve("gone.txt"));
            git.add().addFilepattern(".").call();
            git.rm().addFilepattern("gone.txt").call();
            second = git.commit().setMessage("change\n\nEntire-Checkpoint: 01M8E76RA7EPN915FJHD0ZV2JT")
                    .setAuthor("a", "a@a").setCommitter("a", "a@a").call();
        }
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        CheckpointGitReader reader = new CheckpointGitReader(new GitOperationServiceImpl(props));

        var byFile = reader.getCommitFileLineStats(1L, second.getName()).orElseThrow();
        assertEquals(new CheckpointGitReader.LineStats(2, 1), byFile.get("a.txt"));
        assertEquals(new CheckpointGitReader.LineStats(1, 0), byFile.get("b.txt"));
        assertEquals(new CheckpointGitReader.LineStats(0, 1), byFile.get("gone.txt"));
        // Binary files have no lines, as with git diff --numstat
        assertTrue(!byFile.containsKey("data.db"));
        assertEquals(new CheckpointGitReader.LineStats(3, 2), reader.getCommitLineStats(1L, second.getName()).orElseThrow());
        assertEquals(java.util.Set.of("a.txt", "b.txt", "data.db", "gone.txt"), reader.getChangedPaths(1L, second.getName()));

        CheckpointGitReader.CommitInfo info = reader.getCommitInfo(1L, second.getName().substring(0, 10)).orElseThrow();
        assertEquals(second.getName(), info.commitSha());
        assertTrue(info.fullMessage().contains("Entire-Checkpoint"));
        assertTrue(reader.getCommitInfo(1L, "0000000000000000000000000000000000000000").isEmpty());
    }
}

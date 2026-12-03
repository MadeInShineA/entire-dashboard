package com.mzfuture.entire.checkpoint.git;

import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitsync.service.impl.GitOperationServiceImpl;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Entire CLI 0.13+ "refs" checkpoint backend: refs/entire/checkpoints/<shard>/<ulid>, files at tree root.
class CheckpointRefsBackendTest {

    private static final String ULID = "01M7TAEQCJ7PEWZ0R86Y40ER61";
    private static final String REF = CheckpointGitReader.CHECKPOINT_REFS_PREFIX + "61/" + ULID;

    @Test
    void fetchesAndReadsCheckpointFromRefsBackend(@TempDir Path tmp) throws Exception {
        File remoteDir = tmp.resolve("remote").toFile();
        try (Git git = Git.init().setDirectory(remoteDir).setInitialBranch("main").call()) {
            Files.writeString(remoteDir.toPath().resolve("README.md"), "hello\n");
            git.add().addFilepattern("README.md").call();
            git.commit().setMessage("Add readme\n\nEntire-Checkpoint: " + ULID)
                    .setAuthor("t", "t@t").setCommitter("t", "t@t").call();
            writeOrphanCheckpoint(git.getRepository());
        }
        String url = "file://" + remoteDir.getAbsolutePath();

        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        GitOperationServiceImpl ops = new GitOperationServiceImpl(props);

        List<String> remoteRefs = ops.listRemoteRefs(url, CheckpointGitReader.CHECKPOINT_REFS_PREFIX);
        assertEquals(List.of(REF), remoteRefs);

        ops.cloneRepository(1L, url, "main", 0);
        String prefix = CheckpointGitReader.CHECKPOINT_REFS_PREFIX;
        ops.fetchRefSpecs(1L, url, List.of("+" + prefix + "*:" + prefix + "*"));

        CheckpointGitReader reader = new CheckpointGitReader(ops);
        Map<String, String> refs = reader.listCheckpointRefs(1L);
        assertTrue(refs.containsKey(ULID), "checkpoint ref should be fetched locally: " + refs);

        Optional<CheckpointGitReader.CheckpointLocation> loc = CheckpointGitReader.locateCheckpoint(ULID, refs);
        assertTrue(loc.isPresent());
        assertEquals("", loc.get().basePath());
        assertTrue(reader.getFileContent(1L, loc.get().revision(), "metadata.json").orElseThrow().contains(ULID));
        assertEquals("{\"x\":1}\n", reader.getFileContent(1L, loc.get().revision(), "0/full.jsonl").orElseThrow());
    }

    /// Entire CLI checkpoint_remote: commits in the code repository, checkpoint refs in a separate one.
    @Test
    void fetchesCheckpointRefsFromSeparateCheckpointRemote(@TempDir Path tmp) throws Exception {
        File codeDir = tmp.resolve("code").toFile();
        try (Git git = Git.init().setDirectory(codeDir).setInitialBranch("main").call()) {
            Files.writeString(codeDir.toPath().resolve("README.md"), "hello\n");
            git.add().addFilepattern("README.md").call();
            git.commit().setMessage("Add readme\n\nEntire-Checkpoint: " + ULID)
                    .setAuthor("t", "t@t").setCommitter("t", "t@t").call();
        }
        File checkpointsDir = tmp.resolve("checkpoints").toFile();
        try (Git git = Git.init().setDirectory(checkpointsDir).setInitialBranch("main").call()) {
            writeOrphanCheckpoint(git.getRepository());
        }
        String codeUrl = "file://" + codeDir.getAbsolutePath();
        String checkpointsUrl = "file://" + checkpointsDir.getAbsolutePath();

        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        GitOperationServiceImpl ops = new GitOperationServiceImpl(props);
        String prefix = CheckpointGitReader.CHECKPOINT_REFS_PREFIX;

        assertTrue(ops.listRemoteRefs(codeUrl, prefix).isEmpty());
        assertEquals(List.of(REF), ops.listRemoteRefs(checkpointsUrl, prefix));

        ops.cloneRepository(1L, codeUrl, "main", 0);
        ops.fetchRefSpecs(1L, checkpointsUrl, List.of("+" + prefix + "*:" + prefix + "*"));

        CheckpointGitReader reader = new CheckpointGitReader(ops);
        Map<String, String> refs = reader.listCheckpointRefs(1L);
        assertTrue(refs.containsKey(ULID), "checkpoint ref should be fetched from the checkpoint remote: " + refs);
        Optional<CheckpointGitReader.CheckpointLocation> loc = CheckpointGitReader.locateCheckpoint(ULID, refs);
        assertTrue(loc.isPresent());
        assertTrue(reader.getFileContent(1L, loc.get().revision(), "metadata.json").orElseThrow().contains(ULID));
        // The code branch is still the code repository's, untouched by the checkpoint fetch
        assertEquals(1, reader.walkCommitsFromBranch(1L, "main", null).size());
    }

    @Test
    void checkpointWithoutRefIsNotFound() {
        assertTrue(CheckpointGitReader.locateCheckpoint("ae54d67dddc9", Map.of()).isEmpty());
        assertEquals("abc123",
                CheckpointGitReader.locateCheckpoint("ae54d67dddc9", Map.of("ae54d67dddc9", "abc123")).orElseThrow().revision());
    }

    @Test
    void trailerPatternMatchesLegacyAndUlidIds() {
        assertEquals(List.of("c14692dbdbc6"), CheckpointTrailer.checkpointIds("msg\n\nEntire-Checkpoint: c14692dbdbc6\n"));
        assertEquals(List.of(ULID), CheckpointTrailer.checkpointIds("msg\n\nEntire-Checkpoint: " + ULID));
        assertEquals(List.of("c14692dbdbc6", ULID), CheckpointTrailer.checkpointIds("Entire-Checkpoint: c14692dbdbc6\nEntire-Checkpoint: " + ULID));
        assertEquals(List.of(), CheckpointTrailer.checkpointIds("no trailer"));
        assertEquals(List.of(), CheckpointTrailer.checkpointIds(null));
    }

    @Test
    void everyTrailerOfASquashMergeCountsOnce() {
        // GitHub's squash merge message: each merged commit's message in turn, trailers included
        String message = """
                Add the update workflow (#8)

                * feat: Add a tool

                Entire-Checkpoint: 01M8YGNBTWX3RWCF50BRYHBAVA
                Entire-Checkpoint: 01M8YMDMGRM07GZ22PR3RWKRZM

                * docs: Document it

                Entire-Checkpoint: 01M8YMDMGRM07GZ22PR3RWKRZM
                Entire-Checkpoint: 01M8YMP1A29TZCESRWCJDJY6J2

                ---------

                Co-authored-by: Claude <noreply@anthropic.com>
                """;
        assertEquals(List.of("01M8YGNBTWX3RWCF50BRYHBAVA", "01M8YMDMGRM07GZ22PR3RWKRZM", "01M8YMP1A29TZCESRWCJDJY6J2"),
                CheckpointTrailer.checkpointIds(message));
    }

    private static void writeOrphanCheckpoint(Repository repo) throws Exception {
        try (ObjectInserter ins = repo.newObjectInserter()) {
            ObjectId meta = ins.insert(Constants.OBJ_BLOB,
                    ("{\"checkpoint_id\":\"" + ULID + "\",\"sessions\":[{\"metadata\":\"/0/metadata.json\"}]}")
                            .getBytes(StandardCharsets.UTF_8));
            ObjectId full = ins.insert(Constants.OBJ_BLOB, "{\"x\":1}\n".getBytes(StandardCharsets.UTF_8));
            TreeFormatter sessionTree = new TreeFormatter();
            sessionTree.append("full.jsonl", FileMode.REGULAR_FILE, full);
            ObjectId sessionTreeId = ins.insert(sessionTree);
            TreeFormatter root = new TreeFormatter();
            root.append("0", FileMode.TREE, sessionTreeId);
            root.append("metadata.json", FileMode.REGULAR_FILE, meta);
            ObjectId rootId = ins.insert(root);

            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(rootId);
            PersonIdent who = new PersonIdent("t", "t@t");
            cb.setAuthor(who);
            cb.setCommitter(who);
            cb.setMessage("Checkpoint: " + ULID);
            ObjectId commitId = ins.insert(cb);
            ins.flush();

            RefUpdate ru = repo.updateRef(REF);
            ru.setNewObjectId(commitId);
            ru.update();
        }
    }
}

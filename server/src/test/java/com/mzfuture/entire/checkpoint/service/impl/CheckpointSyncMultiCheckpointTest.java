package com.mzfuture.entire.checkpoint.service.impl;

import com.mzfuture.entire.checkpoint.config.CheckpointSyncProperties;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.CheckpointSyncState;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.parser.CheckpointMetadataParser;
import com.mzfuture.entire.checkpoint.parser.SessionMetadataParser;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointSyncStateRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.checkpoint.service.SessionService;
import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitrepo.entity.Repo;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import com.mzfuture.entire.gitsync.dto.response.GitSyncResult;
import com.mzfuture.entire.gitsync.service.GitSyncService;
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
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/// Commits carrying several Entire-Checkpoint trailers (regrouped commits, then a squash merge): every checkpoint
/// is stored, linked to all its commits, and the commits' lines are shared between them instead of counted twice.
class CheckpointSyncMultiCheckpointTest {

    private static final String A = "01M8YGNBTWX3RWCF50BRYHBAVA";
    private static final String B = "01M8YMDMGRM07GZ22PR3RWKRZM";
    private static final String C = "01M8YN7CEHNFSTAQGESGER3FMM";
    private static final String D = "01M8YNYT4GXTZGK6XKXZWCMEFQ";
    /// Named by a trailer but never pushed: ignored
    private static final String UNPUSHED = "01M8YZZZZZZZZZZZZZZZZZZZZZ";

    /// In-memory stand-ins for the JPA repositories
    private final Map<String, Checkpoint> checkpoints = new HashMap<>();
    private final List<CheckpointCommit> links = new ArrayList<>();
    private final Map<String, CheckpointSyncState> states = new HashMap<>();
    private final AtomicLong ids = new AtomicLong();
    /// Session of each checkpoint, by Checkpoint.id
    private final Map<Long, Session> sessions = new HashMap<>();
    /// Checkpoint.id values whose sessions were deleted
    private final List<Long> deletedSessionsOf = new ArrayList<>();

    @Test
    void sharesSplitCommitsBetweenTheirCheckpointsBeforeAndAfterASquashMerge(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        RevCommit tool;
        RevCommit ui;
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("README.md"), "hello\n");
            git.add().addFilepattern(".").call();
            commit(git, "init");
            git.checkout().setCreateBranch(true).setName("feature").call();

            // Work of A and B regrouped into one commit, of B and C into another
            Files.writeString(root.resolve("tool.mjs"), "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n");
            git.add().addFilepattern(".").call();
            tool = commit(git, "feat: tool\n\nEntire-Checkpoint: " + A + "\nEntire-Checkpoint: " + B + "\nEntire-Checkpoint: " + UNPUSHED);
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\nd\n");
            git.add().addFilepattern(".").call();
            ui = commit(git, "feat: ui\n\nEntire-Checkpoint: " + B + "\nEntire-Checkpoint: " + C);

            writeCheckpoint(git.getRepository(), A, "tool.mjs");
            writeCheckpoint(git.getRepository(), B, "tool.mjs", "ui.vue");
            writeCheckpoint(git.getRepository(), C, "ui.vue");
        }

        CheckpointSyncServiceImpl sync = service(tmp);
        sync.syncRepo(1L, true);

        assertEquals(Set.of(A, B, C), checkpoints.keySet());
        checkpoints.values().forEach(c -> assertEquals("feature", c.getBranch()));
        // tool.mjs: 10 lines touched by A and B; ui.vue: 4 lines touched by B and C
        assertLines(A, 5);
        assertLines(B, 5 + 2);
        assertLines(C, 2);
        assertEquals(Set.of(tool.getName()), linkedShas(A));
        assertEquals(Set.of(tool.getName(), ui.getName()), linkedShas(B));
        assertEquals(Set.of(ui.getName()), linkedShas(C));
        assertTrue(links.stream().allMatch(CheckpointCommit::getOnBranch));
        assertEquals(2, links.stream().filter(l -> l.getCommitSha().equals(tool.getName())).findFirst().orElseThrow().getCheckpointCount());

        // Squash merge into main, then the feature branch is deleted
        RevCommit squash;
        try (Git git = Git.open(repoDir)) {
            git.checkout().setName("main").call();
            Files.writeString(root.resolve("tool.mjs"), "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n");
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\nd\n");
            git.add().addFilepattern(".").call();
            squash = commit(git, "Add the workflow (#8)\n\n* feat: tool\n\nEntire-Checkpoint: " + A + "\nEntire-Checkpoint: " + B
                    + "\n\n* feat: ui\n\nEntire-Checkpoint: " + B + "\nEntire-Checkpoint: " + C);
            git.branchDelete().setBranchNames("feature").setForce(true).call();
        }
        sync.syncRepo(1L, false);

        checkpoints.values().forEach(c -> {
            assertEquals("main", c.getBranch());
            assertEquals(squash.getName(), c.getCommitSha());
        });
        assertLines(A, 5);
        assertLines(B, 5 + 2);
        assertLines(C, 2);
        // The rewritten commits are gone from every branch: only the squash commit stays linked
        for (String id : List.of(A, B, C)) {
            assertEquals(Set.of(squash.getName()), linkedShas(id));
        }
        assertFalse(links.stream().anyMatch(l -> l.getCommitSha().equals(tool.getName())));
    }

    @Test
    void removesCheckpointsDeletedOnTheRemote(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("README.md"), "hello\n");
            git.add().addFilepattern(".").call();
            commit(git, "init");
            Files.writeString(root.resolve("tool.mjs"), "1\n2\n");
            git.add().addFilepattern(".").call();
            commit(git, "feat: tool\n\nEntire-Checkpoint: " + A + "\nEntire-Checkpoint: " + B);
            Files.writeString(root.resolve("ui.vue"), "a\n");
            git.add().addFilepattern(".").call();
            commit(git, "feat: ui\n\nEntire-Checkpoint: " + C);
            writeCheckpoint(git.getRepository(), A, "tool.mjs");
            writeCheckpoint(git.getRepository(), B, "tool.mjs");
            writeCheckpoint(git.getRepository(), C, "ui.vue");
        }
        CheckpointSyncServiceImpl sync = service(tmp);
        sync.syncRepo(1L, true);
        assertEquals(Set.of(A, B, C), checkpoints.keySet());
        assertLines(A, 1);
        Long removedId = checkpoints.get(B).getId();

        // A checkpoint stored by the legacy CLI (12-char id, no ref) is kept
        Checkpoint legacy = new Checkpoint();
        legacy.setId(ids.incrementAndGet());
        legacy.setRepoId(1L);
        legacy.setCheckpointId("a1b2c3d4e5f6");
        checkpoints.put(legacy.getCheckpointId(), legacy);

        // entire checkpoint delete B: the pruning fetch removes its ref from the local clone
        try (Git git = Git.open(repoDir)) {
            RefUpdate ru = git.getRepository().updateRef(CheckpointGitReader.CHECKPOINT_REFS_PREFIX + B.substring(24) + "/" + B);
            ru.setForceUpdate(true);
            ru.delete();
        }
        sync.syncRepo(1L, false);

        assertEquals(Set.of(A, C, "a1b2c3d4e5f6"), checkpoints.keySet());
        assertFalse(links.stream().anyMatch(l -> l.getCheckpointId().equals(removedId)));
        assertEquals(List.of(removedId), deletedSessionsOf);
        // The commit B shared with A is now A's alone
        assertLines(A, 2);
    }

    /// Entire lists no files for a checkpoint whose files were edited by a script run in the shell
    @Test
    void takesTheFilesOfACheckpointWithoutAnyFromItsCommits(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("README.md"), "hello\n");
            git.add().addFilepattern(".").call();
            commit(git, "init");
            // A alone on its commit
            Files.writeString(root.resolve("en.js"), "1\n");
            Files.writeString(root.resolve("fr.js"), "1\n");
            git.add().addFilepattern(".").call();
            commit(git, "feat: texts\n\nEntire-Checkpoint: " + A);
            // B shares its commit with C, which is known to have touched ui.vue, and with D, which has no files either.
            // Only B's commands name tool.mjs.
            Files.writeString(root.resolve("tool.mjs"), "1\n2\n");
            Files.writeString(root.resolve("ui.vue"), "a\n");
            git.add().addFilepattern(".").call();
            commit(git, "feat: tool and ui\n\nEntire-Checkpoint: " + B + "\nEntire-Checkpoint: " + C + "\nEntire-Checkpoint: " + D);
            writeCheckpoint(git.getRepository(), D);
            writeCheckpoint(git.getRepository(), A);
            writeCheckpoint(git.getRepository(), B);
            writeCheckpoint(git.getRepository(), C, "ui.vue");
        }
        CheckpointSyncServiceImpl sync = service(tmp);
        // A second full sync finds the files added by the first and must not change anything
        for (int i = 0; i < 2; i++) {
            sync.syncRepo(1L, true);
            assertFiles(A, "en.js", "fr.js");
            assertFiles(B, "tool.mjs");
            assertFiles(C, "ui.vue");
            assertFiles(D);
        }
    }

    /// A squash merge whose pull request is known: each checkpoint keeps the lines and files of its own commits, also
    /// one linked by SHA only, and the lines of a commit without a checkpoint go to nobody
    @Test
    void creditsASquashMergeThroughItsPullRequest(@TempDir Path tmp) throws Exception {
        File repoDir = tmp.resolve("data/1").toFile();
        Path root = repoDir.toPath();
        RevCommit byHand;
        RevCommit squash;
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            Files.writeString(root.resolve("README.md"), "hello\n");
            git.add().addFilepattern(".").call();
            commit(git, "init");
            git.checkout().setCreateBranch(true).setName("feature").call();
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\n");
            git.add().addFilepattern(".").call();
            commit(git, "ui\n\nEntire-Checkpoint: " + A);
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\nd\n");
            git.add().addFilepattern(".").call();
            RevCommit linkedOnly = commit(git, "more ui");
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\nd\ne\nf\n");
            git.add().addFilepattern(".").call();
            byHand = commit(git, "by hand");
            writeCheckpoint(git.getRepository(), A);
            writeLinkedCheckpoint(git.getRepository(), B, linkedOnly.getName());

            git.checkout().setName("main").call();
            Files.writeString(root.resolve("ui.vue"), "a\nb\nc\nd\ne\nf\n");
            git.add().addFilepattern(".").call();
            squash = commit(git, "Add the UI (#8)\n\nEntire-Checkpoint: " + A);
            RefUpdate pr = git.getRepository().updateRef("refs/pull/8/head");
            pr.setNewObjectId(byHand);
            pr.update();
            git.branchDelete().setBranchNames("feature").setForce(true).call();
        }
        CheckpointSyncServiceImpl sync = service(tmp);
        for (int i = 0; i < 2; i++) {
            sync.syncRepo(1L, true);
            assertEquals(Set.of(A, B), checkpoints.keySet());
            assertLines(A, 3);
            assertLines(B, 1);
            assertFiles(A, "ui.vue");
            assertFiles(B, "ui.vue");
            checkpoints.values().forEach(c -> assertEquals(squash.getName(), c.getCommitSha()));
            // The original commits are kept, off the branch
            assertEquals(2, links.stream().filter(l -> !l.getOnBranch()).count());
        }
    }

    private void assertFiles(String checkpointId, String... files) throws Exception {
        Checkpoint c = checkpoints.get(checkpointId);
        assertEquals(files.length, c.getFilesTouched(), checkpointId + " files");
        Session s = sessions.get(c.getId());
        assertEquals(files.length, s.getFilesTouchedCount(), checkpointId + " session files");
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(files),
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(s.getFilesTouchedJson()));
    }

    private void assertLines(String checkpointId, int additions) {
        Checkpoint c = checkpoints.get(checkpointId);
        assertEquals(additions, c.getAdditions(), checkpointId + " additions");
        assertEquals(0, c.getDeletions(), checkpointId + " deletions");
    }

    private Set<String> linkedShas(String checkpointId) {
        Long id = checkpoints.get(checkpointId).getId();
        return links.stream().filter(l -> l.getCheckpointId().equals(id)).map(CheckpointCommit::getCommitSha).collect(Collectors.toSet());
    }

    private static RevCommit commit(Git git, String message) throws Exception {
        return git.commit().setMessage(message).setAuthor("t", "t@t").setCommitter("t", "t@t").call();
    }

    private static void writeLinkedCheckpoint(Repository repo, String id, String commitSha) throws Exception {
        writeCheckpoint(repo, id, "\"linked_commits\":[{\"sha\":\"" + commitSha + "\"}],", new String[0]);
    }

    private static void writeCheckpoint(Repository repo, String id, String... filesTouched) throws Exception {
        writeCheckpoint(repo, id, "", filesTouched);
    }

    private static void writeCheckpoint(Repository repo, String id, String extraJson, String[] filesTouched) throws Exception {
        String files = java.util.Arrays.stream(filesTouched).map(f -> "\"" + f + "\"").collect(Collectors.joining(","));
        try (ObjectInserter ins = repo.newObjectInserter()) {
            ObjectId meta = ins.insert(Constants.OBJ_BLOB,
                    ("{\"checkpoint_id\":\"" + id + "\"," + extraJson + "\"files_touched\":[" + files + "],\"sessions\":[{\"metadata\":\"/0/metadata.json\"}]}")
                            .getBytes(StandardCharsets.UTF_8));
            ObjectId sessionMeta = ins.insert(Constants.OBJ_BLOB,
                    ("{\"session_id\":\"s\",\"files_touched\":[" + files + "]}").getBytes(StandardCharsets.UTF_8));
            TreeFormatter sessionTree = new TreeFormatter();
            sessionTree.append("metadata.json", FileMode.REGULAR_FILE, sessionMeta);
            TreeFormatter tree = new TreeFormatter();
            tree.append("0", FileMode.TREE, ins.insert(sessionTree));
            tree.append("metadata.json", FileMode.REGULAR_FILE, meta);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(ins.insert(tree));
            PersonIdent who = new PersonIdent("t", "t@t");
            cb.setAuthor(who);
            cb.setCommitter(who);
            cb.setMessage("Checkpoint: " + id);
            ObjectId commitId = ins.insert(cb);
            ins.flush();
            RefUpdate ru = repo.updateRef(CheckpointGitReader.CHECKPOINT_REFS_PREFIX + id.substring(24) + "/" + id);
            ru.setNewObjectId(commitId);
            ru.update();
        }
    }

    private CheckpointSyncServiceImpl service(Path tmp) {
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.resolve("data").toString());
        CheckpointGitReader gitReader = new CheckpointGitReader(new GitOperationServiceImpl(props));

        Repo repo = new Repo();
        repo.setId(1L);
        repo.setName("repo");
        RepoRepository repoRepository = mock(RepoRepository.class);
        when(repoRepository.findById(1L)).thenReturn(Optional.of(repo));

        GitSyncService gitSyncService = mock(GitSyncService.class);
        when(gitSyncService.listRemoteRefs(anyLong(), anyString())).thenReturn(List.of("refs/entire/checkpoints/x"));
        GitSyncResult result = new GitSyncResult();
        result.setDefaultBranch("main");
        when(gitSyncService.syncRepositoryAllBranchesForCheckpoint(anyLong(), anyInt())).thenReturn(result);

        CheckpointRepository checkpointRepository = mock(CheckpointRepository.class);
        when(checkpointRepository.findByRepoIdAndCheckpointId(anyLong(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(checkpoints.get(inv.<String>getArgument(1))));
        when(checkpointRepository.save(any(Checkpoint.class))).thenAnswer(inv -> {
            Checkpoint c = inv.getArgument(0);
            if (c.getId() == null) {
                c.setId(ids.incrementAndGet());
            }
            checkpoints.put(c.getCheckpointId(), c);
            return c;
        });

        when(checkpointRepository.findByRepoId(anyLong())).thenAnswer(inv -> new ArrayList<>(checkpoints.values()));
        org.mockito.Mockito.doAnswer(inv -> {
            java.util.Collection<Long> gone = inv.getArgument(0);
            checkpoints.values().removeIf(c -> gone.contains(c.getId()));
            return null;
        }).when(checkpointRepository).deleteAllByIdInBatch(any());

        CheckpointCommitRepository commitRepository = mock(CheckpointCommitRepository.class);
        when(commitRepository.deleteByCheckpointIdIn(any())).thenAnswer(inv -> {
            java.util.Collection<Long> gone = inv.getArgument(0);
            int before = links.size();
            links.removeIf(l -> gone.contains(l.getCheckpointId()));
            return before - links.size();
        });
        when(commitRepository.findByCheckpointId(anyLong())).thenAnswer(inv -> links.stream()
                .filter(l -> l.getCheckpointId().equals(inv.getArgument(0))).toList());
        when(commitRepository.deleteByCheckpointId(anyLong())).thenAnswer(inv -> {
            int before = links.size();
            links.removeIf(l -> l.getCheckpointId().equals(inv.getArgument(0)));
            return before - links.size();
        });
        when(commitRepository.saveAll(any())).thenAnswer(inv -> {
            Iterable<CheckpointCommit> saved = inv.getArgument(0);
            saved.forEach(links::add);
            return saved;
        });

        CheckpointSyncStateRepository stateRepository = mock(CheckpointSyncStateRepository.class);
        when(stateRepository.findByRepoId(anyLong())).thenAnswer(inv -> new ArrayList<>(states.values()));
        when(stateRepository.findByRepoIdAndBranch(anyLong(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(states.get(inv.<String>getArgument(1))));
        when(stateRepository.save(any(CheckpointSyncState.class))).thenAnswer(inv -> {
            CheckpointSyncState s = inv.getArgument(0);
            states.put(s.getBranch(), s);
            return s;
        });
        org.mockito.Mockito.doAnswer(inv -> {
            Iterable<CheckpointSyncState> gone = inv.getArgument(0);
            gone.forEach(s -> states.remove(s.getBranch()));
            return null;
        }).when(stateRepository).deleteAll(any());

        SessionRepository sessionRepository = mock(SessionRepository.class);
        when(sessionRepository.findById(anyLong())).thenAnswer(inv -> sessions.values().stream()
                .filter(s -> s.getId().equals(inv.getArgument(0))).findFirst());
        SessionService sessionService = mock(SessionService.class);
        when(sessionService.ownPart(anyLong())).thenAnswer(inv -> sessions.values().stream()
                .filter(s -> s.getId().equals(inv.getArgument(0))).findFirst()
                .map(s -> new SessionService.OwnPart(null, List.of(), false,
                        checkpoints.containsKey(B) && s.getCheckpointId().equals(checkpoints.get(B).getId())
                                ? "sed -i s/a/b/ tool.mjs ui.vue" : "git add -A")));
        when(sessionRepository.findByCheckpointIdAndSessionIndex(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.<Long>getArgument(0))));
        when(sessionRepository.findByCheckpointIdOrderBySessionIndexAsc(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.<Long>getArgument(0))).stream().toList());
        when(sessionRepository.save(any(Session.class))).thenAnswer(inv -> {
            Session s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(ids.incrementAndGet());
            }
            sessions.put(s.getCheckpointId(), s);
            return s;
        });
        when(sessionRepository.deleteByCheckpointIdIn(any())).thenAnswer(inv -> {
            java.util.Collection<Long> gone = inv.getArgument(0);
            deletedSessionsOf.addAll(gone);
            return gone.size();
        });

        return new CheckpointSyncServiceImpl(repoRepository, stateRepository, checkpointRepository, commitRepository,
                sessionRepository, gitSyncService, gitReader, new CheckpointMetadataParser(),
                new SessionMetadataParser(), new CheckpointSyncProperties(),
                sessionService);
    }
}

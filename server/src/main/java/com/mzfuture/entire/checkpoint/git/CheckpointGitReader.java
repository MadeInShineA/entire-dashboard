package com.mzfuture.entire.checkpoint.git;

import com.mzfuture.entire.gitsync.service.GitOperationService;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.blame.BlameResult;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.diff.DiffAlgorithm;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.AnyObjectId;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefDatabase;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/// Reads file content at a given revision and walks commits (for checkpoint sync).
@Slf4j
@Component
public class CheckpointGitReader {

    private final GitOperationService gitOperationService;

    public CheckpointGitReader(GitOperationService gitOperationService) {
        this.gitOperationService = gitOperationService;
    }

    /// Open repository with working directory, explicitly setGitDir(.git) + setWorkTree(repoDir) to prevent create(repoDir) from being treated as bare, which would cause resolve() to return null for packed-refs.
    private static Repository openRepository(File repoDir) throws IOException {
        File gitDir = new File(repoDir, ".git");
        if (gitDir.isDirectory()) {
            return new FileRepositoryBuilder().setGitDir(gitDir).setWorkTree(repoDir).build();
        }
        return FileRepositoryBuilder.create(repoDir);
    }

    /// Read file content at the given revision (commit SHA or HEAD).
    /// @param repoId repository id
    /// @param revision commit SHA or "HEAD"
    /// @param path path relative to repo root, e.g. "1a/d322329de8/metadata.json"
    /// @return content as string, or empty if file not found
    public Optional<String> getFileContent(Long repoId, String revision, String path) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir)) {
            ObjectId revId = repository.resolve(revision);
            if (revId == null) {
                return Optional.empty();
            }
            try (RevWalk walk = new RevWalk(repository)) {
                RevCommit commit = walk.parseCommit(revId);
                RevTree tree = commit.getTree();
                try (ObjectReader reader = repository.newObjectReader();
                     TreeWalk treeWalk = TreeWalk.forPath(reader, path, tree)) {
                    if (treeWalk == null) {
                        return Optional.empty();
                    }
                    ObjectId blobId = treeWalk.getObjectId(0);
                    ObjectLoader loader = reader.open(blobId);
                    byte[] bytes = loader.getBytes();
                    return Optional.of(new String(bytes, StandardCharsets.UTF_8));
                }
            }
        } catch (IOException e) {
            log.warn("Read file at revision failed: repoId={}, revision={}, path={}, error={}",
                    repoId, revision, path, e.getMessage());
            return Optional.empty();
        }
    }

    /// Resolve the first parent commit SHA. Empty for root commits.
    /// @return parent commit SHA, or empty for root commit / resolution error
    public Optional<String> getParentCommitSha(Long repoId, String commitSha) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId revId = repository.resolve(commitSha);
            if (revId == null) return Optional.empty();
            RevCommit commit = walk.parseCommit(revId);
            if (commit.getParentCount() == 0) return Optional.empty();
            return Optional.of(commit.getParent(0).getName());
        } catch (IOException e) {
            log.warn("Resolve parent failed: repoId={}, commit={}, error={}", repoId, commitSha, e.getMessage());
            return Optional.empty();
        }
    }

    /// Walk commits from the given branch ref (refs/heads/branchName) toward history; stop at stopAtCommitSha (exclusive) or root.
    /// @param repoId repository id
    /// @param branchName short branch name, e.g. "main", "entire/checkpoints/v1"
    /// @param stopAtCommitSha optional commit SHA to stop before (exclusive)
    /// @return list of commits (newest first)
    public List<CommitInfo> walkCommitsFromBranch(Long repoId, String branchName, String stopAtCommitSha) {
        List<CommitInfo> result = new ArrayList<>();
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return result;
        }
        String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId branchHead = resolveBranchToCommit(repository, refName);
            if (branchHead == null) {
                return result;
            }
            walk.markStart(walk.parseCommit(branchHead));
            ObjectId stopId = (stopAtCommitSha != null && !stopAtCommitSha.isEmpty())
                    ? repository.resolve(stopAtCommitSha) : null;
            for (RevCommit c : walk) {
                if (stopId != null && c.getId().equals(stopId)) {
                    break;
                }
                String authorName = getAuthorName(c);
                long commitTimeMs = toCommitTimeMs(c);
                result.add(new CommitInfo(c.getName(), c.getFullMessage(), authorName, commitTimeMs));
            }
        } catch (IOException e) {
            log.warn("Walk commits from branch failed: repoId={}, branch={}, error={}", repoId, branchName, e.getMessage());
        }
        return result;
    }

    /// How far each commit reachable from a branch's tip is from that tip: 0 for the tip, 1 for its parent, and
    /// so on (topological order, so a commit always comes after the commits built on it).
    /// @return commit SHA -> distance; empty if the branch is not found
    public Map<String, Integer> commitDistancesFromTip(Long repoId, String branchName) {
        Map<String, Integer> result = new HashMap<>();
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return result;
        }
        String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId branchHead = resolveBranchToCommit(repository, refName);
            if (branchHead == null) {
                return result;
            }
            walk.sort(RevSort.TOPO);
            walk.markStart(walk.parseCommit(branchHead));
            int distance = 0;
            for (RevCommit c : walk) {
                result.put(c.getName(), distance++);
            }
        } catch (IOException e) {
            log.warn("Commit distances failed: repoId={}, branch={}, error={}", repoId, branchName, e.getMessage());
        }
        return result;
    }

    /// Walk the history of several local branches at once, for drawing a commit graph: newest first, and in
    /// topological order so a commit always comes after every commit built on it.
    /// @param branchNames short branch names; unknown ones are skipped
    /// @param limit maximum number of commits returned
    /// @return the commits, the head of each branch found, and whether the history was cut at limit
    public GraphWalk walkGraph(Long repoId, List<String> branchNames, int limit) {
        GraphWalk empty = new GraphWalk(List.of(), Map.of(), false);
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return empty;
        }
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            Map<String, String> heads = new java.util.LinkedHashMap<>();
            for (String branch : branchNames) {
                String refName = branch.startsWith("refs/heads/") ? branch : "refs/heads/" + branch;
                ObjectId head = resolveBranchToCommit(repository, refName);
                if (head != null) {
                    heads.put(Repository.shortenRefName(refName), head.getName());
                    walk.markStart(walk.parseCommit(head));
                }
            }
            if (heads.isEmpty()) {
                return empty;
            }
            walk.sort(RevSort.TOPO);
            walk.sort(RevSort.COMMIT_TIME_DESC, true);
            List<GraphCommit> commits = new ArrayList<>();
            boolean truncated = false;
            for (RevCommit c : walk) {
                if (commits.size() >= limit) {
                    truncated = true;
                    break;
                }
                List<String> parents = new ArrayList<>(c.getParentCount());
                for (RevCommit p : c.getParents()) {
                    parents.add(p.getName());
                }
                commits.add(new GraphCommit(c.getName(), parents, c.getFullMessage(), getAuthorName(c), toCommitTimeMs(c)));
            }
            return new GraphWalk(commits, heads, truncated);
        } catch (IOException e) {
            log.warn("Walk graph failed: repoId={}, branches={}, error={}", repoId, branchNames, e.getMessage());
            return empty;
        }
    }

    /// A commit of a graph walk: its parents in order (first parent first)
    public record GraphCommit(String commitSha, List<String> parents, String fullMessage, String authorName, long commitTime) {}

    /// Commits of a graph walk, newest first; branch name -> head SHA; whether the walk stopped at its limit
    public record GraphWalk(List<GraphCommit> commits, Map<String, String> heads, boolean truncated) {}

    /// Convert RevCommit.getCommitTime() (seconds) to ms; fallback to current time if invalid.
    private static long toCommitTimeMs(RevCommit c) {
        int sec = c.getCommitTime();
        if (sec > 0) {
            return sec * 1000L;
        }
        return System.currentTimeMillis();
    }

    private static String getAuthorName(RevCommit c) {
        PersonIdent ident = c.getAuthorIdent();
        return ident != null ? ident.getName() : null;
    }

    /// List local branch short names (refs/heads/*).
    public List<String> listLocalBranchNames(Long repoId) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Collections.emptyList();
        }
        try (Repository repository = openRepository(repoDir)) {
            RefDatabase refDb = repository.getRefDatabase();
            List<Ref> refs = refDb.getRefsByPrefix("refs/heads");
            return refs.stream()
                    .map(ref -> Repository.shortenRefName(ref.getName()))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            log.warn("List local branches failed: repoId={}, error={}", repoId, e.getMessage());
            return Collections.emptyList();
        }
    }

    /// Resolve a branch to commit SHA (for reading metadata from that branch). Uses refs/heads/branchName.
    public Optional<String> resolveBranchCommitSha(Long repoId, String branchName) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir)) {
            String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
            ObjectId id = resolveBranchToCommit(repository, refName);
            return id != null ? Optional.of(id.getName()) : Optional.empty();
        } catch (IOException e) {
            log.warn("Resolve branch failed: repoId={}, branch={}, error={}", repoId, branchName, e.getMessage());
            return Optional.empty();
        }
    }

    /// List every file path (recursive) at the head of a local branch. Submodules (gitlinks) are
    /// reported separately: they have no blame-able content.
    /// @return sorted repo-relative paths; empty if branch not found
    public BranchFiles listFiles(Long repoId, String branchName) {
        BranchFiles empty = new BranchFiles(Collections.emptyList(), Collections.emptySet());
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return empty;
        }
        String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId head = resolveBranchToCommit(repository, refName);
            if (head == null) {
                return empty;
            }
            List<String> files = new ArrayList<>();
            java.util.Set<String> submodules = new java.util.HashSet<>();
            try (TreeWalk treeWalk = new TreeWalk(repository)) {
                treeWalk.addTree(walk.parseCommit(head).getTree());
                treeWalk.setRecursive(true);
                while (treeWalk.next()) {
                    if (treeWalk.getFileMode(0) == FileMode.GITLINK) {
                        submodules.add(treeWalk.getPathString());
                    } else {
                        files.add(treeWalk.getPathString());
                    }
                }
            }
            Collections.sort(files);
            return new BranchFiles(files, submodules);
        } catch (IOException e) {
            log.warn("List files failed: repoId={}, branch={}, error={}", repoId, branchName, e.getMessage());
            return empty;
        }
    }

    /// Regular files and submodule paths at a branch head
    public record BranchFiles(List<String> files, java.util.Set<String> submodules) {}

    /// Where files that no longer exist at a branch head went: follows git renames (and chains of them)
    /// through the branch history, oldest commit first, diffing each commit against its first parent.
    /// Only commits that delete one of the tracked paths get a full rename-detecting diff, so this stays
    /// cheap on long histories.
    /// @param paths paths absent from the branch head (e.g. listed by sessions before a move)
    /// @return old path -> its path at the head, only for paths that were moved to an existing file
    public Map<String, String> findRenamesToHead(Long repoId, String branchName, java.util.Collection<String> paths) {
        if (paths.isEmpty()) {
            return Map.of();
        }
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Map.of();
        }
        String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository);
             DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            ObjectId head = resolveBranchToCommit(repository, refName);
            if (head == null) {
                return Map.of();
            }
            df.setRepository(repository);
            df.setDetectRenames(true);
            // original path -> where it currently is in the walk
            Map<String, String> location = new HashMap<>();
            for (String p : paths) {
                location.put(p, p);
            }
            walk.sort(org.eclipse.jgit.revwalk.RevSort.TOPO);
            walk.sort(org.eclipse.jgit.revwalk.RevSort.REVERSE, true);
            walk.markStart(walk.parseCommit(head));
            for (RevCommit commit : walk) {
                if (commit.getParentCount() == 0) {
                    continue;
                }
                RevCommit parent = walk.parseCommit(commit.getParent(0));
                java.util.Set<String> tracked = new java.util.HashSet<>(location.values());
                if (!deletesAny(repository, parent.getTree(), commit.getTree(), tracked)) {
                    continue;
                }
                Map<String, String> renamed = new HashMap<>();
                for (DiffEntry e : df.scan(parent.getTree(), commit.getTree())) {
                    if (e.getChangeType() == DiffEntry.ChangeType.RENAME && tracked.contains(e.getOldPath())) {
                        renamed.put(e.getOldPath(), e.getNewPath());
                    }
                }
                location.replaceAll((original, current) -> renamed.getOrDefault(current, current));
            }
            // Keep only moves that end on a file present at the head
            Map<String, String> result = new HashMap<>();
            RevTree headTree = walk.parseCommit(head).getTree();
            for (Map.Entry<String, String> e : location.entrySet()) {
                if (!e.getKey().equals(e.getValue())) {
                    try (TreeWalk tw = TreeWalk.forPath(repository, e.getValue(), headTree)) {
                        if (tw != null && tw.getFileMode(0) != FileMode.TREE && tw.getFileMode(0) != FileMode.GITLINK) {
                            result.put(e.getKey(), e.getValue());
                        }
                    }
                }
            }
            return result;
        } catch (IOException e) {
            log.warn("Rename detection failed: repoId={}, branch={}, error={}", repoId, branchName, e.getMessage());
            return Map.of();
        }
    }

    /// Whether going from parentTree to tree deletes (or moves away) one of the paths
    private static boolean deletesAny(Repository repository, RevTree parentTree, RevTree tree, java.util.Set<String> paths) throws IOException {
        try (TreeWalk tw = new TreeWalk(repository)) {
            tw.addTree(parentTree);
            tw.addTree(tree);
            tw.setRecursive(true);
            tw.setFilter(org.eclipse.jgit.treewalk.filter.PathFilterGroup.createFromStrings(paths));
            while (tw.next()) {
                if (tw.getRawMode(0) != 0 && tw.getRawMode(1) == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    /// Blame a file at the head of a local branch: for every line, the commit that last changed it.
    /// Follows renames. Returns empty if the branch or file does not exist; {@link BlameData#binary()} is true for binary files.
    /// @param maxLines lines beyond this are truncated
    public Optional<BlameData> blame(Long repoId, String branchName, String path, int maxLines) {
        String refName = branchName.startsWith("refs/heads/") ? branchName : "refs/heads/" + branchName;
        return blame(repoId, refName, path, maxLines, true);
    }

    /// Blame a file as it was at a given commit (e.g. a checkpoint's commit). Same result shape as
    /// {@link #blame(Long, String, String, int)}; {@link BlameData#headSha()} is that commit.
    public Optional<BlameData> blameAtCommit(Long repoId, String commitSha, String path, int maxLines) {
        return blame(repoId, commitSha, path, maxLines, false);
    }

    private Optional<BlameData> blame(Long repoId, String revision, String path, int maxLines, boolean isBranch) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir);
             Git git = new Git(repository)) {
            ObjectId head = isBranch
                    ? resolveBranchToCommit(repository, revision)
                    : repository.resolve(revision + "^{commit}");
            if (head == null) {
                return Optional.empty();
            }
            // Detect missing / binary files up front (BlameCommand returns null for missing paths)
            try (RevWalk walk = new RevWalk(repository);
                 ObjectReader reader = repository.newObjectReader();
                 TreeWalk tw = TreeWalk.forPath(reader, path, walk.parseCommit(head).getTree())) {
                if (tw == null || tw.getFileMode(0) == FileMode.GITLINK || tw.getFileMode(0) == FileMode.TREE) {
                    return Optional.empty();
                }
                byte[] bytes = reader.open(tw.getObjectId(0)).getBytes();
                if (RawText.isBinary(bytes)) {
                    return Optional.of(new BlameData(head.getName(), true, false, Collections.emptyList()));
                }
            }
            BlameResult result = git.blame()
                    .setStartCommit(head)
                    .setFilePath(path)
                    .setFollowFileRenames(true)
                    .setTextComparator(RawTextComparator.DEFAULT)
                    .call();
            if (result == null) {
                return Optional.empty();
            }
            RawText text = result.getResultContents();
            int total = text.size();
            int count = Math.min(total, maxLines);
            List<BlameLine> lines = new ArrayList<>(count);
            Map<String, List<String>> trailersBySha = new HashMap<>();
            for (int i = 0; i < count; i++) {
                RevCommit c = result.getSourceCommit(i);
                List<String> trailers = c == null ? List.of() : trailersBySha
                        .computeIfAbsent(c.getName(), sha -> CheckpointTrailer.checkpointIds(c.getFullMessage()));
                lines.add(new BlameLine(
                        text.getString(i),
                        c != null ? c.getName() : null,
                        c != null ? getAuthorName(c) : null,
                        c != null ? toCommitTimeMs(c) : 0L,
                        trailers,
                        result.getSourcePath(i),
                        result.getSourceLine(i)));
            }
            return Optional.of(new BlameData(head.getName(), false, total > count, lines));
        } catch (IOException | GitAPIException e) {
            log.warn("Blame failed: repoId={}, revision={}, path={}, error={}", repoId, revision, path, e.getMessage());
            return Optional.empty();
        }
    }

    /// One blamed line: its text and the commit that last changed it (commitSha null if unknown).
    /// checkpointIds are that commit's Entire-Checkpoint ids (several when commits were squashed), empty if none.
    /// sourcePath and sourceLine (0-based) are where the line is in that commit.
    public record BlameLine(String content, String commitSha, String authorName, long commitTime, List<String> checkpointIds,
                            String sourcePath, int sourceLine) {}

    /// Number GitHub puts at the end of a squash merge's title: "Add a page (#8)"
    private static final java.util.regex.Pattern PULL_REQUEST_TITLE = java.util.regex.Pattern.compile("\\(#(\\d{1,9})\\)\\s*$");

    /// Pull request a commit's title says it merged
    public static Optional<Integer> pullRequestNumber(String fullMessage) {
        if (fullMessage == null) {
            return Optional.empty();
        }
        java.util.regex.Matcher m = PULL_REQUEST_TITLE.matcher(fullMessage.strip().split("\\R", 2)[0]);
        return m.find() ? Optional.of(Integer.valueOf(m.group(1))) : Optional.empty();
    }

    /// Ref GitHub keeps on a pull request's last commit
    public static String pullRequestRef(int number) {
        return "refs/pull/" + number + "/head";
    }

    /// The pull request a squash merge comes from
    /// @param headSha its last commit, with the same files as the squash merge
    /// @param commits its commits, latest first, without merges
    public record SquashedPullRequest(String headSha, List<CommitInfo> commits) {}

    /// The original commits of a squash merge, if its pull request was fetched. Only when the pull request ended with
    /// exactly the files of the squash merge: otherwise (branch behind its base, files changed while merging) lines
    /// cannot be traced from one to the other.
    public Optional<SquashedPullRequest> findSquashedPullRequest(Long repoId, String commitSha) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (commitSha == null || !repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId squashId = repository.resolve(commitSha + "^{commit}");
            if (squashId == null) {
                return Optional.empty();
            }
            RevCommit squash = walk.parseCommit(squashId);
            Optional<Integer> number = pullRequestNumber(squash.getFullMessage());
            if (squash.getParentCount() != 1 || number.isEmpty()) {
                return Optional.empty();
            }
            Ref ref = repository.exactRef(pullRequestRef(number.get()));
            if (ref == null) {
                return Optional.empty();
            }
            RevCommit head = walk.parseCommit(ref.getObjectId());
            if (head.equals(squash) || !head.getTree().equals(squash.getTree())) {
                return Optional.empty();
            }
            walk.markStart(head);
            walk.markUninteresting(walk.parseCommit(squash.getParent(0)));
            List<CommitInfo> commits = new ArrayList<>();
            for (RevCommit c : walk) {
                if (c.getParentCount() <= 1) {
                    commits.add(new CommitInfo(c.getName(), c.getFullMessage(), getAuthorName(c), toCommitTimeMs(c)));
                }
            }
            return commits.isEmpty() ? Optional.empty() : Optional.of(new SquashedPullRequest(head.getName(), commits));
        } catch (IOException e) {
            log.warn("Read squashed pull request failed: repoId={}, commit={}, error={}", repoId, commitSha, e.getMessage());
            return Optional.empty();
        }
    }

    /// Blame of a whole file at a branch head
    public record BlameData(String headSha, boolean binary, boolean truncated, List<BlameLine> lines) {}

    /// Whether the local clone is shallow (missing history)
    public boolean isShallow(Long repoId) {
        return gitOperationService.isShallow(repoId);
    }

    /// Ref namespace used by the Entire CLI "refs" checkpoint backend (default since CLI 0.13):
    /// one commit per checkpoint at refs/entire/checkpoints/<shard>/<checkpointId>, files at the tree root.
    public static final String CHECKPOINT_REFS_PREFIX = "refs/entire/checkpoints/";

    /// List local checkpoint refs (refs backend), keyed by checkpoint id (last path segment of the ref).
    /// @return map checkpointId -> commit SHA; empty if none or on error
    public Map<String, String> listCheckpointRefs(Long repoId) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Collections.emptyMap();
        }
        try (Repository repository = openRepository(repoDir)) {
            Map<String, String> result = new HashMap<>();
            for (Ref ref : repository.getRefDatabase().getRefsByPrefix(CHECKPOINT_REFS_PREFIX)) {
                if (ref.getObjectId() == null) {
                    continue;
                }
                String name = ref.getName();
                result.put(name.substring(name.lastIndexOf('/') + 1), ref.getObjectId().getName());
            }
            return result;
        } catch (IOException e) {
            log.warn("List checkpoint refs failed: repoId={}, error={}", repoId, e.getMessage());
            return Collections.emptyMap();
        }
    }

    /// Branch where Entire CLI before 0.13 stored every checkpoint. It is not read, and not fetched:
    /// it holds no code, so walking it would only add noise.
    public static final String LEGACY_METADATA_BRANCH = "entire/checkpoints/v1";

    /// Locate where a checkpoint's files live: refs/entire/checkpoints/<shard>/<id>, files at the tree root.
    /// @param checkpointRefs result of {@link #listCheckpointRefs(Long)} (may be empty)
    public static Optional<CheckpointLocation> locateCheckpoint(String checkpointId,
                                                                Map<String, String> checkpointRefs) {
        if (checkpointId == null) {
            return Optional.empty();
        }
        String refSha = checkpointRefs.get(checkpointId);
        return refSha != null ? Optional.of(new CheckpointLocation(refSha, "")) : Optional.empty();
    }

    /// Revision holding a checkpoint's files and the directory prefix (empty or ending with "/") of its
    /// top-level metadata.json within that revision.
    public record CheckpointLocation(String revision, String basePath) {}

    /// Get line addition/deletion stats for a commit (diff against first parent).
    /// Root commit returns LineStats(0, 0). Merge commits use first parent only.
    /// @return LineStats with additions and deletions, or empty on error
    public Optional<LineStats> getCommitLineStats(Long repoId, String commitSha) {
        return getCommitFileLineStats(repoId, commitSha).map(byFile -> {
            int additions = 0;
            int deletions = 0;
            for (LineStats s : byFile.values()) {
                additions += s.additions();
                deletions += s.deletions();
            }
            return new LineStats(additions, deletions);
        });
    }

    /// Line addition/deletion stats of a commit per changed file (diff against first parent), keyed by the file's
    /// path after the commit, or before it for a deleted file. Submodule pointer changes are left out.
    /// Root commit returns an empty map. Merge commits use first parent only.
    /// @return path -> stats, in diff order, or empty on error
    public Optional<Map<String, LineStats>> getCommitFileLineStats(Long repoId, String commitSha) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (!repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir);
             ObjectReader reader = repository.newObjectReader()) {
            ObjectId revId = repository.resolve(commitSha);
            if (revId == null) {
                return Optional.empty();
            }
            try (RevWalk walk = new RevWalk(repository)) {
                RevCommit commit = walk.parseCommit(revId);
                if (commit.getParentCount() == 0) {
                    return Optional.of(Map.of());
                }
                RevCommit parent = walk.parseCommit(commit.getParent(0));
                CanonicalTreeParser oldTree = new CanonicalTreeParser();
                oldTree.reset(reader, parent.getTree());
                CanonicalTreeParser newTree = new CanonicalTreeParser();
                newTree.reset(reader, commit.getTree());

                try (DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                    diffFormatter.setRepository(repository);
                    List<DiffEntry> entries = diffFormatter.scan(oldTree, newTree);
                    Map<String, LineStats> byFile = new java.util.LinkedHashMap<>();
                    DiffAlgorithm diffAlg = DiffAlgorithm.getAlgorithm(DiffAlgorithm.SupportedAlgorithm.HISTOGRAM);
                    for (DiffEntry entry : entries) {
                        // Submodule pointer changes reference commits of another repository, not blobs
                        if (entry.getOldMode() == FileMode.GITLINK || entry.getNewMode() == FileMode.GITLINK) {
                            continue;
                        }
                        ObjectId oldId = (entry.getChangeType() == DiffEntry.ChangeType.ADD)
                                ? ObjectId.zeroId()
                                : repository.resolve(entry.getOldId().name());
                        ObjectId newId = (entry.getChangeType() == DiffEntry.ChangeType.DELETE)
                                ? ObjectId.zeroId()
                                : repository.resolve(entry.getNewId().name());
                        if (oldId == null) oldId = ObjectId.zeroId();
                        if (newId == null) newId = ObjectId.zeroId();
                        byte[] oldBytes = loadBytes(reader, oldId);
                        byte[] newBytes = loadBytes(reader, newId);
                        // Binary files (images, SQLite databases...) have no lines: git reports them as "-", skip them
                        if (RawText.isBinary(oldBytes) || RawText.isBinary(newBytes)) {
                            continue;
                        }
                        RawText a = new RawText(oldBytes);
                        RawText b = new RawText(newBytes);
                        EditList editList = diffAlg.diff(RawTextComparator.DEFAULT, a, b);
                        int additions = 0;
                        int deletions = 0;
                        for (Edit edit : editList) {
                            deletions += edit.getEndA() - edit.getBeginA();
                            additions += edit.getEndB() - edit.getBeginB();
                        }
                        String path = entry.getChangeType() == DiffEntry.ChangeType.DELETE ? entry.getOldPath() : entry.getNewPath();
                        byFile.merge(path, new LineStats(additions, deletions),
                                (x, y) -> new LineStats(x.additions() + y.additions(), x.deletions() + y.deletions()));
                    }
                    return Optional.of(byFile);
                }
            }
        } catch (IOException e) {
            log.warn("Get commit line stats failed: repoId={}, commit={}, error={}", repoId, commitSha, e.getMessage());
            return Optional.empty();
        }
    }

    /// Paths a commit changes against its first parent (both sides of a move); every path for a root commit
    /// @return the paths, empty if the commit cannot be read
    public java.util.Set<String> getChangedPaths(Long repoId, String commitSha) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (commitSha == null || !repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return java.util.Set.of();
        }
        try (Repository repository = openRepository(repoDir);
             ObjectReader reader = repository.newObjectReader();
             RevWalk walk = new RevWalk(repository);
             DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            ObjectId revId = repository.resolve(commitSha + "^{commit}");
            if (revId == null) {
                return java.util.Set.of();
            }
            RevCommit commit = walk.parseCommit(revId);
            org.eclipse.jgit.treewalk.AbstractTreeIterator oldTree = new org.eclipse.jgit.treewalk.EmptyTreeIterator();
            if (commit.getParentCount() > 0) {
                CanonicalTreeParser parentTree = new CanonicalTreeParser();
                parentTree.reset(reader, walk.parseCommit(commit.getParent(0)).getTree());
                oldTree = parentTree;
            }
            CanonicalTreeParser newTree = new CanonicalTreeParser();
            newTree.reset(reader, commit.getTree());
            diffFormatter.setRepository(repository);
            java.util.Set<String> paths = new java.util.HashSet<>();
            for (DiffEntry entry : diffFormatter.scan(oldTree, newTree)) {
                if (entry.getChangeType() != DiffEntry.ChangeType.ADD) {
                    paths.add(entry.getOldPath());
                }
                if (entry.getChangeType() != DiffEntry.ChangeType.DELETE) {
                    paths.add(entry.getNewPath());
                }
            }
            return paths;
        } catch (IOException e) {
            log.debug("Changed paths failed: repoId={}, commit={}, error={}", repoId, commitSha, e.getMessage());
            return java.util.Set.of();
        }
    }

    /// A single commit's message, author and time
    /// @return the commit, or empty if it is not in the local clone
    public Optional<CommitInfo> getCommitInfo(Long repoId, String commitSha) {
        File repoDir = new File(gitOperationService.getLocalRepositoryPath(repoId));
        if (commitSha == null || !repoDir.exists() || !new File(repoDir, ".git").exists()) {
            return Optional.empty();
        }
        try (Repository repository = openRepository(repoDir);
             RevWalk walk = new RevWalk(repository)) {
            ObjectId revId = repository.resolve(commitSha + "^{commit}");
            if (revId == null) {
                return Optional.empty();
            }
            RevCommit c = walk.parseCommit(revId);
            return Optional.of(new CommitInfo(c.getName(), c.getFullMessage(), getAuthorName(c), toCommitTimeMs(c)));
        } catch (IOException e) {
            log.debug("Read commit failed: repoId={}, commit={}, error={}", repoId, commitSha, e.getMessage());
            return Optional.empty();
        }
    }

    /// Content of a blob, empty for the zero id (a file added or deleted)
    private static byte[] loadBytes(ObjectReader reader, AnyObjectId id) throws IOException {
        if (id == null || id.equals(ObjectId.zeroId())) {
            return new byte[0];
        }
        ObjectLoader loader = reader.open(id);
        return loader.getBytes();
    }

    /// Resolve branch ref to commit ObjectId. Tries resolve(), then refresh+resolve(), then exactRef() for packed-refs.
    private static ObjectId resolveBranchToCommit(Repository repository, String refName) throws IOException {
        ObjectId id = repository.resolve(refName);
        if (id != null) {
            return id;
        }
        RefDatabase refDb = repository.getRefDatabase();
        refDb.refresh();
        id = repository.resolve(refName);
        if (id != null) {
            return id;
        }
        Ref ref = refDb.exactRef(refName);
        if (ref != null && ref.getObjectId() != null) {
            return ref.getObjectId();
        }
        return null;
    }

    /// Commit id (SHA), full message for trailer parsing, author display name, and commit time (Unix epoch ms).
    public record CommitInfo(String commitSha, String fullMessage, String authorName, long commitTime) {}

    /// Line addition/deletion stats for a commit (from git diff).
    public record LineStats(int additions, int deletions) {}
}

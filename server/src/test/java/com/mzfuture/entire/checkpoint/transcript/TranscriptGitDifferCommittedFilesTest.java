package com.mzfuture.entire.checkpoint.transcript;

import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptDTO;
import com.mzfuture.entire.checkpoint.dto.response.TranscriptFileChangeSummaryDTO;
import com.mzfuture.entire.checkpoint.dto.response.TranscriptFileDiffDTO;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.config.GitProperties;
import com.mzfuture.entire.gitsync.service.impl.GitOperationServiceImpl;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/// Files edited through the shell have no edit tool call: they are listed with their diff from the commits
class TranscriptGitDifferCommittedFilesTest {

    @Test
    void listsFilesEditedThroughTheShell(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("1");
        List<String> commits;
        try (Git git = Git.init().setDirectory(root.toFile()).setInitialBranch("main").call()) {
            Files.createDirectories(root.resolve("web/src"));
            write(root, "web/src/Slider.vue", "a\nb\n");
            write(root, "old.txt", "gone\n");
            commit(git);
            write(root, "web/src/Slider.vue", "a\nc\n");
            write(root, "web/src/Map.vue", "map\n");
            String first = commit(git);
            write(root, "web/src/Slider.vue", "a\nc\nd\n");
            Files.delete(root.resolve("old.txt"));
            commits = List.of(first, commit(git));
        }
        GitProperties props = new GitProperties();
        props.setDataPath(tmp.toString());
        TranscriptGitDiffer differ = new TranscriptGitDiffer(new CheckpointGitReader(new GitOperationServiceImpl(props)));

        // Map.vue is already listed from an edit tool call, without its first folder (agent started in web/)
        NormalizedTranscriptDTO dto = new NormalizedTranscriptDTO();
        dto.setMessages(List.of());
        TranscriptFileChangeSummaryDTO map = new TranscriptFileChangeSummaryDTO();
        map.setFile("src/Map.vue");
        dto.setFileChanges(List.of(map));
        differ.addCommittedFiles(dto, 1L, commits,
                List.of("web/src/Map.vue", "web/src/Slider.vue", "old.txt", "never-committed.md"));

        assertEquals(List.of("src/Map.vue", "web/src/Slider.vue", "old.txt"),
                dto.getFileChanges().stream().map(TranscriptFileChangeSummaryDTO::getFile).toList());
        TranscriptFileDiffDTO slider = dto.getCommittedDiffs().get(0);
        assertEquals("a\nb\n", slider.getBefore());
        assertEquals("a\nc\nd\n", slider.getAfter());
        assertEquals(2, slider.getAdditions());
        assertEquals(1, slider.getDeletions());
        TranscriptFileDiffDTO deleted = dto.getCommittedDiffs().get(1);
        assertEquals("gone\n", deleted.getBefore());
        assertEquals("", deleted.getAfter());

        NormalizedTranscriptDTO untouched = new NormalizedTranscriptDTO();
        differ.addCommittedFiles(untouched, 1L, commits, List.of());
        assertNull(untouched.getCommittedDiffs());
    }

    private static void write(Path root, String file, String content) throws Exception {
        Files.writeString(root.resolve(file), content);
    }

    private static String commit(Git git) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().setUpdate(true).addFilepattern(".").call();
        return git.commit().setMessage("c").setAuthor("t", "t@t").setCommitter("t", "t@t").call().getName();
    }
}

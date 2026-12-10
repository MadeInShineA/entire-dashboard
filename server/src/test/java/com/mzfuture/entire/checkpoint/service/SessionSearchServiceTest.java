package com.mzfuture.entire.checkpoint.service;

import com.mzfuture.entire.checkpoint.dto.request.CheckpointFilterParams;
import com.mzfuture.entire.checkpoint.dto.response.SessionSummaryDTO;
import com.mzfuture.entire.checkpoint.entity.Checkpoint;
import com.mzfuture.entire.checkpoint.entity.CheckpointCommit;
import com.mzfuture.entire.checkpoint.entity.Session;
import com.mzfuture.entire.checkpoint.git.CheckpointGitReader;
import com.mzfuture.entire.checkpoint.repository.CheckpointCommitRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointFilterRepository;
import com.mzfuture.entire.checkpoint.repository.CheckpointRepository;
import com.mzfuture.entire.checkpoint.repository.SessionRepository;
import com.mzfuture.entire.gitrepo.repository.RepoRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/// A session saved in several checkpoints is one row, and a commit carrying several of them is listed once
class SessionSearchServiceTest {

    @Test
    void groupsTheCheckpointsAndCommitsOfASession() {
        CheckpointFilterRepository filters = mock(CheckpointFilterRepository.class);
        SessionRepository sessions = mock(SessionRepository.class);
        CheckpointRepository checkpoints = mock(CheckpointRepository.class);
        CheckpointCommitRepository links = mock(CheckpointCommitRepository.class);
        when(filters.findSessionKeys(any())).thenReturn(List.of(
                new CheckpointFilterRepository.SessionKey("other", 1L), new CheckpointFilterRepository.SessionKey("s", 1L)));
        when(sessions.findBySessionIdAndRepoId("s", 1L)).thenReturn(List.of(
                session(3L, "third", "[\"a\"]"), session(1L, "first", "[\"a\",\"b\"]"), session(2L, "second", "[]")));
        when(checkpoints.findAllById(any())).thenReturn(List.of(
                checkpoint(3L, "C", "later", 200), checkpoint(2L, "B", "squash", 100), checkpoint(1L, "A", "squash", 100)));
        when(links.findByCheckpointIdIn(any())).thenReturn(List.of(
                link(1L, "squash", 100, true), link(2L, "squash", 100, true), link(3L, "later", 200, true),
                link(3L, "copy-on-another-branch", 150, false)));

        Page<SessionSummaryDTO> page = new SessionSearchService(filters, sessions, checkpoints, links,
                mock(RepoRepository.class), mock(CheckpointService.class), mock(CheckpointGitReader.class), List.of())
                .search(new CheckpointFilterParams(), PageRequest.of(1, 1));

        assertEquals(2, page.getTotalElements());
        SessionSummaryDTO s = page.getContent().get(0);
        assertEquals("first", s.getPrompt());
        assertEquals(2, s.getFilesTouched());
        assertEquals(30, s.getTokenUsage());
        assertEquals(15, s.getAdditions());
        assertEquals(200, s.getLastCommitTime());
        assertEquals(List.of("later", "squash"), s.getCommits().stream().map(SessionSummaryDTO.Commit::getSha).toList());
        assertNull(s.getFiles());
        assertEquals(List.of(1L, 2L), s.getCommits().get(1).getShares().stream().map(SessionSummaryDTO.Share::checkpointId).toList());
    }

    @Test
    void creditsASessionWithItsShareOfEachFile() {
        SessionRepository sessions = mock(SessionRepository.class);
        CheckpointRepository checkpoints = mock(CheckpointRepository.class);
        CheckpointCommitRepository links = mock(CheckpointCommitRepository.class);
        CheckpointGitReader git = mock(CheckpointGitReader.class);
        Session own = session(1L, "mine", "[\"shared\",\"own\",\"uncommitted\"]");
        when(sessions.findBySessionIdAndRepoId("s", 1L)).thenReturn(List.of(own));
        when(sessions.findByCheckpointIdIn(any())).thenReturn(List.of(own, session(2L, "theirs", "[\"shared\",\"other\"]")));
        when(checkpoints.findAllById(any())).thenReturn(List.of(checkpoint(1L, "A", "squash", 100)));
        when(links.findByCheckpointIdIn(any())).thenReturn(List.of(link(1L, "squash", 100, true)));
        when(links.findByRepoIdAndCommitShaIn(any(), any()))
                .thenReturn(List.of(link(1L, "squash", 100, true), link(2L, "squash", 100, true)));
        when(git.getCommitFileLineStats(1L, "squash")).thenReturn(Optional.of(Map.of(
                "shared", new CheckpointGitReader.LineStats(10, 4),
                "own", new CheckpointGitReader.LineStats(3, 0),
                "other", new CheckpointGitReader.LineStats(7, 7))));

        SessionSummaryDTO s = new SessionSearchService(mock(CheckpointFilterRepository.class), sessions, checkpoints, links,
                mock(RepoRepository.class), mock(CheckpointService.class), git, List.of()).get(1L, "s");

        assertEquals(List.of(
                new SessionSummaryDTO.TouchedFile("own", 3, 0, 1L),
                new SessionSummaryDTO.TouchedFile("shared", 5, 2, 1L),
                new SessionSummaryDTO.TouchedFile("uncommitted", 0, 0, 1L)), s.getFiles());
        assertEquals("mine", s.getPrompts().get(0).prompt());
    }

    private static Session session(Long checkpointId, String prompt, String files) {
        Session s = new Session();
        s.setCheckpointId(checkpointId);
        s.setPromptPreview(prompt);
        s.setFilesTouchedJson(files);
        s.setInputTokens(4L);
        s.setOutputTokens(6L);
        return s;
    }

    private static Checkpoint checkpoint(Long id, String checkpointId, String sha, long time) {
        Checkpoint c = new Checkpoint();
        c.setId(id);
        c.setRepoId(1L);
        c.setCheckpointId(checkpointId);
        c.setCommitSha(sha);
        c.setCommitTime(time);
        c.setAdditions(5);
        return c;
    }

    private static CheckpointCommit link(Long checkpointId, String sha, long time, boolean onBranch) {
        CheckpointCommit l = new CheckpointCommit();
        l.setCheckpointId(checkpointId);
        l.setCommitSha(sha);
        l.setCommitTime(time);
        l.setOnBranch(onBranch);
        return l;
    }
}

package com.mzfuture.entire.checkpoint.controller;

import com.mzfuture.entire.checkpoint.dto.response.CommitGraphDTO;
import com.mzfuture.entire.checkpoint.service.CommitGraphService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/// Commit graph APIs: git history of a repository's branches with the AI checkpoints on it
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/graph")
@Tag(name = "Commit graph", description = "Git history of a repository with linked checkpoints")
public class CommitGraphController {

    private final CommitGraphService commitGraphService;

    @GetMapping
    @Operation(summary = "Commit graph", description = "Commits of the given branches (all local branches when none), newest first in topological order, each with its parents, the branch heads pointing at it and its linked checkpoints. At most `limit` commits (max 2000).")
    public CommitGraphDTO graph(@RequestParam Long repoId,
                                @RequestParam(required = false) List<String> branches,
                                @RequestParam(defaultValue = "300") int limit,
                                @RequestParam(defaultValue = "true") boolean hidePages) {
        return commitGraphService.getGraph(repoId, branches, limit, hidePages);
    }
}

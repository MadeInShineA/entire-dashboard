package com.mzfuture.entire.checkpoint.repository;

import com.mzfuture.entire.checkpoint.dto.request.CheckpointFilterParams;
import org.springframework.stereotype.Repository;

import com.mzfuture.entire.checkpoint.dto.response.RepoOptionDTO;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Helper for checkpoint filter dropdown queries (distinct repos, commit authors, branches).
 * Each dropdown applies every other active filter, but not its own, so its options stay selectable.
 */
@Repository
public class CheckpointFilterRepository {

    @PersistenceContext
    private EntityManager entityManager;

    /// Filter whose own condition a dropdown query leaves out
    private enum Facet { REPO, AUTHOR, BRANCH }

    public List<RepoOptionDTO> findDistinctRepos(CheckpointFilterParams params) {
        // Name from the repository itself: checkpoint.repoName is a copy taken at sync time, so a renamed
        // repository would otherwise be listed twice under the same id
        StringBuilder jpql = new StringBuilder(
                "SELECT DISTINCT new com.mzfuture.entire.checkpoint.dto.response.RepoOptionDTO(r.id, r.name) " +
                        "FROM Checkpoint c, Repo r WHERE r.id = c.repoId ");
        Map<String, Object> bindParams = appendConditions(jpql, params, Facet.REPO);
        jpql.append(" ORDER BY r.name");
        return run(jpql, bindParams, RepoOptionDTO.class);
    }

    public List<String> findDistinctCommitAuthors(CheckpointFilterParams params) {
        StringBuilder jpql = new StringBuilder(
                "SELECT DISTINCT c.commitAuthorName FROM Checkpoint c WHERE c.commitAuthorName IS NOT NULL ");
        Map<String, Object> bindParams = appendConditions(jpql, params, Facet.AUTHOR);
        jpql.append(" ORDER BY c.commitAuthorName");
        return run(jpql, bindParams, String.class);
    }

    public List<String> findDistinctBranches(CheckpointFilterParams params) {
        StringBuilder jpql = new StringBuilder(
                "SELECT DISTINCT c.branch FROM Checkpoint c WHERE c.branch IS NOT NULL AND c.branch <> '' ");
        Map<String, Object> bindParams = appendConditions(jpql, params, Facet.BRANCH);
        jpql.append(" ORDER BY c.branch");
        return run(jpql, bindParams, String.class);
    }

    /// An agent session of a repository
    public record SessionKey(String sessionId, Long repoId) {}

    /// Agent sessions with at least one checkpoint matching every filter, latest matching commit first
    public List<SessionKey> findSessionKeys(CheckpointFilterParams params) {
        StringBuilder jpql = new StringBuilder(
                "SELECT s.sessionId, c.repoId FROM Session s, Checkpoint c " +
                        "WHERE c.id = s.checkpointId AND s.sessionId IS NOT NULL ");
        Map<String, Object> bindParams = appendConditions(jpql, params, null);
        jpql.append(" GROUP BY s.sessionId, c.repoId ORDER BY MAX(c.commitTime) DESC, s.sessionId");
        return run(jpql, bindParams, Object[].class).stream()
                .map(row -> new SessionKey((String) row[0], (Long) row[1]))
                .toList();
    }

    /// Appends the time range and every filter except {@code skip}'s to a query on alias {@code c}
    private static Map<String, Object> appendConditions(StringBuilder jpql, CheckpointFilterParams params, Facet skip) {
        Map<String, Object> bindParams = new HashMap<>();
        jpql.append(" AND c.commitTime >= :startTime AND c.commitTime <= :endTime ");
        bindParams.put("startTime", params.getStartTime());
        bindParams.put("endTime", params.getEndTime());
        if (StringUtils.hasText(params.getCommitMessage())) {
            jpql.append(" AND LOWER(c.commitMessage) LIKE LOWER(CONCAT('%', :commitMessage, '%')) ");
            bindParams.put("commitMessage", params.getCommitMessage());
        }
        if (skip != Facet.REPO && params.getRepoIds() != null && !params.getRepoIds().isEmpty()) {
            jpql.append(" AND c.repoId IN :repoIds ");
            bindParams.put("repoIds", params.getRepoIds());
        }
        if (skip != Facet.AUTHOR && params.getCommitAuthorNames() != null && !params.getCommitAuthorNames().isEmpty()) {
            jpql.append(" AND c.commitAuthorName IN :commitAuthorNames ");
            bindParams.put("commitAuthorNames", params.getCommitAuthorNames());
        }
        if (skip != Facet.BRANCH && params.getBranches() != null && !params.getBranches().isEmpty()) {
            jpql.append(" AND c.branch IN :branches ");
            bindParams.put("branches", params.getBranches());
        }
        return bindParams;
    }

    private <T> List<T> run(StringBuilder jpql, Map<String, Object> bindParams, Class<T> type) {
        TypedQuery<T> query = entityManager.createQuery(jpql.toString(), type);
        bindParams.forEach(query::setParameter);
        return query.getResultList();
    }
}

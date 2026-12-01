package com.mzfuture.entire.gitsync.adapter;

import com.mzfuture.entire.gitrepo.enums.RepositoryPlatform;
import com.mzfuture.entire.common.exception.Errors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/// GitHub platform adapter implementation
@Slf4j
@Component
public class GithubAdapter implements GitPlatformAdapter {

    private static final String API_BASE = "https://api.github.com";

    @Override
    public RepositoryPlatform getPlatform() {
        return RepositoryPlatform.GITHUB;
    }

    @Override
    public String buildAuthUrl(String webUrl, String accessToken) {
        // GitHub format: https://{token}@{host}/{path}.git
        return GitUrlUtils.buildTokenInUserInfoUrl(webUrl, accessToken);
    }

    @Override
    public String buildCommitUrl(String webUrl, String commitSha) {
        if (webUrl == null || webUrl.isBlank() || commitSha == null || commitSha.isBlank()) {
            return null;
        }
        String base = GitUrlUtils.normalizeWebUrlForCommit(webUrl);
        return base != null ? base + "/commit/" + commitSha : null;
    }

    @Override
    public boolean validateToken(String webUrl, String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return false;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + "/user"))
                    .header("Authorization", "token " + accessToken)
                    .header("Accept", "application/vnd.github.v3+json")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            HttpResponse<String> response = HttpClient.newHttpClient()
                    .send(request, HttpResponse.BodyHandlers.ofString());

            return response.statusCode() == 200;
        } catch (Exception e) {
            log.debug("GitHub token validation failed: {}", e.getMessage());
            return false;
        }
    }

    /// GET /repos/{owner}/{repo}/pages: source.branch for a site deployed from a branch ("legacy" build type).
    /// A "workflow" site is built by Actions, usually from main, so it has no Pages branch.
    @Override
    public Optional<String> findPagesBranch(String webUrl, String accessToken) {
        String base = webUrl == null ? null : GitUrlUtils.normalizeWebUrlForCommit(webUrl);
        if (base == null) {
            return Optional.empty();
        }
        URI uri = URI.create(base);
        // github.com only: GitHub Enterprise serves its API elsewhere
        if (!"github.com".equalsIgnoreCase(uri.getHost())) {
            return Optional.empty();
        }
        String path = uri.getPath().replaceAll("^/+", "");
        if (path.split("/").length != 2) {
            return Optional.empty();
        }
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + "/repos/" + path + "/pages"))
                    .header("Accept", "application/vnd.github+json")
                    .timeout(Duration.ofSeconds(10))
                    .GET();
            if (accessToken != null && !accessToken.isBlank()) {
                request.header("Authorization", "token " + accessToken);
            }
            HttpResponse<String> response = HttpClient.newHttpClient()
                    .send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                // 404: no Pages site (or no access to its settings)
                return Optional.empty();
            }
            JsonNode body = OBJECT_MAPPER.readTree(response.body());
            if ("workflow".equals(body.path("build_type").asText())) {
                return Optional.empty();
            }
            String branch = body.path("source").path("branch").asText("");
            return branch.isBlank() ? Optional.empty() : Optional.of(branch);
        } catch (Exception e) {
            log.debug("GitHub Pages lookup failed for {}: {}", path, e.getMessage());
            return Optional.empty();
        }
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

}

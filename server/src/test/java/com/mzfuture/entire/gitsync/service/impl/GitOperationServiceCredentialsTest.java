package com.mzfuture.entire.gitsync.service.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GitOperationServiceCredentialsTest {

    @Test
    void removesTokenOnlyUserInfo() {
        assertEquals("https://github.com/owner/repo.git",
                GitOperationServiceImpl.withoutCredentials("https://ghp_secret@github.com/owner/repo.git"));
    }

    @Test
    void removesUserAndToken() {
        assertEquals("https://gitlab.example.com/group/repo.git",
                GitOperationServiceImpl.withoutCredentials("https://oauth2:glpat-secret@gitlab.example.com/group/repo.git"));
    }

    @Test
    void keepsPort() {
        assertEquals("https://gitea.example.com:3000/owner/repo.git",
                GitOperationServiceImpl.withoutCredentials("https://user:secret@gitea.example.com:3000/owner/repo.git"));
    }

    @Test
    void leavesUrlWithoutCredentialsUnchanged() {
        assertEquals("https://github.com/owner/repo.git",
                GitOperationServiceImpl.withoutCredentials("https://github.com/owner/repo.git"));
    }
}

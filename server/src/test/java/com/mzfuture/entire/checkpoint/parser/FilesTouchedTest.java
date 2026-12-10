package com.mzfuture.entire.checkpoint.parser;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilesTouchedTest {

    @Test
    void recognizesAFileNamedInACommand() {
        String path = "data/updates/country-aliases.json";
        assertTrue(FilesTouched.names("git add data/updates/country-aliases.json && git commit", path));
        assertTrue(FilesTouched.names("cd data/updates && sed -i s/a/b/ country-aliases.json", path));
        assertFalse(FilesTouched.names("rm old-country-aliases.json", path));
        assertFalse(FilesTouched.names("git add -A", path));
    }

    @Test
    void findsTheRepositoryPathOfFilesNamedInATranscript() {
        Set<String> changed = Set.of("web/src/views/MapView.vue", "docs/README.md");
        Set<String> existing = Set.of("README.md", "docs/README.md", "web/src/i18n/en.js", "a/index.js", "b/index.js");

        // Changed by the commits: preferred over a file of the same name elsewhere
        assertEquals(Set.of("web/src/views/MapView.vue", "docs/README.md"),
                FilesTouched.inRepository(List.of("MapView.vue", "web/src/views/MapView.vue", "README.md"), changed, existing));
        // Edited but not committed yet
        assertEquals(Set.of("web/src/i18n/en.js"), FilesTouched.inRepository(List.of("i18n/en.js"), changed, existing));
        // Outside the repository, or several candidates
        assertEquals(Set.of(), FilesTouched.inRepository(List.of("agent-notes.md", "index.js"), changed, existing));
    }
}

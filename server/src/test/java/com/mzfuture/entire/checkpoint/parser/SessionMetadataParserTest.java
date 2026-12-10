package com.mzfuture.entire.checkpoint.parser;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SessionMetadataParserTest {

    private final SessionMetadataParser parser = new SessionMetadataParser();

    @Test
    void keepsEveryLineOfTheLastPrompt() {
        assertEquals("second\n\nmore", parser.getLastPrompt("first\n\n---\n\nsecond\n\nmore\n"));
    }

    @Test
    void doesNotCutALongPrompt() {
        String prompt = "x".repeat(584) + "\n" + "y".repeat(100_000);
        assertEquals(prompt, parser.getLastPrompt("first\n\n---\n\n" + prompt));
    }

    @Test
    void hasNoPromptWhenBlank() {
        assertNull(parser.getLastPrompt(null));
        assertNull(parser.getLastPrompt(" \n"));
    }
}

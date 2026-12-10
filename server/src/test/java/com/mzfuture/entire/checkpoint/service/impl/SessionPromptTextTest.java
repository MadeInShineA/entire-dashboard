package com.mzfuture.entire.checkpoint.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mzfuture.entire.checkpoint.dto.response.NormalizedTranscriptDTO;
import com.mzfuture.entire.checkpoint.dto.response.TranscriptMessageViewDTO;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// The prompt read from a transcript is kept complete
class SessionPromptTextTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void keepsAllLinesOfALongPrompt() {
        String prompt = "x".repeat(584) + "\n\nsecond paragraph";
        assertEquals(prompt, SessionServiceImpl.promptText(mapper.valueToTree(prompt)));
    }

    @Test
    void joinsTextBlocksAndSkipsOthers() throws Exception {
        assertEquals("one\ntwo", SessionServiceImpl.promptText(mapper.readTree(
                "[{\"type\":\"text\",\"text\":\"one\"},{\"type\":\"image\"},{\"type\":\"text\",\"text\":\"two\"}]")));
        assertNull(SessionServiceImpl.promptText(mapper.readTree("[{\"type\":\"image\"}]")));
    }

    @Test
    void doesNotTakeClearForAPrompt() {
        SessionServiceImpl service = new SessionServiceImpl(null, null, null, null, null, null, null);
        String line = "{\"type\":\"user\",\"message\":{\"content\":\"<command-name>/%s</command-name>\"}}";
        assertFalse(service.isPrompt(line.formatted("clear")));
        assertTrue(service.isPrompt(line.formatted("review")));
    }

    @Test
    void recognizesATranscriptWithoutReplies() {
        assertTrue(SessionServiceImpl.promptsOnly(transcript("user", "user")));
        assertFalse(SessionServiceImpl.promptsOnly(transcript("user", "assistant")));
        assertFalse(SessionServiceImpl.promptsOnly(transcript()));
    }

    private static NormalizedTranscriptDTO transcript(String... roles) {
        NormalizedTranscriptDTO dto = new NormalizedTranscriptDTO();
        dto.setMessages(Arrays.stream(roles).map(role -> {
            TranscriptMessageViewDTO m = new TranscriptMessageViewDTO();
            m.setRole(role);
            return m;
        }).toList());
        return dto;
    }
}

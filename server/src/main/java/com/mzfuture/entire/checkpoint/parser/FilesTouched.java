package com.mzfuture.entire.checkpoint.parser;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// Reads a session's files_touched list, stored as a JSON array (Session.filesTouchedJson)
public final class FilesTouched {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FilesTouched() {
    }

    /// Paths in the repository of files named in a transcript. A transcript can name them without their first
    /// folders, and names files outside the repository too (the agent's notes...): those are left out.
    ///
    /// @param named the files as the transcript names them
    /// @param changed paths the checkpoint's commits changed, tried first
    /// @param existing all files of its branch
    public static Set<String> inRepository(Collection<String> named, Set<String> changed, Set<String> existing) {
        Set<String> result = new LinkedHashSet<>();
        for (String name : named) {
            for (Set<String> paths : List.of(changed, existing)) {
                List<String> matches = paths.contains(name) ? List.of(name)
                        : paths.stream().filter(p -> p.endsWith("/" + name)).toList();
                if (matches.size() == 1) {
                    result.add(matches.get(0));
                }
                if (!matches.isEmpty()) {
                    break;
                }
            }
        }
        return result;
    }

    /// Whether a text (a command, a script...) names a file, by its path or by its name alone
    public static boolean names(String text, String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        for (int i = text.indexOf(name); i >= 0; i = text.indexOf(name, i + 1)) {
            int end = i + name.length();
            boolean startsName = i == 0 || !isNameChar(text.charAt(i - 1)) && text.charAt(i - 1) != '.';
            boolean endsName = end == text.length() || !isNameChar(text.charAt(end));
            if (startsName && endsName) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }

    /// @return the paths; empty when there are none or the JSON cannot be read
    public static List<String> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}

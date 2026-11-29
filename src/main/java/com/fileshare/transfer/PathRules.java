package com.fileshare.transfer;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Rules for names and relative paths that arrive from the network. Shared by sender and receiver. */
final class PathRules {

    static final int MAX_DEPTH = 32;
    static final int MAX_PATH_LENGTH = 1024;

    /** Names Windows treats as devices, with or without an extension. Rejected on every OS for portability. */
    private static final Pattern RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");
    private static final String ILLEGAL_CHARACTERS = "<>:\"|?*\\/";

    private PathRules() {
    }

    /** True if {@code name} is one safe path segment (a file or folder name). */
    static boolean isSafeName(String name) {
        if (name.isEmpty() || name.length() > ProtocolConstants.MAX_FILE_NAME_LENGTH) {
            return false;
        }
        if (name.equals(".") || name.equals("..") || name.endsWith(".") || name.endsWith(" ")) {
            return false; // Windows silently strips trailing dots and spaces
        }
        if (RESERVED.matcher(name).matches()) {
            return false;
        }
        return name.codePoints().noneMatch(cp -> ILLEGAL_CHARACTERS.indexOf(cp) >= 0
                || Character.isISOControl(cp)
                || Character.getType(cp) == Character.FORMAT); // e.g. U+202E, used to disguise names
    }

    /** Splits a '/'-separated relative path into safe segments, or returns empty if anything is unsafe. */
    static Optional<List<String>> parseRelativePath(String path) {
        if (path.isEmpty() || path.length() > MAX_PATH_LENGTH) {
            return Optional.empty();
        }
        String[] parts = path.split("/", -1); // -1 keeps empty segments, so "a//b" and "a/" are caught
        if (parts.length > MAX_DEPTH) {
            return Optional.empty();
        }
        for (String part : parts) {
            if (!isSafeName(part)) {
                return Optional.empty();
            }
        }
        return Optional.of(List.of(parts));
    }
}
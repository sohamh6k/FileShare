package com.fileshare.transfer;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** The listing of a folder transfer: its name plus every directory and file (relative path and size). */
record FolderManifest(String folderName, List<Entry> entries) {

    /** @param path '/'-separated, relative to the folder; size is 0 for directories */
    record Entry(boolean directory, String path, long size) {
    }

    /** Hard protocol limit, so a request can never make the receiver hold an unbounded listing. */
    static final int MAX_ENTRIES = 100_000;

    private static final int TYPE_DIRECTORY = 0;
    private static final int TYPE_FILE = 1;

    void write(DataOutputStream out) throws IOException {
        out.writeUTF(folderName);
        out.writeInt(entries.size());
        for (Entry entry : entries) {
            out.writeByte(entry.directory() ? TYPE_DIRECTORY : TYPE_FILE);
            out.writeUTF(entry.path());
            if (!entry.directory()) {
                out.writeLong(entry.size());
            }
        }
    }

    /** Reads a manifest; empty if it is malformed or larger than {@link #MAX_ENTRIES}. */
    static Optional<FolderManifest> read(DataInputStream in) throws IOException {
        String name = in.readUTF();
        int count = in.readInt();
        if (count < 0 || count > MAX_ENTRIES) {
            return Optional.empty();
        }
        List<Entry> entries = new ArrayList<>(Math.min(count, 1024));
        for (int i = 0; i < count; i++) {
            int type = in.readUnsignedByte();
            if (type != TYPE_DIRECTORY && type != TYPE_FILE) {
                return Optional.empty();
            }
            String path = in.readUTF();
            long size = type == TYPE_FILE ? in.readLong() : 0;
            entries.add(new Entry(type == TYPE_DIRECTORY, path, size));
        }
        return Optional.of(new FolderManifest(name, List.copyOf(entries)));
    }

    int fileCount() {
        return (int) entries.stream().filter(entry -> !entry.directory()).count();
    }

    /** Total size of all files (saturates instead of overflowing). */
    long totalBytes() {
        long total = 0;
        for (Entry entry : entries) {
            if (!entry.directory() && entry.size() > 0) {
                total = total > Long.MAX_VALUE - entry.size() ? Long.MAX_VALUE : total + entry.size();
            }
        }
        return total;
    }

    /**
     * Checks the whole manifest. The text is meant for the SENDER's own user; the receiver
     * must not echo it (it contains names chosen by the other side).
     */
    Optional<String> findProblem() {
        if (!PathRules.isSafeName(folderName)) {
            return Optional.of("The folder name is not allowed: " + folderName);
        }
        Set<String> explicit = new HashSet<>();    // entries that were listed
        Set<String> directories = new HashSet<>(); // listed or implied directories
        Set<String> files = new HashSet<>();

        for (Entry entry : entries) {
            if (entry.size() < 0) {
                return Optional.of("Invalid size for: " + entry.path());
            }
            Optional<List<String>> parsed = PathRules.parseRelativePath(entry.path());
            if (parsed.isEmpty()) {
                return Optional.of("Unsafe or unsupported path: " + entry.path());
            }
            List<String> segments = parsed.get();
            // Lower-case keys: "A.txt" and "a.txt" would overwrite each other on Windows and macOS.
            String key = String.join("/", segments).toLowerCase(Locale.ROOT);

            StringBuilder ancestor = new StringBuilder();
            for (int i = 0; i < segments.size() - 1; i++) {
                if (i > 0) {
                    ancestor.append('/');
                }
                ancestor.append(segments.get(i).toLowerCase(Locale.ROOT));
                if (files.contains(ancestor.toString())) {
                    return Optional.of("A file and a folder share the name: " + entry.path());
                }
                directories.add(ancestor.toString());
            }

            if (entry.directory()) {
                if (!explicit.add(key) || files.contains(key)) {
                    return Optional.of("Duplicate or conflicting path: " + entry.path());
                }
                directories.add(key);
            } else {
                if (!explicit.add(key) || directories.contains(key)) {
                    return Optional.of("Duplicate or conflicting path: " + entry.path());
                }
                files.add(key);
            }
        }
        return Optional.empty();
    }
}
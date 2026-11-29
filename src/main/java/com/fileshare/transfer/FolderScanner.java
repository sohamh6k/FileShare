package com.fileshare.transfer;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists a folder for sending. Symbolic links, junctions and other special entries are
 * never followed or sent; they are skipped and counted so the user can be told.
 */
final class FolderScanner {

    /** @param files the local files, in the same order as the file entries of the manifest */
    record Scan(FolderManifest manifest, List<Path> files, int skippedLinks) {
    }

    private FolderScanner() {
    }

    static Scan scan(Path folder) throws TransferException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            throw new TransferException("Not a folder (symbolic links are not followed): " + folder);
        }
        Path root = folder.toAbsolutePath().normalize();
        Path rootName = root.getFileName();
        if (rootName == null) {
            throw new TransferException("Please choose a folder, not a drive root: " + folder);
        }

        List<FolderManifest.Entry> entries = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        int[] skipped = {0};
        boolean[] tooMany = {false};

        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() { // does not follow links by default
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.isSymbolicLink() || attrs.isOther()) { // link or Windows junction
                        skipped[0]++;
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    entries.add(new FolderManifest.Entry(true, relative(root, dir), 0));
                    return limitReached();
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile()) { // symbolic link or special file
                        skipped[0]++;
                        return FileVisitResult.CONTINUE;
                    }
                    entries.add(new FolderManifest.Entry(false, relative(root, file), attrs.size()));
                    files.add(file);
                    return limitReached();
                }

                private FileVisitResult limitReached() {
                    if (entries.size() > FolderManifest.MAX_ENTRIES) {
                        tooMany[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new TransferException("Could not read the folder: " + e.getMessage(), e);
        }

        if (tooMany[0]) {
            throw new TransferException("The folder has more than " + FolderManifest.MAX_ENTRIES + " entries.");
        }
        FolderManifest manifest = new FolderManifest(rootName.toString(), List.copyOf(entries));
        var problem = manifest.findProblem();

        if (problem.isPresent()) {
            throw new TransferException(
                    "This folder cannot be sent. " + problem.get());
        }
        return new Scan(manifest, List.copyOf(files), skipped[0]);
    }

    private static String relative(Path root, Path path) {
        List<String> parts = new ArrayList<>();
        for (Path part : root.relativize(path)) {
            parts.add(part.toString());
        }
        return String.join("/", parts);
    }
}
package com.fileshare.transfer;

import com.fileshare.transfer.FolderManifest.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FolderManifestTest {

    private static Entry file(String path) {
        return new Entry(false, path, 10);
    }

    private static Entry dir(String path) {
        return new Entry(true, path, 0);
    }

    private static FolderManifest manifest(Entry... entries) {
        return new FolderManifest("photos", List.of(entries));
    }

    @Test
    void nestedFoldersAndEmptyDirectoriesAreValid() {
        assertTrue(manifest(dir("a"), dir("a/b"), file("a/b/c.txt"), file("top.txt"), dir("empty"))
                .findProblem().isEmpty());
    }

    @Test
    void filesMayBeListedBeforeTheirDirectory() {
        assertTrue(manifest(file("a/b.txt"), dir("a")).findProblem().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../x.txt", "a/../x.txt", "/abs.txt", "a//b.txt", "a/", "a\\b.txt", "CON/x.txt",
            "a/nul.txt", "dir./x.txt", "dir /x.txt", "a:b.txt", "bad\u202Ename.txt", "", "."})
    void unsafePathsAreRejected(String path) {
        assertTrue(manifest(file(path)).findProblem().isPresent(), "should be rejected: " + path);
    }

    @Test
    void duplicatesAreRejectedIgnoringCase() {
        assertTrue(manifest(file("A.txt"), file("a.txt")).findProblem().isPresent());
        assertTrue(manifest(file("a.txt"), file("a.txt")).findProblem().isPresent());
    }

    @Test
    void fileAndDirectoryWithTheSameNameConflict() {
        assertTrue(manifest(file("x"), file("x/y.txt")).findProblem().isPresent());
        assertTrue(manifest(file("x/y.txt"), file("x")).findProblem().isPresent());
        assertTrue(manifest(dir("d"), file("d")).findProblem().isPresent());
    }

    @Test
    void depthIsLimited() {
        String allowed = "a/".repeat(PathRules.MAX_DEPTH - 1) + "f.txt";
        String tooDeep = "a/".repeat(PathRules.MAX_DEPTH) + "f.txt";
        assertTrue(manifest(file(allowed)).findProblem().isEmpty());
        assertTrue(manifest(file(tooDeep)).findProblem().isPresent());
    }

    @Test
    void unsafeFolderNamesAreRejected() {
        for (String name : List.of("..", "a/b", "CON", "x.")) {
            assertTrue(new FolderManifest(name, List.of()).findProblem().isPresent(), name);
        }
    }

    @Test
    void countsFilesAndBytes() {
        FolderManifest manifest = manifest(dir("d"), file("d/a"), file("b"));
        assertEquals(2, manifest.fileCount());
        assertEquals(20, manifest.totalBytes());
    }

    @Test
    void survivesAWriteReadRoundTrip() throws IOException {
        FolderManifest original = manifest(dir("a"), file("a/b.txt"), dir("empty"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        original.write(new DataOutputStream(bytes));

        Optional<FolderManifest> read =
                FolderManifest.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));

        assertEquals(Optional.of(original), read);
    }

    @Test
    void oversizedEntryCountIsRejectedBeforeReadingEntries() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeUTF("x");
        out.writeInt(FolderManifest.MAX_ENTRIES + 1);

        assertTrue(FolderManifest.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))).isEmpty());
    }

    @Test
    void unknownEntryTypeIsRejected() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeUTF("x");
        out.writeInt(1);
        out.writeByte(7);

        assertTrue(FolderManifest.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))).isEmpty());
    }
}
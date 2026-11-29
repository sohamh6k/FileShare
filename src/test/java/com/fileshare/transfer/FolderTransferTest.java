package com.fileshare.transfer;

import com.fileshare.transfer.FolderManifest.Entry;
import com.fileshare.transfer.TransferProgress.State;
import com.fileshare.util.Sha256;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class FolderTransferTest {

    private static final long PHOTOS_TOTAL_BYTES = 5 + 300_000 + 4;

    @TempDir
    Path tempDir;

    private final List<TransferProgress> receiverEvents = new CopyOnWriteArrayList<>();
    private FileReceiver receiver;

    @AfterEach
    void stopReceiver() throws Exception {
        if (receiver != null) {
            receiver.close();
        }
    }

    @Test
    void folderIsTransferredWithStructureEmptyDirectoriesAndProgress() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        Path photos = createPhotos();
        List<TransferProgress> senderEvents = new CopyOnWriteArrayList<>();

        FileSender.FolderSendResult result =
                new FileSender(senderEvents::add).sendFolder(photos, "127.0.0.1", port);

        assertEquals(3, result.fileCount());
        assertEquals(PHOTOS_TOTAL_BYTES, result.totalBytes());
        assertEquals(0, result.skippedLinks());
        waitUntil(() -> receiverEvents.stream().anyMatch(p -> p.state() == State.COMPLETED));

        assertSameTree(photos, receivedDir().resolve("photos"));
        assertTrue(Files.isDirectory(receivedDir().resolve("photos/empty")));
        assertTrue(Files.isDirectory(receivedDir().resolve("photos/sub/empty2")));
        assertFolderProgress(senderEvents);
        assertFolderProgress(receiverEvents);
    }

    @Test
    void handlerSeesFolderNameFileCountAndTotalSize() throws Exception {
        AtomicReference<IncomingTransferRequest> seen = new AtomicReference<>();
        int port = start(ReceiverConfig.defaults(), request -> {
            seen.set(request);
            return CompletableFuture.completedFuture(true);
        });

        new FileSender().sendFolder(createPhotos(), "127.0.0.1", port);

        IncomingTransferRequest request = seen.get();
        assertEquals(IncomingTransferRequest.Kind.FOLDER, request.kind());
        assertEquals("photos", request.fileName());
        assertEquals(3, request.fileCount());
        assertEquals(PHOTOS_TOTAL_BYTES, request.fileSize());
        assertFalse(request.senderVerified());
    }

    @Test
    void singleFilesStillWork() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        Path file = tempDir.resolve("note.txt");
        Files.writeString(file, "hello");

        new FileSender().send(file, "127.0.0.1", port);

        assertEquals("hello", Files.readString(receivedDir().resolve("note.txt")));
    }

    @Test
    void declinedFolderCreatesNothing() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.DECLINE_ALL);

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().sendFolder(createPhotos(), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("declined"));
        assertReceivedDirectoryEmpty();
    }

    @Test
    void existingFoldersAreNeverOverwritten() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        Path photos = createPhotos();

        new FileSender().sendFolder(photos, "127.0.0.1", port);
        Files.writeString(receivedDir().resolve("photos/a.txt"), "edited by the user");
        new FileSender().sendFolder(photos, "127.0.0.1", port);

        assertEquals("edited by the user", Files.readString(receivedDir().resolve("photos/a.txt")));
        assertSameTree(photos, receivedDir().resolve("photos (1)"));
    }

    @Test
    void tooManyFilesAreRejectedWithoutAskingTheUser() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        int port = start(ReceiverConfig.defaults().withMaxFileCount(2), request -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        });

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().sendFolder(createPhotos(), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("more files"));
        assertEquals(0, asked.get());
    }

    @Test
    void totalSizeLimitAppliesToWholeFolders() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        int port = start(ReceiverConfig.defaults().withMaxFileSizeBytes(1000), request -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        });

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().sendFolder(createPhotos(), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("larger"));
        assertEquals(0, asked.get());
    }

    @Test
    void symbolicLinksAreSkippedNotFollowed() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        Path photos = createPhotos();
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "do not leak");
        boolean linked;
        try {
            Files.createSymbolicLink(photos.resolve("link.txt"), secret);
            linked = true;
        } catch (IOException | UnsupportedOperationException e) {
            linked = false;
        }
        assumeTrue(linked, "Symbolic links are not available on this system");

        FileSender.FolderSendResult result = new FileSender().sendFolder(photos, "127.0.0.1", port);

        assertEquals(1, result.skippedLinks());
        assertEquals(3, result.fileCount());
        assertFalse(Files.exists(receivedDir().resolve("photos/link.txt")));
    }

    @Test
    void corruptedFileInAFolderRemovesTheWholeFolder() throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        byte[] one = "first".getBytes();
        byte[] two = "second".getBytes();
        FolderManifest manifest = new FolderManifest("raw", List.of(
                new Entry(false, "one.txt", one.length), new Entry(false, "dir/two.txt", two.length)));

        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            writeFolderRequest(out, manifest);
            assertEquals(TransferStatus.ACCEPTED.code(), in.readUnsignedByte());

            out.write(one);
            out.write(Sha256.newDigest().digest(one));
            out.write(two);
            out.write(new byte[Sha256.LENGTH]); // wrong checksum
            out.flush();
            assertEquals(TransferStatus.CHECKSUM_MISMATCH.code(), in.readUnsignedByte());
        }

        waitUntil(() -> receiverEvents.stream().anyMatch(p -> p.state() == State.FAILED));
        assertReceivedDirectoryEmpty();
    }

    @Test
    void abortedFolderTransferLeavesNothingBehind() throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        FolderManifest manifest = new FolderManifest("raw", List.of(new Entry(false, "big.bin", 1000)));

        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            writeFolderRequest(out, manifest);
            assertEquals(TransferStatus.ACCEPTED.code(), in.readUnsignedByte());
            out.write(new byte[100]); // promised 1000 bytes
            out.flush();
        } // connection closes mid-transfer

        waitUntil(() -> receiverEvents.stream().anyMatch(p -> p.state() == State.FAILED));
        assertReceivedDirectoryEmpty();
    }

    @Test
    void pathTraversalInTheListingIsRejected() throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        FolderManifest manifest = new FolderManifest("raw", List.of(new Entry(false, "../evil.txt", 4)));

        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            writeFolderRequest(out, manifest);
            int status = new DataInputStream(socket.getInputStream()).readUnsignedByte();
            assertEquals(TransferStatus.INVALID_REQUEST.code(), status);
        }

        assertFalse(Files.exists(tempDir.resolve("evil.txt")));
        assertReceivedDirectoryEmpty();
    }

    @Test
    void invalidFileCountLimitIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ReceiverConfig.defaults().withMaxFileCount(0));
        assertThrows(IllegalArgumentException.class,
                () -> ReceiverConfig.defaults().withMaxFileCount(FolderManifest.MAX_ENTRIES + 1));
    }

    // ---------- helpers ----------

    private int start(ReceiverConfig config, TransferRequestHandler handler) throws Exception {
        receiver = new FileReceiver(0, receivedDir(), config, handler, receiverEvents::add);
        receiver.start();
        return receiver.getLocalPort();
    }

    private Path receivedDir() {
        return tempDir.resolve("received");
    }

    /** photos/{a.txt, sub/b.bin, sub/deeper/c.txt} plus the empty directories photos/empty and photos/sub/empty2. */
    private Path createPhotos() throws IOException {
        Path photos = tempDir.resolve("photos");
        Files.createDirectories(photos.resolve("sub/deeper"));
        Files.createDirectories(photos.resolve("empty"));
        Files.createDirectories(photos.resolve("sub/empty2"));
        Files.writeString(photos.resolve("a.txt"), "hello");
        byte[] data = new byte[300_000];
        new Random(5).nextBytes(data);
        Files.write(photos.resolve("sub/b.bin"), data);
        Files.writeString(photos.resolve("sub/deeper/c.txt"), "deep");
        return photos;
    }

    private static void writeFolderRequest(DataOutputStream out, FolderManifest manifest) throws IOException {
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeByte(ProtocolConstants.KIND_FOLDER);
        out.writeLong(0);
        out.writeLong(1);
        out.writeUTF("Test sender");
        manifest.write(out);
        out.flush();
    }

    private static void assertFolderProgress(List<TransferProgress> events) {
        assertFalse(events.isEmpty());
        TransferProgress first = events.get(0);
        TransferProgress last = events.get(events.size() - 1);
        assertEquals("photos", first.fileName());
        assertEquals(State.ACTIVE, first.state());
        assertEquals(0, first.transferredBytes());
        assertEquals(State.COMPLETED, last.state());
        assertEquals(100, last.percent());
        assertEquals(PHOTOS_TOTAL_BYTES, last.totalBytes());
        assertEquals(PHOTOS_TOTAL_BYTES, last.transferredBytes());
    }

    private void assertReceivedDirectoryEmpty() throws IOException {
        try (Stream<Path> entries = Files.list(receivedDir())) {
            assertEquals(0, entries.count(), "no folder, file or staging leftovers may remain");
        }
    }

    /** Compares two directory trees: the same entries (including empty directories) with identical contents. */
    private static void assertSameTree(Path expected, Path actual) throws IOException {
        Map<String, byte[]> expectedTree = snapshot(expected);
        Map<String, byte[]> actualTree = snapshot(actual);
        assertEquals(expectedTree.keySet(), actualTree.keySet());
        for (Map.Entry<String, byte[]> entry : expectedTree.entrySet()) {
            assertArrayEquals(entry.getValue(), actualTree.get(entry.getKey()), entry.getKey());
        }
    }

    private static Map<String, byte[]> snapshot(Path root) throws IOException {
        Map<String, byte[]> tree = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                String relative = root.relativize(path).toString().replace('\\', '/');
                if (Files.isDirectory(path)) {
                    tree.put(relative + "/", new byte[0]);
                } else if (!Files.isSymbolicLink(path)) {
                    tree.put(relative, Files.readAllBytes(path));
                }
            }
        }
        return tree;
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition not met within 5 seconds");
            }
            Thread.sleep(10);
        }
    }
}
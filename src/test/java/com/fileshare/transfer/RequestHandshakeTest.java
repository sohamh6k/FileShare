package com.fileshare.transfer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestHandshakeTest {

    @TempDir
    Path tempDir;

    private FileReceiver receiver;

    @AfterEach
    void stopReceiver() throws Exception {
        if (receiver != null) {
            receiver.close();
        }
    }

    @Test
    void handlerSeesUnverifiedSenderDetailsAndAcceptedFileIsSaved() throws Exception {
        AtomicReference<IncomingTransferRequest> seen = new AtomicReference<>();
        int port = start(ReceiverConfig.defaults(), request -> {
            seen.set(request);
            return CompletableFuture.completedFuture(true);
        });
        SenderInfo alice = new SenderInfo(UUID.randomUUID(), "Alice");

        new FileSender(TransferListener.NONE, alice).send(source("photo.jpg", 1000), "127.0.0.1", port);

        IncomingTransferRequest request = seen.get();
        assertEquals("Alice", request.senderName());
        assertEquals(alice.id(), request.claimedSenderId());
        assertEquals("photo.jpg", request.fileName());
        assertEquals(1000, request.fileSize());
        assertTrue(request.senderAddress().isLoopbackAddress());
        assertFalse(request.senderVerified());
        assertTrue(Files.exists(receivedDir().resolve("photo.jpg")));
    }

    @Test
    void declinedRequestSendsNoDataAndSavesNothing() throws Exception {
        int port = start(ReceiverConfig.defaults(), TransferRequestHandler.DECLINE_ALL);

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().send(source("a.bin", 5_000_000), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("declined"));
        assertNothingReceived();
    }

    @Test
    void decisionMayArriveLaterAsynchronously() throws Exception {
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        CountDownLatch requested = new CountDownLatch(1);
        int port = start(ReceiverConfig.defaults(), request -> {
            requested.countDown();
            return decision;
        });
        Path file = source("late.bin", 1000);

        CompletableFuture<String> sending = sendAsync(file, port);
        assertTrue(requested.await(5, TimeUnit.SECONDS));
        assertFalse(sending.isDone(), "the sender must wait for the user");

        Thread.sleep(200);
        decision.complete(true); // like a user clicking "Accept" in a dialog

        sending.get(10, TimeUnit.SECONDS);
        assertTrue(Files.exists(receivedDir().resolve("late.bin")));
    }

    @Test
    void unansweredRequestTimesOutAndCancelsTheFuture() throws Exception {
        CompletableFuture<Boolean> neverAnswered = new CompletableFuture<>();
        int port = start(ReceiverConfig.defaults().withRequestTimeout(Duration.ofMillis(300)),
                request -> neverAnswered);

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().send(source("a.bin", 1000), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("in time"));
        assertTrue(neverAnswered.isCancelled(), "a UI must be able to see that the request expired");
        assertNothingReceived();
    }

    @Test
    void tooLargeFileIsRejectedWithoutAskingTheUser() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        int port = start(ReceiverConfig.defaults().withMaxFileSizeBytes(1000), request -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        });

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().send(source("big.bin", 2000), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("larger"));
        assertEquals(0, asked.get());
    }

    @Test
    void insufficientDiskSpaceIsRejectedWithoutAskingTheUser() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        int port = start(ReceiverConfig.defaults().withMinFreeSpaceBytes(Long.MAX_VALUE / 2), request -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        });

        TransferException error = assertThrows(TransferException.class,
                () -> new FileSender().send(source("a.bin", 1000), "127.0.0.1", port));

        assertTrue(error.getMessage().contains("disk space"));
        assertEquals(0, asked.get());
    }

    @Test
    void busyReceiverAlwaysDeliversTheBusyReplyEvenForLargeFiles() throws Exception {
        CompletableFuture<Boolean> firstDecision = new CompletableFuture<>();
        CountDownLatch firstRequested = new CountDownLatch(1);
        int port = start(ReceiverConfig.defaults().withMaxConcurrentTransfers(1), request -> {
            firstRequested.countDown();
            return firstDecision; // keeps the only slot occupied
        });
        Path small = source("small.bin", 100);
        Path big = source("big.bin", 5_000_000);

        CompletableFuture<String> first = sendAsync(small, port);
        assertTrue(firstRequested.await(5, TimeUnit.SECONDS));

        for (int attempt = 0; attempt < 5; attempt++) { // the old protocol lost this reply at random
            TransferException error = assertThrows(TransferException.class,
                    () -> new FileSender().send(big, "127.0.0.1", port));
            assertTrue(error.getMessage().contains("busy"), error.getMessage());
        }

        firstDecision.complete(true);
        first.get(10, TimeUnit.SECONDS);
    }

    @Test
    void oldProtocolVersionIsRejected() throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(ProtocolConstants.MAGIC);
            out.writeByte(1); // protocol v1
            out.flush();
            int status = new DataInputStream(socket.getInputStream()).readUnsignedByte();
            assertEquals(TransferStatus.INVALID_REQUEST.code(), status);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"CON", "nul.txt", "COM1.log", "trailing.dot.", "spoof\u202Etxt.exe"})
    void unsafeFileNamesAreRejected(String name) throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        assertEquals(TransferStatus.INVALID_REQUEST.code(), requestStatus(name, 10));
    }

    @Test
    void negativeFileSizeIsRejected() throws Exception {
        start(ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL);
        assertEquals(TransferStatus.INVALID_REQUEST.code(), requestStatus("a.txt", -1));
    }

    // ---------- helpers ----------

    private int start(ReceiverConfig config, TransferRequestHandler handler) throws Exception {
        receiver = new FileReceiver(0, receivedDir(), config, handler, TransferListener.NONE);
        receiver.start();
        return receiver.getLocalPort();
    }

    private Path receivedDir() {
        return tempDir.resolve("received");
    }

    private Path source(String name, int size) throws IOException {
        byte[] data = new byte[size];
        new Random(7).nextBytes(data);
        Path file = tempDir.resolve(name);
        Files.write(file, data);
        return file;
    }

    private static CompletableFuture<String> sendAsync(Path file, int port) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return new FileSender().send(file, "127.0.0.1", port);
            } catch (TransferException e) {
                throw new CompletionException(e);
            }
        });
    }

    private void assertNothingReceived() throws IOException {
        try (Stream<Path> files = Files.list(receivedDir())) {
            assertEquals(0, files.count());
        }
    }

    /** Sends a complete raw request and returns the receiver's first status byte. */
    private int requestStatus(String fileName, long size) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(ProtocolConstants.MAGIC);
            out.writeByte(ProtocolConstants.VERSION);
            out.writeByte(ProtocolConstants.KIND_FILE);
            out.writeLong(0);
            out.writeLong(1);
            out.writeUTF("Mallory");
            out.writeUTF(fileName);
            out.writeLong(size);
            out.flush();
            return new DataInputStream(socket.getInputStream()).readUnsignedByte();
        }
    }
}
package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.State;
import com.fileshare.util.Sha256;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistentTransferTest {

    @TempDir
    Path tempDir;

    private final EventLog receiverEvents = new EventLog();
    private FileReceiver receiver;

    @BeforeEach
    void startReceiver() throws Exception {
        receiver = new FileReceiver(0, receivedDir(), receiverEvents);
        receiver.start();
    }

    @AfterEach
    void stopReceiver() throws Exception {
        receiver.close();
    }

    @Test
    void receiverStaysRunningAndReportsProgressForEveryFile() throws Exception {
        byte[] one = randomBytes(1_500_000, 1);
        byte[] two = randomBytes(2_000_000, 2);
        byte[] three = randomBytes(0, 3); // empty file
        List<Path> files = List.of(source("one.bin", one), source("two.bin", two), source("three.bin", three));
        EventLog senderEvents = new EventLog();

        List<FileSender.Result> results =
                new FileSender(senderEvents).sendAll(files, "127.0.0.1", receiver.getLocalPort());

        assertTrue(results.stream().allMatch(FileSender.Result::succeeded));
        assertArrayEquals(one, Files.readAllBytes(receivedDir().resolve("one.bin")));
        assertArrayEquals(two, Files.readAllBytes(receivedDir().resolve("two.bin")));
        assertArrayEquals(three, Files.readAllBytes(receivedDir().resolve("three.bin")));

        waitUntil(() -> receiverEvents.count(State.COMPLETED) == 3);
        for (String name : List.of("one.bin", "two.bin", "three.bin")) {
            assertWellFormedProgress(senderEvents.forFile(name));
            assertWellFormedProgress(receiverEvents.forFile(name));
        }
    }

    @Test
    void handlesTwoTransfersInFlightAtTheSameTime() throws Exception {
        byte[] dataA = randomBytes(200_000, 1);
        byte[] dataB = randomBytes(200_000, 2);
        int half = 100_000;

        try (Socket a = new Socket("127.0.0.1", receiver.getLocalPort());
             Socket b = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream outA = new DataOutputStream(a.getOutputStream());
            DataOutputStream outB = new DataOutputStream(b.getOutputStream());

            // Both transfers start and stay unfinished...
            writeHeader(outA, a, "a.bin", dataA.length);
            outA.write(dataA, 0, half);
            outA.flush();
            writeHeader(outB, b, "b.bin", dataB.length);
            outB.write(dataB, 0, half);
            outB.flush();

            // ...so the receiver must be handling both at once.
            waitUntil(() -> receiverEvents.inFlight().size() == 2);

            assertEquals(0, finish(outA, a, dataA, half));
            assertEquals(0, finish(outB, b, dataB, half));
        }

        waitUntil(() -> receiverEvents.count(State.COMPLETED) == 2);
        assertArrayEquals(dataA, Files.readAllBytes(receivedDir().resolve("a.bin")));
        assertArrayEquals(dataB, Files.readAllBytes(receivedDir().resolve("b.bin")));
    }

    @Test
    void abortedTransferIsReportedAndCleanedUp() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            writeHeader(out, socket, "broken.bin", 1000);
            out.write(new byte[100]); // promised 1000 bytes, sends only 100
            out.flush();
            waitUntil(() -> !receiverEvents.inFlight().isEmpty());
        } // connection closes mid-transfer

        waitUntil(() -> receiverEvents.count(State.FAILED) == 1);
        TransferProgress failure = receiverEvents.all().stream()
                .filter(p -> p.state() == State.FAILED).findFirst().orElseThrow();
        assertFalse(failure.message().isEmpty());
        try (Stream<Path> files = Files.list(receivedDir())) {
            assertEquals(0, files.count(), "no partial or temporary file may remain");
        }
    }

    @Test
    void sendingContinuesAfterOneFileFails() throws Exception {
        Path good1 = source("good1.bin", randomBytes(1000, 1));
        Path missing = tempDir.resolve("missing.bin");
        Path good2 = source("good2.bin", randomBytes(1000, 2));

        List<FileSender.Result> results = new FileSender()
                .sendAll(List.of(good1, missing, good2), "127.0.0.1", receiver.getLocalPort());

        assertEquals(List.of(true, false, true), results.stream().map(FileSender.Result::succeeded).toList());
        assertNotNull(results.get(1).error());
        assertTrue(Files.exists(receivedDir().resolve("good1.bin")));
        assertTrue(Files.exists(receivedDir().resolve("good2.bin")));
    }

    // ---------- helpers ----------

    private Path receivedDir() {
        return tempDir.resolve("received");
    }

    private Path source(String name, byte[] content) throws IOException {
        Path file = tempDir.resolve(name);
        Files.write(file, content);
        return file;
    }

    private static byte[] randomBytes(int length, long seed) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static void writeHeader(DataOutputStream out, Socket socket,
                                    String name, long size) throws IOException {
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeByte(ProtocolConstants.KIND_FILE);
        out.writeLong(0);
        out.writeLong(1);
        out.writeUTF("Test sender");
        out.writeUTF(name);
        out.writeLong(size);
        out.flush();

        DataInputStream in = new DataInputStream(socket.getInputStream());
        assertEquals(TransferStatus.ACCEPTED.code(), in.readUnsignedByte());
    }

    /** Sends the rest of the data plus the checksum and returns the receiver's final status byte. */
    private static int finish(DataOutputStream out, Socket socket, byte[] data, int alreadySent) throws IOException {
        out.write(data, alreadySent, data.length - alreadySent);
        out.write(Sha256.newDigest().digest(data));
        out.flush();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        return in.readUnsignedByte();   // final status
    }

    private static void assertWellFormedProgress(List<TransferProgress> events) {
        assertFalse(events.isEmpty());
        TransferProgress first = events.get(0);
        TransferProgress last = events.get(events.size() - 1);
        assertEquals(State.ACTIVE, first.state());
        assertEquals(0, first.transferredBytes());
        assertEquals(State.COMPLETED, last.state());
        assertEquals(100, last.percent());
        assertEquals(last.totalBytes(), last.transferredBytes());
        long previous = 0;
        for (TransferProgress p : events) {
            assertTrue(p.transferredBytes() >= previous, "progress must never go backwards");
            previous = p.transferredBytes();
        }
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

    /** Thread-safe recorder of progress events. */
    private static final class EventLog implements TransferListener {
        private final List<TransferProgress> events = new CopyOnWriteArrayList<>();

        @Override
        public void transferUpdated(TransferProgress progress) {
            events.add(progress);
        }

        List<TransferProgress> all() {
            return events;
        }

        List<TransferProgress> forFile(String name) {
            return events.stream().filter(p -> p.fileName().equals(name)).toList();
        }

        long count(State state) {
            return events.stream().filter(p -> p.state() == state).count();
        }

        /** IDs of transfers whose latest event is ACTIVE. */
        Set<UUID> inFlight() {
            Map<UUID, State> latest = new HashMap<>();
            for (TransferProgress p : events) {
                latest.put(p.id(), p.state());
            }
            return latest.entrySet().stream()
                    .filter(e -> e.getValue() == State.ACTIVE)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
        }
    }
}
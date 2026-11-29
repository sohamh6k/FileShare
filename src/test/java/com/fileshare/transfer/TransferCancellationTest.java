package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.State;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransferCancellationTest {

    @TempDir
    Path tempDir;

    private final List<TransferProgress> events = new CopyOnWriteArrayList<>();
    private FileReceiver receiver;

    @AfterEach
    void stopReceiver() throws Exception {
        if (receiver != null) {
            receiver.close();
        }
    }

    @Test
    void receiverCancelsAnAcceptedTransferAndCleansUp() throws Exception {
        AtomicReference<UUID> requestId = new AtomicReference<>();
        receiver = new FileReceiver(0, receivedDir(), ReceiverConfig.defaults(), request -> {
            requestId.set(request.requestId());
            return CompletableFuture.completedFuture(true);
        }, events::add);
        receiver.start();

        try (Socket socket = new Socket("127.0.0.1", receiver.getLocalPort())) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            writeFileRequest(out, "big.bin", 1000);
            assertEquals(TransferStatus.ACCEPTED.code(), in.readUnsignedByte());
            out.write(new byte[100]); // 900 bytes are still missing
            out.flush();

            waitUntil(() -> !events.isEmpty());
            assertEquals(requestId.get(), events.get(0).id(), "progress ID must equal the request ID");

            assertTrue(receiver.cancelTransfer(requestId.get()));
            waitUntil(() -> events.stream().anyMatch(p -> p.state() == State.FAILED));
        }

        waitUntil(() -> !receiver.cancelTransfer(requestId.get())); // the transfer is gone
        try (Stream<Path> files = Files.list(receivedDir())) {
            assertEquals(0, files.count(), "no partial or temporary file may remain");
        }
    }

    @Test
    void cancellingAnUnknownTransferDoesNothing() throws Exception {
        receiver = new FileReceiver(0, receivedDir());
        assertFalse(receiver.cancelTransfer(UUID.randomUUID()));
    }

    @Test
    void interruptingASenderThreadCancelsItsTransfer() throws Exception {
        CountDownLatch requested = new CountDownLatch(1);
        receiver = new FileReceiver(0, receivedDir(), ReceiverConfig.defaults(), request -> {
            requested.countDown();
            return new CompletableFuture<>(); // the "user" never answers
        }, TransferListener.NONE);
        receiver.start();
        Path file = tempDir.resolve("a.bin");
        Files.write(file, new byte[1000]);
        List<TransferProgress> senderEvents = new CopyOnWriteArrayList<>();
        AtomicReference<TransferException> failure = new AtomicReference<>();

        // The GUI cancels a send by interrupting its virtual thread.
        Thread sender = Thread.ofVirtual().start(() -> {
            try {
                new FileSender(senderEvents::add).send(file, "127.0.0.1", receiver.getLocalPort());
            } catch (TransferException e) {
                failure.set(e);
            }
        });
        assertTrue(requested.await(5, TimeUnit.SECONDS));

        sender.interrupt();
        sender.join(5000);

        assertFalse(sender.isAlive(), "the interrupted sender must stop");
        assertNotNull(failure.get());
        assertEquals(State.FAILED, senderEvents.get(senderEvents.size() - 1).state());
    }

    // ---------- helpers ----------

    private Path receivedDir() {
        return tempDir.resolve("received");
    }

    private static void writeFileRequest(DataOutputStream out, String name, long size) throws IOException {
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeByte(ProtocolConstants.KIND_FILE);
        out.writeLong(0);
        out.writeLong(1);
        out.writeUTF("Test sender");
        out.writeUTF(name);
        out.writeLong(size);
        out.flush();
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
package com.fileshare.transfer;

import com.fileshare.util.Sha256;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FileTransferTest {

    @TempDir
    Path tempDir;

    @Test
    void transfersLargeFileWithIdenticalContent() throws Exception {
        byte[] content = randomBytes(2_500_000);
        Path source = writeSource("source.bin", content);

        Path received = transfer(source);

        assertArrayEquals(content, Files.readAllBytes(received));
    }

    @Test
    void transfersEmptyFile() throws Exception {
        Path source = writeSource("empty.txt", new byte[0]);

        Path received = transfer(source);

        assertEquals(0, Files.size(received));
    }

    @Test
    void doesNotOverwriteExistingFiles() throws Exception {
        Path source = writeSource("source.bin", randomBytes(1000));

        Path first = transfer(source);
        Path second = transfer(source);

        assertEquals("source.bin", first.getFileName().toString());
        assertEquals("source (1).bin", second.getFileName().toString());
    }

    @Test
    void stripsDirectoryComponentsFromFileName() throws Exception {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);

        try (FileReceiver receiver = new FileReceiver(0, outputDir())) {
            CompletableFuture<Path> result = receiveInBackground(receiver);

            int status = sendRaw(receiver.getLocalPort(), "../../evil.txt", content, sha256(content));
            Path saved = result.get(10, TimeUnit.SECONDS);

            assertEquals(TransferStatus.SUCCESS.code(), status);
            assertEquals(outputDir(), saved.getParent());
            assertEquals("evil.txt", saved.getFileName().toString());
            assertFalse(Files.exists(tempDir.resolve("evil.txt")));
        }
    }

    @Test
    void rejectsFileWithWrongChecksumAndLeavesNoFileBehind() throws Exception {
        byte[] content = "some content".getBytes(StandardCharsets.UTF_8);
        byte[] wrongChecksum = new byte[Sha256.LENGTH];

        try (FileReceiver receiver = new FileReceiver(0, outputDir())) {
            CompletableFuture<Path> result = receiveInBackground(receiver);

            int status = sendRaw(receiver.getLocalPort(), "bad.txt", content, wrongChecksum);

            assertEquals(TransferStatus.CHECKSUM_MISMATCH.code(), status);
            ExecutionException error = assertThrows(ExecutionException.class,
                    () -> result.get(10, TimeUnit.SECONDS));
            assertInstanceOf(TransferException.class, error.getCause());
            try (Stream<Path> files = Files.list(outputDir())) {
                assertEquals(0, files.count());
            }
        }
    }

    @Test
    void sendingMissingFileFails() {
        Path missing = tempDir.resolve("does-not-exist.txt");
        assertThrows(TransferException.class,
                () -> new FileSender().send(missing, "localhost", 50505));
    }

    @Test
    void sendingWithoutReceiverFails() throws Exception {
        Path source = writeSource("a.txt", randomBytes(10));
        int unusedPort = findUnusedPort();
        assertThrows(TransferException.class,
                () -> new FileSender().send(source, "localhost", unusedPort));
    }

    // ---------- helpers ----------

    private Path outputDir() {
        return tempDir.resolve("received");
    }

    private Path writeSource(String name, byte[] content) throws IOException {
        Path file = tempDir.resolve(name);
        Files.write(file, content);
        return file;
    }

    /** Runs a full sender → receiver transfer on localhost and returns the saved file. */
    private Path transfer(Path source) throws Exception {
        try (FileReceiver receiver = new FileReceiver(0, outputDir())) {
            CompletableFuture<Path> result = receiveInBackground(receiver);
            new FileSender().send(source, "localhost", receiver.getLocalPort());
            return result.get(10, TimeUnit.SECONDS);
        }
    }

    private CompletableFuture<Path> receiveInBackground(FileReceiver receiver) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return receiver.receiveOneFile();
            } catch (TransferException e) {
                throw new CompletionException(e);
            }
        });
    }

    /** Speaks protocol v2 by hand. Returns the final status byte. */
    private int sendRaw(int port, String fileName, byte[] content, byte[] checksum) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out.writeInt(ProtocolConstants.MAGIC);
            out.writeByte(ProtocolConstants.VERSION);
            out.writeByte(ProtocolConstants.KIND_FILE);
            out.writeLong(0);            // claimed sender ID (high bits)
            out.writeLong(1);              // claimed sender ID (low bits)
            out.writeUTF("Test sender");
            out.writeUTF(fileName);
            out.writeLong(content.length);
            out.flush();
            assertEquals(TransferStatus.ACCEPTED.code(), in.readUnsignedByte());
            out.write(content);
            out.write(checksum);
            out.flush();
            return in.readUnsignedByte();
        }
    }

    private static byte[] sha256(byte[] data) {
        return Sha256.newDigest().digest(data);
    }

    private static byte[] randomBytes(int length) {
        byte[] data = new byte[length];
        new Random(42).nextBytes(data);
        return data;
    }

    private static int findUnusedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
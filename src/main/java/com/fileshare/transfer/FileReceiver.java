package com.fileshare.transfer;

import com.fileshare.util.Sha256;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Optional;

/**
 * Listens on a TCP port and receives one file at a time.
 * Implements AutoCloseable so it can be used in try-with-resources.
 */
public final class FileReceiver implements AutoCloseable {

    private final ServerSocket serverSocket;
    private final Path outputDirectory;

    /**
     * @param port            port to listen on (0 = let the OS choose a free port)
     * @param outputDirectory where received files are saved (created if missing)
     */
    public FileReceiver(int port, Path outputDirectory) throws TransferException {
        try {
            Files.createDirectories(outputDirectory);
            this.serverSocket = new ServerSocket(
                    port, 50, java.net.InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            throw new TransferException("Could not start the receiver on port " + port
                    + ": " + e.getMessage(), e);
        }
        this.outputDirectory = outputDirectory;
    }

    /** The port actually in use (useful when 0 was requested). */
    public int getLocalPort() {
        return serverSocket.getLocalPort();
    }

    /**
     * Waits for one sender, receives one file and returns where it was saved.
     * This call blocks until a sender connects.
     */
    public Path receiveOneFile() throws TransferException {
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
            return receive(socket);
        } catch (SocketTimeoutException e) {
            throw new TransferException("Timed out while waiting for data from the sender.", e);
        } catch (IOException e) {
            throw new TransferException("Transfer failed: " + e.getMessage(), e);
        }
    }

    private Path receive(Socket socket) throws IOException, TransferException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

        // 1. Read and validate the header.
        if (in.readInt() != ProtocolConstants.MAGIC) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Unknown protocol: not a FileShare sender.");
        }
        int version = in.readUnsignedByte();
        if (version != ProtocolConstants.VERSION) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Unsupported protocol version: " + version);
        }
        String fileName = sanitizeFileName(in.readUTF()).orElseThrow(
                () -> reject(out, TransferStatus.INVALID_REQUEST, "The sender used an invalid file name."));
        long size = in.readLong();
        if (size < 0) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Invalid file size.");
        }

        // 2. Receive into a temporary file so a failed transfer never leaves a partial file behind.
        Path tempFile = Files.createTempFile(outputDirectory, "incoming-", ".part");
        try {
            byte[] actualChecksum = copyToFile(in, tempFile, size);

            byte[] expectedChecksum = new byte[Sha256.LENGTH];
            in.readFully(expectedChecksum);

            // 3. Verify integrity.
            if (!MessageDigest.isEqual(expectedChecksum, actualChecksum)) {
                throw reject(out, TransferStatus.CHECKSUM_MISMATCH,
                        "Integrity check failed: the received file is corrupted.");
            }

            // 4. Give the file its final name.
            Path target = uniqueTarget(fileName);
            Files.move(tempFile, target);
            sendStatus(out, TransferStatus.SUCCESS);
            return target;

        } catch (IOException e) {
            sendStatus(out, TransferStatus.RECEIVER_ERROR);
            throw e;
        } finally {
            // No-op after a successful move; cleans up after any failure.
            Files.deleteIfExists(tempFile);
        }
    }

    /** Copies exactly {@code size} bytes into {@code target} and returns their SHA-256 hash. */
    private byte[] copyToFile(InputStream in, Path target, long size) throws IOException, TransferException {
        MessageDigest digest = Sha256.newDigest();
        byte[] buffer = new byte[ProtocolConstants.BUFFER_SIZE];
        long remaining = size;

        try (OutputStream fileOut = Files.newOutputStream(target)) {
            while (remaining > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read == -1) {
                    throw new TransferException("The connection closed before the whole file arrived.");
                }
                fileOut.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                remaining -= read;
            }
        }
        return digest.digest();
    }

    /**
     * Never trust a file name from the network. Keep only the last path segment,
     * so "../../x.txt" becomes "x.txt". Returns empty if nothing usable remains.
     */
    private Optional<String> sanitizeFileName(String rawName) {
        String name = rawName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();

        if (name.isEmpty() || name.equals(".") || name.equals("..")
                || name.length() > ProtocolConstants.MAX_FILE_NAME_LENGTH) {
            return Optional.empty();
        }
        try {
            outputDirectory.resolve(name); // throws if the OS considers the name illegal
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
        return Optional.of(name);
    }

    /** Returns outputDirectory/name, or "name (1).ext", "name (2).ext"... if it already exists. */
    private Path uniqueTarget(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";

        Path candidate = outputDirectory.resolve(name);
        int counter = 1;
        while (Files.exists(candidate)) {
            candidate = outputDirectory.resolve(base + " (" + counter + ")" + extension);
            counter++;
        }
        return candidate;
    }

    /** Notifies the sender (best effort) and builds the exception to throw. */
    private TransferException reject(DataOutputStream out, TransferStatus status, String message) {
        sendStatus(out, status);
        return new TransferException(message);
    }

    private void sendStatus(DataOutputStream out, TransferStatus status) {
        try {
            out.writeByte(status.code());
            out.flush();
        } catch (IOException ignored) {
            // The connection may already be gone; nothing more we can do.
        }
    }

    @Override
    public void close() throws TransferException {
        try {
            serverSocket.close();
        } catch (IOException e) {
            throw new TransferException("Could not close the receiver: " + e.getMessage(), e);
        }
    }
}
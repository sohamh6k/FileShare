package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.util.Sha256;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Sends files to a receiver over TCP, one connection per file. */
public final class FileSender {

    /** Outcome of one file in {@link #sendAll}: exactly one of sha256 / error is non-null. */
    public record Result(Path file, String sha256, String error) {
        public boolean succeeded() {
            return error == null;
        }
    }

    private final TransferListener listener;
    private final SenderInfo sender;

    public FileSender() {
        this(TransferListener.NONE, SenderInfo.anonymous());
    }

    public FileSender(TransferListener listener) {
        this(listener, SenderInfo.anonymous());
    }

    /** @param sender what the receiver is told about us (it cannot verify it yet) */
    public FileSender(TransferListener listener, SenderInfo sender) {
        this.listener = Objects.requireNonNull(listener, "listener");
        this.sender = Objects.requireNonNull(sender, "sender");
    }

    /**
     * Sends several files one after another. A failure never stops the remaining files;
     * check each {@link Result}.
     */
    public List<Result> sendAll(List<Path> files, String host, int port) {
        List<Result> results = new ArrayList<>();
        for (Path file : files) {
            try {
                results.add(new Result(file, send(file, host, port), null));
            } catch (TransferException e) {
                results.add(new Result(file, null, e.getMessage()));
            }
        }
        return results;
    }

    /**
     * Sends one file to the receiver at {@code host:port}. Blocks until the receiver
     * has decided (possibly waiting for a human) and, if accepted, until the file is verified.
     *
     * @return the SHA-256 hash (hex) of the file that was sent
     */
    public String send(Path file, String host, int port) throws TransferException {
        ProgressTracker tracker = new ProgressTracker(
                Direction.SEND, String.valueOf(file.getFileName()), sizeOrZero(file), listener);
        tracker.start();
        try {
            String checksum = transmit(file, host, port, tracker);
            tracker.complete(file);
            return checksum;
        } catch (TransferException | RuntimeException e) {
            tracker.fail(e);
            throw e;
        }
    }

    private String transmit(Path file, String host, int port, ProgressTracker tracker)
            throws TransferException {
        validate(file);

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), ProtocolConstants.CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(ProtocolConstants.RESPONSE_WAIT_MS); // the receiver's user may take a while

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            long size = Files.size(file);

            // 1. Ask. Only this small request is sent before the receiver has agreed.
            writeRequest(file.getFileName().toString(), size, out);
            // 2. Wait for the decision.
            expect(TransferStatus.ACCEPTED, in);

            // 3. Send the data.
            tracker.beginTransfer();
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
            byte[] checksum = writeData(file, size, out, tracker);

            // 4. Wait for the verdict.
            expect(TransferStatus.SUCCESS, in);
            return Sha256.toHex(checksum);

        } catch (ConnectException e) {
            throw new TransferException(
                    "Could not connect to " + host + ":" + port + ". Is the receiver running?", e);
        } catch (UnknownHostException e) {
            throw new TransferException("Unknown host: " + host, e);
        } catch (SocketTimeoutException e) {
            throw new TransferException("The connection timed out.", e);
        } catch (IOException e) {
            throw new TransferException("Transfer failed: " + e.getMessage(), e);
        }
    }

    private static long sizeOrZero(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.size(file) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    private void validate(Path file) throws TransferException {
        if (!Files.isRegularFile(file)) {
            throw new TransferException("Not a file: " + file);
        }
        if (!Files.isReadable(file)) {
            throw new TransferException("Cannot read file: " + file);
        }
        if (file.getFileName().toString().length() > ProtocolConstants.MAX_FILE_NAME_LENGTH) {
            throw new TransferException("File name is too long.");
        }
    }

    private void writeRequest(String fileName, long size, DataOutputStream out) throws IOException {
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeLong(sender.id().getMostSignificantBits());
        out.writeLong(sender.id().getLeastSignificantBits());
        out.writeUTF(sender.displayName());
        out.writeUTF(fileName);
        out.writeLong(size);
        out.flush();
    }

    /** Streams the file content followed by its SHA-256. Returns the checksum. */
    private byte[] writeData(Path file, long size, DataOutputStream out, ProgressTracker tracker)
            throws IOException, TransferException {
        MessageDigest digest = Sha256.newDigest();
        byte[] buffer = new byte[ProtocolConstants.BUFFER_SIZE];
        long remaining = size;

        try (InputStream fileIn = Files.newInputStream(file)) {
            while (remaining > 0) {
                int read = fileIn.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read == -1) {
                    throw new TransferException("The file changed while it was being sent.");
                }
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                remaining -= read;
                tracker.add(read);
            }
        }

        byte[] checksum = digest.digest();
        out.write(checksum);
        out.flush();
        return checksum;
    }

    private void expect(TransferStatus expected, DataInputStream in) throws IOException, TransferException {
        int code = in.readUnsignedByte();
        TransferStatus status;
        try {
            status = TransferStatus.fromCode(code);
        } catch (IllegalArgumentException e) {
            throw new TransferException("Receiver sent an unknown reply (" + code + ").", e);
        }
        if (status != expected) {
            throw new TransferException(status.describe());
        }
    }
}
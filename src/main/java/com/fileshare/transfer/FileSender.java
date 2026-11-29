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
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Sends files and folders to a receiver over TCP, one connection per file or folder. */
public final class FileSender {

    /**
     * Outcome of one item in {@link #sendAll}. For a file, sha256 is set; for a folder, note
     * summarizes it (file count, skipped links). When the transfer failed, error is set.
     */
    public record Result(Path file, String sha256, String error, String note) {
        public boolean succeeded() {
            return error == null;
        }
    }

    /** Summary of a folder that was sent. */
    public record FolderSendResult(int fileCount, long totalBytes, int skippedLinks) {
    }

    /** One part of a conversation: writes bytes to the receiver. */
    @FunctionalInterface
    private interface Step {
        void run(DataOutputStream out) throws IOException, TransferException;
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
     * Sends files and folders one after another. A failure never stops the remaining items;
     * check each {@link Result}.
     */
    public List<Result> sendAll(List<Path> paths, String host, int port) {
        List<Result> results = new ArrayList<>();
        for (Path path : paths) {
            try {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    FolderSendResult sent = sendFolder(path, host, port);
                    String note = sent.fileCount() + " file(s)"
                            + (sent.skippedLinks() > 0 ? ", " + sent.skippedLinks() + " link(s) skipped" : "");
                    results.add(new Result(path, null, null, note));
                } else {
                    results.add(new Result(path, send(path, host, port), null, null));
                }
            } catch (TransferException e) {
                results.add(new Result(path, null, e.getMessage(), null));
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
            validateFile(file);
            long size = sizeOf(file);
            String fileName = file.getFileName().toString();
            AtomicReference<String> checksum = new AtomicReference<>();

            converse(host, port, tracker,
                    out -> {
                        writeRequestPrefix(out, ProtocolConstants.KIND_FILE);
                        out.writeUTF(fileName);
                        out.writeLong(size);
                    },
                    out -> {
                        byte[] hash = streamFile(file, size, out, tracker);
                        out.write(hash);
                        checksum.set(Sha256.toHex(hash));
                    });

            tracker.complete(file);
            return checksum.get();
        } catch (TransferException | RuntimeException e) {
            tracker.fail(e);
            throw e;
        }
    }

    /**
     * Sends a whole folder (including empty sub-folders) as ONE request. Symbolic links and
     * junctions are skipped, never followed.
     */
    public FolderSendResult sendFolder(Path folder, String host, int port) throws TransferException {
        String name = String.valueOf(folder.toAbsolutePath().normalize().getFileName());

        FolderScanner.Scan scan;
        try {
            scan = FolderScanner.scan(folder);
        } catch (TransferException e) {
            ProgressTracker failed = new ProgressTracker(Direction.SEND, name, 0, listener);
            failed.start();
            failed.fail(e); // the UI still gets a (failed) entry
            throw e;
        }

        FolderManifest manifest = scan.manifest();
        ProgressTracker tracker = new ProgressTracker(Direction.SEND, name, manifest.totalBytes(), listener);
        tracker.start();
        try {
            converse(host, port, tracker,
                    out -> {
                        writeRequestPrefix(out, ProtocolConstants.KIND_FOLDER);
                        manifest.write(out);
                    },
                    out -> streamFolder(scan, out, tracker));

            tracker.complete(folder);
            return new FolderSendResult(manifest.fileCount(), manifest.totalBytes(), scan.skippedLinks());
        } catch (TransferException | RuntimeException e) {
            tracker.fail(e);
            throw e;
        }
    }

    // ---------- the conversation ----------

    /** request → wait for ACCEPTED → data → wait for SUCCESS. */
    private void converse(String host, int port, ProgressTracker tracker, Step request, Step data)
            throws TransferException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), ProtocolConstants.CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(ProtocolConstants.RESPONSE_WAIT_MS); // the receiver's user may take a while

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            request.run(out);
            out.flush();
            expect(TransferStatus.ACCEPTED, in);

            tracker.beginTransfer();
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
            data.run(out);
            out.flush();
            expect(TransferStatus.SUCCESS, in);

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

    private void writeRequestPrefix(DataOutputStream out, int kind) throws IOException {
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeByte(kind);
        out.writeLong(sender.id().getMostSignificantBits());
        out.writeLong(sender.id().getLeastSignificantBits());
        out.writeUTF(sender.displayName());
    }

    private void streamFolder(FolderScanner.Scan scan, DataOutputStream out, ProgressTracker tracker)
            throws IOException, TransferException {
        int fileIndex = 0;
        for (FolderManifest.Entry entry : scan.manifest().entries()) {
            if (entry.directory()) {
                continue;
            }
            Path file = scan.files().get(fileIndex++);
            byte[] hash = streamFile(file, entry.size(), out, tracker);
            out.write(hash); // every file is verified on its own
        }
    }

    /** Streams exactly {@code size} bytes of the file and returns their SHA-256 (not yet written). */
    private byte[] streamFile(Path file, long size, DataOutputStream out, ProgressTracker tracker)
            throws IOException, TransferException {
        MessageDigest digest = Sha256.newDigest();
        byte[] buffer = new byte[ProtocolConstants.BUFFER_SIZE];
        long remaining = size;

        try (InputStream fileIn = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            while (remaining > 0) {
                int read = fileIn.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read == -1) {
                    throw new TransferException("The file changed while it was being sent: " + file.getFileName());
                }
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                remaining -= read;
                tracker.add(read);
            }
        }
        return digest.digest();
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

    // ---------- validation ----------

    private static long sizeOrZero(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.size(file) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    private static long sizeOf(Path file) throws TransferException {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new TransferException("Cannot read file: " + file, e);
        }
    }

    private void validateFile(Path file) throws TransferException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new TransferException("Not a file: " + file);
        }
        if (!Files.isReadable(file)) {
            throw new TransferException("Cannot read file: " + file);
        }
        String name = file.getFileName().toString();
        if (!PathRules.isSafeName(name)) {
            throw new TransferException("The file name is not allowed for transfers: " + name);
        }
    }
}
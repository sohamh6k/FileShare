package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.util.Sha256;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Receives files over TCP.
 * <ul>
 *   <li>{@link #start()}: keeps running and handles many transfers at the same time;</li>
 *   <li>{@link #receiveOneFile()}: accepts exactly one transfer on the calling thread.</li>
 * </ul>
 * Use one mode or the other, not both.
 */
public final class FileReceiver implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(FileReceiver.class.getName());

    /** TEMPORARY SECURITY RESTRICTION: accept connections from this computer only, until encryption and authentication exist. */
    private static final InetAddress BIND_ADDRESS = InetAddress.ofLiteral("127.0.0.1");
    private static final int MAX_CONCURRENT_TRANSFERS = 8;

    private final ServerSocket serverSocket;
    private final Path outputDirectory;
    private final TransferListener listener;
    private final Semaphore freeSlots = new Semaphore(MAX_CONCURRENT_TRANSFERS);
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private ExecutorService handlers;

    public FileReceiver(int port, Path outputDirectory) throws TransferException {
        this(port, outputDirectory, TransferListener.NONE);
    }

    /**
     * @param port            port to listen on (0 = let the OS choose a free port)
     * @param outputDirectory where received files are saved (created if missing)
     * @param listener        receives progress updates for every incoming transfer
     */
    public FileReceiver(int port, Path outputDirectory, TransferListener listener) throws TransferException {
        this.outputDirectory = outputDirectory;
        this.listener = Objects.requireNonNull(listener, "listener");
        try {
            Files.createDirectories(outputDirectory);
            this.serverSocket = new ServerSocket(port, 50, BIND_ADDRESS);
        } catch (IOException e) {
            throw new TransferException("Could not start the receiver on port " + port
                    + ": " + e.getMessage(), e);
        }
    }

    /** The port actually in use (useful when 0 was requested). */
    public int getLocalPort() {
        return serverSocket.getLocalPort();
    }

    // ---------- persistent mode ----------

    /** Starts accepting transfers in the background and returns immediately. */
    public void start() {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("The receiver is already started.");
        }
        handlers = Executors.newVirtualThreadPerTaskExecutor();
        Thread.ofPlatform().name("fileshare-receiver-accept").daemon().start(this::acceptLoop);
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (IOException e) {
                if (!serverSocket.isClosed()) {
                    LOGGER.log(System.Logger.Level.WARNING, "The receiver stopped accepting: " + e.getMessage());
                }
                return;
            }

            if (!freeSlots.tryAcquire()) {
                rejectAsBusy(socket);
                continue;
            }
            activeSockets.add(socket);

            if (serverSocket.isClosed()) {
                activeSockets.remove(socket);
                freeSlots.release();
                closeQuietly(socket);
                return;
            }
            try {
                handlers.execute(() -> handleInBackground(socket));
            } catch (RejectedExecutionException e) { // shutting down
                activeSockets.remove(socket);
                freeSlots.release();
                closeQuietly(socket);
                return;
            }
        }
    }

    private void handleInBackground(Socket socket) {
        try {
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
            receive(socket);
        } catch (TransferException | IOException e) {
            // Failures after the header were already reported to the listener.
            LOGGER.log(System.Logger.Level.DEBUG, "Incoming transfer failed: " + e.getMessage());
        } finally {
            activeSockets.remove(socket);
            closeQuietly(socket);
            freeSlots.release();
        }
    }

    private void rejectAsBusy(Socket socket) {
        try (socket) {
            socket.setSoTimeout(1000);
            OutputStream out = socket.getOutputStream();
            out.write(TransferStatus.BUSY.code());
            out.flush();
        } catch (IOException ignored) {
            // best effort
        }
    }

    // ---------- one-shot mode ----------

    /** Waits for one sender, receives one file on this thread and returns where it was saved. */
    public Path receiveOneFile() throws TransferException {
        if (started.get()) {
            throw new IllegalStateException("The receiver is running in persistent mode.");
        }
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
            return receive(socket);
        } catch (SocketTimeoutException e) {
            throw new TransferException("Timed out while waiting for data from the sender.", e);
        } catch (IOException e) {
            throw new TransferException("Transfer failed: " + e.getMessage(), e);
        }
    }

    // ---------- protocol ----------

    private Path receive(Socket socket) throws IOException, TransferException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

        // 1. Read and validate the header (failures here are not reported as transfers).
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

        // 2. From here on, the transfer is visible to the listener.
        ProgressTracker tracker = new ProgressTracker(Direction.RECEIVE, fileName, size, listener);
        tracker.start();

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(outputDirectory, "incoming-", ".part");
            byte[] actualChecksum = copyToFile(in, tempFile, size, tracker);

            byte[] expectedChecksum = new byte[Sha256.LENGTH];
            in.readFully(expectedChecksum);

            if (!MessageDigest.isEqual(expectedChecksum, actualChecksum)) {
                throw reject(out, TransferStatus.CHECKSUM_MISMATCH,
                        "Integrity check failed: the received file is corrupted.");
            }

            Path target;
            synchronized (this) {
                target = uniqueTarget(fileName);
                Files.move(tempFile, target);
            }
            sendStatus(out, TransferStatus.SUCCESS);
            tracker.complete(target);
            return target;

        } catch (IOException e) {
            deleteQuietly(tempFile); // clean up BEFORE announcing the failure
            sendStatus(out, TransferStatus.RECEIVER_ERROR);
            tracker.fail(e);
            throw e;
        } catch (TransferException | RuntimeException e) {
            deleteQuietly(tempFile);
            tracker.fail(e);
            throw e;
        }
    }

    /** Copies exactly {@code size} bytes into {@code target} and returns their SHA-256 hash. */
    private byte[] copyToFile(InputStream in, Path target, long size, ProgressTracker tracker)
            throws IOException, TransferException {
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
                tracker.add(read);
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

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not delete temporary file " + file + ": " + e.getMessage());
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    /** Stops listening, aborts transfers in progress (their partial files are deleted) and waits briefly. */
    @Override
    public void close() throws TransferException {
        IOException failure = null;
        try {
            serverSocket.close();
        } catch (IOException e) {
            failure = e;
        }
        activeSockets.forEach(FileReceiver::closeQuietly);
        if (handlers != null) {
            handlers.shutdown();
            try {
                handlers.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (failure != null) {
            throw new TransferException("Could not close the receiver: " + failure.getMessage(), failure);
        }
    }
}
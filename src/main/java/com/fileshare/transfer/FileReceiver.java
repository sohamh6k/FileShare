package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.util.Formatters;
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
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Receives files over TCP, but only after a {@link TransferRequestHandler} accepts them.
 * <ul>
 *   <li>{@link #start()}: keeps running and handles many transfers at the same time;</li>
 *   <li>{@link #receiveOneFile()}: handles exactly one transfer on the calling thread.</li>
 * </ul>
 * Use one mode or the other, not both.
 */
public final class FileReceiver implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(FileReceiver.class.getName());

    /** TEMPORARY SECURITY RESTRICTION: accept connections from this computer only, until encryption and authentication exist. */
    private static final InetAddress BIND_ADDRESS = InetAddress.ofLiteral("127.0.0.1");

    /** Names Windows treats as devices, with or without an extension. Rejected on every OS for portability. */
    private static final Pattern RESERVED_NAMES =
            Pattern.compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");

    private record Request(SenderInfo sender, String fileName, long size) {
    }

    private final ServerSocket serverSocket;
    private final Path outputDirectory;
    private final ReceiverConfig config;
    private final TransferRequestHandler requestHandler;
    private final TransferListener listener;
    private final Semaphore freeSlots;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final Object saveLock = new Object();  // makes "choose a free name + move the file" atomic
    private final Object spaceLock = new Object();
    private long reservedBytes;                    // guarded by spaceLock
    private final AtomicBoolean started = new AtomicBoolean(false);
    private ExecutorService handlers;

    /** Convenience for tests and trusted one-shot use: accepts EVERY request. */
    public FileReceiver(int port, Path outputDirectory) throws TransferException {
        this(port, outputDirectory, TransferListener.NONE);
    }

    /** Convenience for tests and trusted one-shot use: accepts EVERY request. */
    public FileReceiver(int port, Path outputDirectory, TransferListener listener) throws TransferException {
        this(port, outputDirectory, ReceiverConfig.defaults(), TransferRequestHandler.ACCEPT_ALL, listener);
    }

    /**
     * @param port            port to listen on (0 = let the OS choose a free port)
     * @param outputDirectory where received files are saved (created if missing)
     * @param config          timeout, size limit, free-space reserve, concurrency limit
     * @param requestHandler  decides about every incoming request
     * @param listener        receives progress updates for accepted transfers
     */
    public FileReceiver(int port, Path outputDirectory, ReceiverConfig config,
                        TransferRequestHandler requestHandler, TransferListener listener)
            throws TransferException {
        this.outputDirectory = outputDirectory;
        this.config = Objects.requireNonNull(config, "config");
        this.requestHandler = Objects.requireNonNull(requestHandler, "requestHandler");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.freeSlots = new Semaphore(config.maxConcurrentTransfers());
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

            activeSockets.add(socket);
            if (serverSocket.isClosed()) { // close() may have run between accept() and add()
                activeSockets.remove(socket);
                closeQuietly(socket);
                return;
            }
            try {
                handlers.execute(() -> handleInBackground(socket));
            } catch (RejectedExecutionException e) { // shutting down
                activeSockets.remove(socket);
                closeQuietly(socket);
                return;
            }
        }
    }

    private void handleInBackground(Socket socket) {
        try {
            receive(socket);
        } catch (TransferException | IOException e) {
            // Failures after acceptance were already reported to the listener.
            LOGGER.log(System.Logger.Level.DEBUG, "Incoming transfer ended: " + e.getMessage());
        } finally {
            activeSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    // ---------- one-shot mode ----------

    /** Waits for one sender, handles one request on this thread and returns where the file was saved. */
    public Path receiveOneFile() throws TransferException {
        if (started.get()) {
            throw new IllegalStateException("The receiver is running in persistent mode.");
        }
        try (Socket socket = serverSocket.accept()) {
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

        socket.setSoTimeout(ProtocolConstants.REQUEST_READ_TIMEOUT_MS);
        Request request = readRequest(in, out);

        // Checks that need no human come first.
        if (request.size() > config.maxFileSizeBytes()) {
            throw reject(out, TransferStatus.FILE_TOO_LARGE, "The file is larger than the allowed maximum ("
                    + Formatters.bytes(config.maxFileSizeBytes()) + ").");
        }
        if (!freeSlots.tryAcquire()) {
            throw reject(out, TransferStatus.BUSY, "Too many transfers in progress.");
        }
        try {
            if (!reserveSpace(request.size())) {
                throw reject(out, TransferStatus.INSUFFICIENT_SPACE, "Not enough free disk space for "
                        + Formatters.bytes(request.size()) + ".");
            }
            try {
                awaitDecision(socket, request, out); // throws unless accepted
                sendStatus(out, TransferStatus.ACCEPTED);
                socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);
                return receiveData(request, in, out);
            } finally {
                releaseSpace(request.size());
            }
        } finally {
            freeSlots.release();
        }
    }

    private Request readRequest(DataInputStream in, DataOutputStream out) throws IOException, TransferException {
        if (in.readInt() != ProtocolConstants.MAGIC) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Unknown protocol: not a FileShare sender.");
        }
        int version = in.readUnsignedByte();
        if (version != ProtocolConstants.VERSION) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Unsupported protocol version: " + version);
        }

        // Read the WHOLE request before judging it. Unread bytes would make closing the socket
        // reset the connection, which could destroy our reply before the sender reads it.
        long idHigh = in.readLong();
        long idLow = in.readLong();
        String rawSenderName = in.readUTF();
        String rawFileName = in.readUTF();
        long size = in.readLong();

        SenderInfo sender;
        try {
            sender = new SenderInfo(new UUID(idHigh, idLow), rawSenderName);
        } catch (IllegalArgumentException e) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Invalid sender information.");
        }
        String fileName = sanitizeFileName(rawFileName).orElseThrow(
                () -> reject(out, TransferStatus.INVALID_REQUEST, "The sender used an invalid file name."));
        if (size < 0) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Invalid file size.");
        }
        return new Request(sender, fileName, size);
    }

    /** Asks the handler and waits (up to the configured timeout). Returns normally only if accepted. */
    private void awaitDecision(Socket socket, Request request, DataOutputStream out) throws TransferException {
        IncomingTransferRequest incoming = new IncomingTransferRequest(
                UUID.randomUUID(), request.sender().displayName(), request.sender().id(),
                socket.getInetAddress(), request.fileName(), request.size(),
                Instant.now().plus(config.requestTimeout()));

        CompletableFuture<Boolean> decision;
        try {
            decision = Objects.requireNonNull(requestHandler.handle(incoming), "the handler returned null");
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "The transfer request handler failed", e);
            throw reject(out, TransferStatus.RECEIVER_ERROR, "The request handler failed.");
        }

        try {
            if (Boolean.TRUE.equals(decision.get(config.requestTimeout().toMillis(), TimeUnit.MILLISECONDS))) {
                return;
            }
            throw reject(out, TransferStatus.DECLINED, "The transfer was declined.");
        } catch (TimeoutException e) {
            decision.cancel(true); // lets a UI close its dialog
            throw reject(out, TransferStatus.TIMED_OUT, "No decision was made in time.");
        } catch (CancellationException e) {
            throw reject(out, TransferStatus.DECLINED, "The request was cancelled.");
        } catch (ExecutionException e) {
            throw reject(out, TransferStatus.RECEIVER_ERROR, "The request handler failed.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            decision.cancel(true);
            throw reject(out, TransferStatus.RECEIVER_ERROR, "The receiver is shutting down.");
        }
    }

    private Path receiveData(Request request, DataInputStream in, DataOutputStream out)
            throws IOException, TransferException {
        ProgressTracker tracker = new ProgressTracker(Direction.RECEIVE, request.fileName(), request.size(), listener);
        tracker.start();

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(outputDirectory, "incoming-", ".part");
            byte[] actualChecksum = copyToFile(in, tempFile, request.size(), tracker);

            byte[] expectedChecksum = new byte[Sha256.LENGTH];
            in.readFully(expectedChecksum);

            if (!MessageDigest.isEqual(expectedChecksum, actualChecksum)) {
                throw reject(out, TransferStatus.CHECKSUM_MISMATCH,
                        "Integrity check failed: the received file is corrupted.");
            }

            Path target = moveToFinalLocation(tempFile, request.fileName());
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

    // ---------- disk space ----------

    /** Reserves {@code size} bytes if the disk can hold them plus the configured free-space reserve. */
    private boolean reserveSpace(long size) {
        synchronized (spaceLock) {
            try {
                long usable = Files.getFileStore(outputDirectory).getUsableSpace();

                if (reservedBytes > usable
                        || size > usable - reservedBytes
                        || config.minFreeSpaceBytes() > usable - reservedBytes - size) {
                    return false;
                }
            } catch (IOException e) {
                LOGGER.log(System.Logger.Level.WARNING,
                        "Could not check free disk space: " + e.getMessage());
                return false;
            }

            reservedBytes += size;
            return true;
        }
    }

    private void releaseSpace(long size) {
        synchronized (spaceLock) {
            reservedBytes -= size;
        }
    }

    // ---------- file names ----------

    /**
     * Never trust a file name from the network. Keeps only the last path segment, so
     * "../../x.txt" becomes "x.txt", and rejects names that are unsafe on common systems.
     */
    private Optional<String> sanitizeFileName(String rawName) {
        String name = rawName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();

        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.endsWith(".")
                || name.length() > ProtocolConstants.MAX_FILE_NAME_LENGTH
                || RESERVED_NAMES.matcher(name).matches()
                || name.codePoints().anyMatch(
                cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT)) {
            return Optional.empty();
        }
        try {
            outputDirectory.resolve(name); // throws if the OS considers the name illegal
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
        return Optional.of(name);
    }

    /** Picks a name that does not exist yet and moves the file there, as one atomic step. */
    private Path moveToFinalLocation(Path tempFile, String fileName) throws IOException {
        synchronized (saveLock) {
            Path target = uniqueTarget(fileName);
            Files.move(tempFile, target); // no REPLACE_EXISTING: never overwrites
            return target;
        }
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

    // ---------- helpers ----------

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

    /** Stops listening, aborts pending requests and running transfers (partial files are deleted). */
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
            handlers.shutdownNow(); // interrupts handlers that are waiting for a decision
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
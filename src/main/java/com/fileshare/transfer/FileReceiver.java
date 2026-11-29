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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
import java.util.Map;

/**
 * Receives files and folders over TCP, but only after a {@link TransferRequestHandler} accepts them.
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

    /** @param manifest null for a single file */
    private record Request(SenderInfo sender, String name, long size, int fileCount, FolderManifest manifest) {
        boolean folder() {
            return manifest != null;
        }
    }

    private final ServerSocket serverSocket;
    private final Path outputDirectory;
    private final ReceiverConfig config;
    private final TransferRequestHandler requestHandler;
    private final TransferListener listener;
    private final Semaphore freeSlots;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Socket> transfersById = new ConcurrentHashMap<>();
    private final Object saveLock = new Object();  // makes "choose a free name + move" atomic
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
     * @param outputDirectory where received files and folders are saved (created if missing)
     * @param config          timeout, size and file-count limits, free-space reserve, concurrency limit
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

    /** Waits for one sender, handles one request on this thread and returns where it was saved. */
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
    public boolean cancelTransfer(UUID transferId) {
        Socket socket = transfersById.get(transferId);
        if (socket == null) {
            return false;
        }
        closeQuietly(socket);
        return true;
    }
    // ---------- protocol ----------

    private Path receive(Socket socket) throws IOException, TransferException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

        socket.setSoTimeout(ProtocolConstants.REQUEST_READ_TIMEOUT_MS);
        Request request = readRequest(in, out);

        // Checks that need no human come first.
        if (request.size() > config.maxFileSizeBytes()) {
            throw reject(out, TransferStatus.FILE_TOO_LARGE, "The transfer is larger than the allowed maximum ("
                    + Formatters.bytes(config.maxFileSizeBytes()) + ").");
        }
        if (request.fileCount() > config.maxFileCount()) {
            throw reject(out, TransferStatus.TOO_MANY_FILES,
                    "The folder has more files than allowed (" + config.maxFileCount() + ").");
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
                UUID transferId = awaitDecision(socket, request, out);
                sendStatus(out, TransferStatus.ACCEPTED);
                socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);

                transfersById.put(transferId, socket);
                try {
                    return request.folder() ? receiveFolder(request, transferId, in, out)
                            : receiveFile(request, transferId, in, out);
                } finally {
                    transfersById.remove(transferId);
                }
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
        int kind = in.readUnsignedByte();
        if (kind != ProtocolConstants.KIND_FILE && kind != ProtocolConstants.KIND_FOLDER) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Unknown request type.");
        }

        // Read the WHOLE request before judging it. Unread bytes would make closing the socket
        // reset the connection, which could destroy our reply before the sender reads it.
        long idHigh = in.readLong();
        long idLow = in.readLong();
        String rawSenderName = in.readUTF();

        String rawFileName = null;
        long size = 0;
        FolderManifest manifest = null;
        if (kind == ProtocolConstants.KIND_FILE) {
            rawFileName = in.readUTF();
            size = in.readLong();
        } else {
            manifest = FolderManifest.read(in).orElseThrow(
                    () -> reject(out, TransferStatus.INVALID_REQUEST, "Invalid or oversized folder listing."));
        }

        SenderInfo sender;
        try {
            sender = new SenderInfo(new UUID(idHigh, idLow), rawSenderName);
        } catch (IllegalArgumentException e) {
            throw reject(out, TransferStatus.INVALID_REQUEST, "Invalid sender information.");
        }

        if (manifest == null) {
            String fileName = sanitizeFileName(rawFileName).orElseThrow(
                    () -> reject(out, TransferStatus.INVALID_REQUEST, "The sender used an invalid file name."));
            if (size < 0) {
                throw reject(out, TransferStatus.INVALID_REQUEST, "Invalid file size.");
            }
            return new Request(sender, fileName, size, 1, null);
        }
        if (manifest.findProblem().isPresent()) { // the detail is for the sender; never echo sender-chosen names
            throw reject(out, TransferStatus.INVALID_REQUEST, "The folder contains an unsafe or conflicting path.");
        }
        return new Request(sender, manifest.folderName(), manifest.totalBytes(), manifest.fileCount(), manifest);
    }

    /** Asks the handler and waits (up to the configured timeout). Returns normally only if accepted. */
    private UUID awaitDecision(Socket socket, Request request, DataOutputStream out) throws TransferException {
        IncomingTransferRequest incoming = new IncomingTransferRequest(
                UUID.randomUUID(),
                request.folder() ? IncomingTransferRequest.Kind.FOLDER : IncomingTransferRequest.Kind.FILE,
                request.sender().displayName(), request.sender().id(), socket.getInetAddress(),
                request.name(), request.size(), request.fileCount(),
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
                return incoming.requestId();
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

    // ---------- receiving a single file ----------

    private Path receiveFile(Request request, UUID transferId, DataInputStream in, DataOutputStream out)
            throws IOException, TransferException {
        ProgressTracker tracker = new ProgressTracker(Direction.RECEIVE, request.name(), request.size(), listener)
                .withId(transferId);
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

            Path target = moveToFinalLocation(tempFile, request.name(), true);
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

    // ---------- receiving a folder ----------

    /**
     * Writes everything into a private staging directory and renames it to its final name only
     * after every file has been verified, so an incomplete folder is never visible.
     */
    private Path receiveFolder(Request request, UUID transferId, DataInputStream in, DataOutputStream out)
            throws IOException, TransferException {
        ProgressTracker tracker = new ProgressTracker(Direction.RECEIVE, request.name(), request.size(), listener)
                .withId(transferId);
        tracker.start();

        Path staging = null;
        try {
            staging = Files.createTempDirectory(outputDirectory, "incoming-folder-");
            Path root = staging.toRealPath();

            for (FolderManifest.Entry entry : request.manifest().entries()) {
                Path target = resolveInside(root, entry.path());
                if (entry.directory()) {
                    createDirectoriesInside(root, target);
                    continue;
                }
                createDirectoriesInside(root, target.getParent());

                // CREATE_NEW: never overwrites and never follows an existing link.
                byte[] actualChecksum = copyToFile(in, target, entry.size(), tracker,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                byte[] expectedChecksum = new byte[Sha256.LENGTH];
                in.readFully(expectedChecksum);
                if (!MessageDigest.isEqual(expectedChecksum, actualChecksum)) {
                    throw reject(out, TransferStatus.CHECKSUM_MISMATCH,
                            "Integrity check failed: a file in the folder is corrupted.");
                }
            }

            Path target = moveToFinalLocation(staging, request.name(), false);
            sendStatus(out, TransferStatus.SUCCESS);
            tracker.complete(target);
            return target;

        } catch (IOException e) {
            deleteTreeQuietly(staging); // clean up BEFORE announcing the failure
            sendStatus(out, TransferStatus.RECEIVER_ERROR);
            tracker.fail(e);
            throw e;
        } catch (TransferException | RuntimeException e) {
            deleteTreeQuietly(staging);
            tracker.fail(e);
            throw e;
        }
    }

    /** Joins validated segments onto the staging root and double-checks the result stays inside. */
    private static Path resolveInside(Path root, String relativePath) throws TransferException {
        Path resolved = root;
        for (String segment : relativePath.split("/")) {
            resolved = resolved.resolve(segment);
        }
        if (!resolved.normalize().startsWith(root)) {
            throw new TransferException("A path points outside the target folder.");
        }
        return resolved;
    }

    /** Creates the directory, then verifies its real location (no link may lead out of the staging folder). */
    private static void createDirectoriesInside(Path root, Path directory) throws IOException, TransferException {
        Files.createDirectories(directory);
        if (!directory.toRealPath().startsWith(root)) {
            throw new TransferException("A path points outside the target folder.");
        }
    }

    // ---------- copying ----------

    /** Copies exactly {@code size} bytes into {@code target} and returns their SHA-256 hash. */
    private byte[] copyToFile(InputStream in, Path target, long size, ProgressTracker tracker,
                              OpenOption... options) throws IOException, TransferException {
        MessageDigest digest = Sha256.newDigest();
        byte[] buffer = new byte[ProtocolConstants.BUFFER_SIZE];
        long remaining = size;

        try (OutputStream fileOut = Files.newOutputStream(target, options)) {
            while (remaining > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read == -1) {
                    throw new TransferException("The connection closed before everything arrived.");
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
            long usable;
            try {
                usable = Files.getFileStore(outputDirectory).getUsableSpace();
            } catch (IOException e) {
                LOGGER.log(System.Logger.Level.WARNING, "Could not determine free disk space: " + e.getMessage());
                return false; // cannot prove there is room, so refuse
            }
            // Conservative: bytes already written by running transfers count twice (as used and as
            // reserved), which only errs on the safe side. Subtractions of non-negative values: no overflow.
            long available = usable - reservedBytes;
            if (available < 0 || size > available || available - size < config.minFreeSpaceBytes()) {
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

    // ---------- names ----------

    /**
     * Never trust a file name from the network. Keeps only the last path segment, so
     * "../../x.txt" becomes "x.txt", then applies the shared safety rules.
     */
    private Optional<String> sanitizeFileName(String rawName) {
        String name = rawName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        return PathRules.isSafeName(name) ? Optional.of(name) : Optional.empty();
    }

    /** Picks a name that does not exist yet and moves the file or folder there, as one atomic step. */
    private Path moveToFinalLocation(Path source, String name, boolean splitExtension) throws IOException {
        synchronized (saveLock) {
            Path target = uniqueTarget(name, splitExtension);
            Files.move(source, target); // no REPLACE_EXISTING: never overwrites
            return target;
        }
    }

    /** Returns outputDirectory/name, or "name (1).ext", "name (2).ext"... if it already exists. */
    private Path uniqueTarget(String name, boolean splitExtension) {
        int dot = splitExtension ? name.lastIndexOf('.') : -1;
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

    /** Deletes a directory tree without following links (a link is removed, never its target). */
    private static void deleteTreeQuietly(Path root) {
        if (root == null) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not fully delete " + root + ": " + e.getMessage());
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    /** Stops listening, aborts pending requests and running transfers (partial data is deleted). */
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
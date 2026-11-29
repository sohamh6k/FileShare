package com.fileshare.cli;

import com.fileshare.discovery.DeviceInfo;
import com.fileshare.discovery.DeviceListener;
import com.fileshare.discovery.DiscoveredDevice;
import com.fileshare.discovery.DiscoveryConfig;
import com.fileshare.discovery.DiscoveryException;
import com.fileshare.discovery.DiscoveryService;
import com.fileshare.discovery.LeaveReason;
import com.fileshare.transfer.FileReceiver;
import com.fileshare.transfer.FileSender;
import com.fileshare.transfer.IncomingTransferRequest;
import com.fileshare.transfer.ReceiverConfig;
import com.fileshare.transfer.SenderInfo;
import com.fileshare.transfer.TransferException;
import com.fileshare.transfer.TransferListener;
import com.fileshare.transfer.TransferProgress;
import com.fileshare.transfer.TransferRequestHandler;
import com.fileshare.util.Formatters;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Parses command-line arguments and runs the matching action. */
public final class CommandLineInterface {

    private static final String DEFAULT_OUTPUT_DIRECTORY = "received";
    private static final int DEFAULT_TRANSFER_PORT = 50505;
    private static final int EXIT_OK = 0;
    private static final int EXIT_FAILURE = 1;
    private static final int EXIT_USAGE = 2;

    /** Runs the program and returns the process exit code. */
    public int run(String[] args) {
        if (args.length == 0) {
            printUsage();
            return EXIT_USAGE;
        }

        try {
            return switch (args[0]) {
                case "send" -> runSend(args);
                case "receive" -> runReceive(args);
                case "discover" -> runDiscover(args);
                default -> {
                    printUsage();
                    yield EXIT_USAGE;
                }
            };
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            printUsage();
            return EXIT_USAGE;
        } catch (TransferException | DiscoveryException e) {
            System.err.println("Error: " + e.getMessage());
            return EXIT_FAILURE;
        }
    }

    private int runSend(String[] args) {
        if (args.length < 4) {
            throw new IllegalArgumentException("'send' needs: <host> <port> <file-or-folder>...");
        }
        String host = args[1];
        int port = parsePort(args[2]);
        List<Path> paths = Arrays.stream(args, 3, args.length).map(Path::of).toList();

        SenderInfo me = new SenderInfo(UUID.randomUUID(), defaultDeviceName());
        System.out.println("Sending " + paths.size() + " item(s) to " + host + ":" + port
                + " (the receiver must accept each one) ...");
        List<FileSender.Result> results =
                new FileSender(new ConsoleTransferListener(), me).sendAll(paths, host, port);

        long succeeded = results.stream().filter(FileSender.Result::succeeded).count();
        for (FileSender.Result result : results) {
            if (result.succeeded()) {
                String detail = result.sha256() != null ? "SHA-256: " + result.sha256()
                        : "folder: " + result.note();
                System.out.println("  OK     " + result.file().getFileName() + "  " + detail);
            } else {
                System.out.println("  FAILED " + result.file() + "  (" + result.error() + ")");
            }
        }
        System.out.println(succeeded + " of " + results.size() + " item(s) sent.");
        return succeeded == results.size() ? EXIT_OK : EXIT_FAILURE;
    }

    private int runReceive(String[] args) throws TransferException, DiscoveryException {
        if (args.length < 2) {
            throw new IllegalArgumentException("'receive' needs: <port> [outputDir] [options]");
        }
        int port = parsePort(args[1]);
        Path outputDirectory = Path.of(DEFAULT_OUTPUT_DIRECTORY);
        ReceiverConfig config = ReceiverConfig.defaults();
        String deviceName = null;
        boolean autoAccept = false;

        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--name" -> deviceName = requireValue(args, ++i);
                case "--auto-accept" -> autoAccept = true;
                case "--timeout" -> config = config.withRequestTimeout(
                        Duration.ofSeconds(parsePositiveLong(requireValue(args, ++i), "--timeout")));
                case "--max-size" -> config = config.withMaxFileSizeBytes(
                        parsePositiveLong(requireValue(args, ++i), "--max-size") * 1024 * 1024);
                case "--max-files" -> config = config.withMaxFileCount(
                        (int) parsePositiveLong(requireValue(args, ++i), "--max-files"));
                default -> {
                    if (args[i].startsWith("--")) {
                        throw new IllegalArgumentException("Unknown option: " + args[i]);
                    }
                    outputDirectory = Path.of(args[i]);
                }
            }
        }

        TransferRequestHandler handler = autoAccept ? TransferRequestHandler.ACCEPT_ALL : new ConsolePromptHandler();
        FileReceiver receiver = new FileReceiver(port, outputDirectory, config, handler, new ConsoleTransferListener());
        receiver.start();
        // Optional: announce this receiver on the network, with its real port.
        DiscoveryService discovery = deviceName != null ? startDiscovery(deviceName, receiver.getLocalPort()) : null;

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (discovery != null) {
                discovery.close();
            }
            try {
                receiver.close();
            } catch (TransferException e) {
                System.err.println("Error: " + e.getMessage());
            }
        }, "receiver-shutdown"));

        System.out.println("Receiving on 127.0.0.1:" + receiver.getLocalPort()
                + " (this computer only). Saving to: " + outputDirectory.toAbsolutePath());
        System.out.println("Requests expire after " + config.requestTimeout().toSeconds()
                + " s; limits: " + Formatters.bytes(config.maxFileSizeBytes()) + " and "
                + config.maxFileCount() + " files per transfer; "
                + (autoAccept ? "AUTO-ACCEPTING everything." : "you will be asked about each request."));
        System.out.println("Press Ctrl+C to stop.");
        waitForever();
        return EXIT_OK;
    }

    private int runDiscover(String[] args) throws DiscoveryException {
        if (args.length > 3) {
            throw new IllegalArgumentException("'discover' needs: [displayName] [transferPort]");
        }
        String name = args.length >= 2 ? args[1] : defaultDeviceName();
        int transferPort = args.length == 3 ? parsePort(args[2]) : DEFAULT_TRANSFER_PORT;

        DiscoveryService service = startDiscovery(name, transferPort);
        // Ctrl+C does not unwind the stack, so a shutdown hook makes sure GOODBYE is sent.
        Runtime.getRuntime().addShutdownHook(new Thread(service::close, "discovery-shutdown"));

        System.out.println("Looking for other FileShare devices. Press Ctrl+C to stop.");
        waitForever();
        return EXIT_OK;
    }

    private static DiscoveryService startDiscovery(String name, int transferPort) throws DiscoveryException {
        DeviceInfo self = DeviceInfo.create(name, transferPort);
        DiscoveryService service = new DiscoveryService(self, DiscoveryConfig.defaults());
        service.addListener(new ConsoleDeviceListener());
        service.start();
        System.out.println("This device: " + self.displayName() + " (" + self.shortId() + ")");
        return service;
    }

    private static void waitForever() {
        try {
            new CountDownLatch(1).await(); // until the process is stopped
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String defaultDeviceName() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            return host.length() > DeviceInfo.MAX_NAME_LENGTH
                    ? host.substring(0, DeviceInfo.MAX_NAME_LENGTH)
                    : host;
        } catch (UnknownHostException e) {
            return "Unknown device";
        }
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Port must be between 1 and 65535: " + text);
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid port number: " + text);
        }
    }

    private static String requireValue(String[] args, int index) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + args[index - 1]);
        }
        return args[index];
    }

    private static long parsePositiveLong(String text, String option) {
        try {
            long value = Long.parseLong(text);
            if (value < 1 || value > 1_000_000_000L) {
                throw new IllegalArgumentException(option + " must be between 1 and 1000000000.");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number for " + option + ": " + text);
        }
    }

    private static void printUsage() {
        System.err.println("""

                Usage:
                  receive <port> [outputDir] [options]   Receive files and folders until Ctrl+C (default dir: received)
                      --name <displayName>   also announce this receiver on the network
                      --auto-accept          accept every request without asking
                      --timeout <seconds>    how long to wait for your answer (default 60, max 120)
                      --max-size <MB>        reject larger transfers (default 10240)
                      --max-files <count>    reject folders with more files (default 10000)
                  send <host> <port> <file-or-folder>... Send files and/or folders (the receiver must accept)
                  discover [displayName] [transferPort]  Find other FileShare devices on the network

                Examples:
                  receive 50505 received --name Alice
                  send localhost 50505 C:\\Users\\me\\photo.jpg C:\\Users\\me\\Documents\\project
                  discover Bob 50506
                """);
    }

    /** Asks on the console. One question at a time; the request timeout keeps running while others wait. */
    private static final class ConsolePromptHandler implements TransferRequestHandler {

        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private final Object promptLock = new Object();

        ConsolePromptHandler() {
            // A dedicated reader thread, so a prompt that expires never leaves a blocked read behind.
            Thread.ofPlatform().name("stdin-reader").daemon().start(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lines.add(line);
                    }
                } catch (IOException ignored) {
                    // stdin closed
                }
            });
        }

        @Override
        public CompletableFuture<Boolean> handle(IncomingTransferRequest request) {
            CompletableFuture<Boolean> decision = new CompletableFuture<>();
            Thread.ofVirtual().start(() -> {
                try {
                    decision.complete(ask(request, decision));
                } catch (InterruptedException e) {
                    decision.complete(false);
                }
            });
            return decision;
        }

        private boolean ask(IncomingTransferRequest r, CompletableFuture<Boolean> decision)
                throws InterruptedException {
            synchronized (promptLock) {
                if (decision.isDone()) {
                    return false; // expired while waiting for an earlier prompt
                }
                lines.clear(); // discard anything typed earlier
                System.out.println();
                System.out.println("Incoming request (the sender is UNVERIFIED):");
                System.out.println("  From:   " + r.senderName() + "  at " + r.senderAddress().getHostAddress());
                if (r.kind() == IncomingTransferRequest.Kind.FOLDER) {
                    System.out.println("  Folder: " + r.fileName() + "  (" + r.fileCount() + " files, "
                            + Formatters.bytes(r.fileSize()) + ")");
                } else {
                    System.out.println("  File:   " + r.fileName() + "  (" + Formatters.bytes(r.fileSize()) + ")");
                }
                System.out.print("Accept? [y/N] ");
                System.out.flush();

                // The receiver ends the wait by completing or cancelling `decision` when the request expires.
                while (!decision.isDone()) {
                    String line = lines.poll(100, TimeUnit.MILLISECONDS);
                    if (line != null) {
                        String answer = line.trim();
                        return answer.equalsIgnoreCase("y") || answer.equalsIgnoreCase("yes");
                    }
                }
                System.out.println("(request expired)");
                return false;
            }
        }
    }

    /** Prints transfer progress every 10%, plus the final result. Called from background threads. */
    private static final class ConsoleTransferListener implements TransferListener {

        private final Map<UUID, Integer> lastStep = new ConcurrentHashMap<>();

        @Override
        public void transferUpdated(TransferProgress p) {
            String tag = p.direction() == TransferProgress.Direction.SEND ? "[SEND]" : "[RECV]";
            switch (p.state()) {
                case ACTIVE -> {
                    int step = p.percent() / 10;
                    Integer previous = lastStep.put(p.id(), step);
                    if (previous == null || step > previous) {
                        String eta = p.remaining().map(Formatters::duration).orElse("?");
                        System.out.println(tag + " " + p.fileName() + "  " + p.percent() + "%  ("
                                + Formatters.bytes(p.transferredBytes()) + " / "
                                + Formatters.bytes(p.totalBytes()) + ")  "
                                + Formatters.speed(p.bytesPerSecond()) + "  ETA " + eta);
                    }
                }
                case COMPLETED -> {
                    lastStep.remove(p.id());
                    System.out.println(tag + " done: " + p.localFile().map(Path::toString).orElse(p.fileName())
                            + "  (" + Formatters.bytes(p.totalBytes()) + ", avg "
                            + Formatters.speed(p.bytesPerSecond()) + ")");
                }
                case FAILED -> {
                    lastStep.remove(p.id());
                    System.err.println(tag + " FAILED: " + p.fileName() + "  (" + p.message() + ")");
                }
            }
        }
    }

    /** Prints discovery events. Called from background threads. */
    private static final class ConsoleDeviceListener implements DeviceListener {

        @Override
        public void deviceJoined(DiscoveredDevice device) {
            System.out.println("[+] Found    " + device.describe());
        }

        @Override
        public void deviceUpdated(DiscoveredDevice device) {
            System.out.println("[~] Updated  " + device.describe());
        }

        @Override
        public void deviceLeft(DiscoveredDevice device, LeaveReason reason) {
            String why = reason == LeaveReason.GOODBYE ? "said goodbye" : "timed out";
            System.out.println("[-] Left     " + device.describe() + " (" + why + ")");
        }
    }
}
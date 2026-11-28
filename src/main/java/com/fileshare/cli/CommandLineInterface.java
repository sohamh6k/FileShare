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
import com.fileshare.transfer.TransferException;
import com.fileshare.transfer.TransferListener;
import com.fileshare.transfer.TransferProgress;
import com.fileshare.util.Formatters;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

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
            throw new IllegalArgumentException("'send' needs: <host> <port> <file>...");
        }
        String host = args[1];
        int port = parsePort(args[2]);
        List<Path> files = Arrays.stream(args, 3, args.length).map(Path::of).toList();

        System.out.println("Sending " + files.size() + " file(s) to " + host + ":" + port + " ...");
        List<FileSender.Result> results =
                new FileSender(new ConsoleTransferListener()).sendAll(files, host, port);

        long succeeded = results.stream().filter(FileSender.Result::succeeded).count();
        for (FileSender.Result result : results) {
            if (result.succeeded()) {
                System.out.println("  OK     " + result.file().getFileName() + "  SHA-256: " + result.sha256());
            } else {
                System.out.println("  FAILED " + result.file() + "  (" + result.error() + ")");
            }
        }
        System.out.println(succeeded + " of " + results.size() + " file(s) sent.");
        return succeeded == results.size() ? EXIT_OK : EXIT_FAILURE;
    }

    private int runReceive(String[] args) throws TransferException, DiscoveryException {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException("'receive' needs: <port> [outputDir] [displayName]");
        }
        int port = parsePort(args[1]);
        Path outputDirectory = Path.of(args.length >= 3 ? args[2] : DEFAULT_OUTPUT_DIRECTORY);

        FileReceiver receiver = new FileReceiver(port, outputDirectory, new ConsoleTransferListener());
        receiver.start();
        // Optional: announce this receiver on the network, with its real port.
        DiscoveryService discovery = args.length == 4 ? startDiscovery(args[3], receiver.getLocalPort()) : null;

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

    private static void printUsage() {
        System.err.println("""

                Usage:
                  receive <port> [outputDir] [displayName]  Receive files until Ctrl+C (default dir: received).
                                                            With a displayName, also announce on the network.
                  send <host> <port> <file>...              Send one or more files to a receiver
                  discover [displayName] [transferPort]     Find other FileShare devices on the network

                Examples:
                  receive 50505 received Alice
                  send localhost 50505 C:\\Users\\me\\photo.jpg C:\\Users\\me\\notes.txt
                  discover Bob 50506
                """);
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
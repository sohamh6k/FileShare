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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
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

    private int runSend(String[] args) throws TransferException {
        if (args.length != 4) {
            throw new IllegalArgumentException("'send' needs: <host> <port> <file>");
        }
        String host = args[1];
        int port = parsePort(args[2]);
        Path file = Path.of(args[3]);

        System.out.println("Sending " + file + " to " + host + ":" + port + " ...");
        String checksum = new FileSender().send(file, host, port);
        System.out.println("Done. The receiver verified the file.");
        System.out.println("SHA-256: " + checksum);
        return EXIT_OK;
    }

    private int runReceive(String[] args) throws TransferException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("'receive' needs: <port> [outputDir]");
        }
        int port = parsePort(args[1]);
        Path outputDirectory = Path.of(args.length == 3 ? args[2] : DEFAULT_OUTPUT_DIRECTORY);

        try (FileReceiver receiver = new FileReceiver(port, outputDirectory)) {
            System.out.println("Listening on port " + receiver.getLocalPort()
                    + ". Files will be saved to: " + outputDirectory.toAbsolutePath());
            System.out.println("Waiting for one file ...");
            Path saved = receiver.receiveOneFile();
            System.out.println("Received and verified: " + saved.toAbsolutePath());
        }
        return EXIT_OK;
    }

    private int runDiscover(String[] args) throws DiscoveryException {
        if (args.length > 3) {
            throw new IllegalArgumentException("'discover' needs: [displayName] [transferPort]");
        }
        String name = args.length >= 2 ? args[1] : defaultDeviceName();
        int transferPort = args.length == 3 ? parsePort(args[2]) : DEFAULT_TRANSFER_PORT;
        DeviceInfo self = DeviceInfo.create(name, transferPort);

        DiscoveryService service = new DiscoveryService(self, DiscoveryConfig.defaults());
        // Ctrl+C does not unwind the stack, so try-with-resources would never run.
        // A shutdown hook makes sure the GOODBYE message is sent.
        Runtime.getRuntime().addShutdownHook(new Thread(service::close, "discovery-shutdown"));

        service.addListener(new ConsoleDeviceListener());
        service.start();

        System.out.println("This device: " + self.displayName() + " (" + self.shortId() + ")");
        System.out.println("Looking for other FileShare devices. Press Ctrl+C to stop.");
        System.out.println("(File transfers are still restricted to localhost.)");

        try {
            new CountDownLatch(1).await(); // block until the process is stopped
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return EXIT_OK;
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
                  receive <port> [outputDir]            Wait for one file (default dir: received)
                  send <host> <port> <file>             Send a file to a receiver
                  discover [displayName] [transferPort] Find other FileShare devices on the network

                Examples:
                  receive 50505 received
                  send localhost 50505 C:\\Users\\me\\photo.jpg
                  discover Alice 50505
                """);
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
package com.fileshare.cli;

import com.fileshare.transfer.FileReceiver;
import com.fileshare.transfer.FileSender;
import com.fileshare.transfer.TransferException;

import java.nio.file.Path;

/** Parses command-line arguments and runs the matching action. */
public final class CommandLineInterface {

    private static final String DEFAULT_OUTPUT_DIRECTORY = "received";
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
                default -> {
                    printUsage();
                    yield EXIT_USAGE;
                }
            };
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            printUsage();
            return EXIT_USAGE;
        } catch (TransferException e) {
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
                  receive <port> [outputDir]        Wait for one file (default dir: received)
                  send <host> <port> <file>         Send a file to a receiver

                Example:
                  receive 50505 received
                  send localhost 50505 C:\\Users\\me\\photo.jpg
                """);
    }
}
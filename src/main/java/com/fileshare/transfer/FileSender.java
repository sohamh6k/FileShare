package com.fileshare.transfer;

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

/** Sends one file to a receiver over TCP. */
public final class FileSender {

    /**
     * Sends {@code file} to the receiver at {@code host:port}.
     *
     * @return the SHA-256 hash (hex) of the file that was sent
     * @throws TransferException if the file is invalid, the connection fails,
     *                           or the receiver reports a problem
     */
    public String send(Path file, String host, int port) throws TransferException {
        validate(file);

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), ProtocolConstants.CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(ProtocolConstants.SOCKET_TIMEOUT_MS);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            byte[] checksum = writeFile(file, out);
            checkReceiverReply(in);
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

    /** Writes header, file content and checksum. Returns the checksum. */
    private byte[] writeFile(Path file, DataOutputStream out) throws IOException, TransferException {
        long size = Files.size(file);

        // Header
        out.writeInt(ProtocolConstants.MAGIC);
        out.writeByte(ProtocolConstants.VERSION);
        out.writeUTF(file.getFileName().toString());
        out.writeLong(size);

        // Body: stream the file in chunks, hashing as we go.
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
            }
        }

        // Trailer: the checksum lets the receiver verify integrity.
        byte[] checksum = digest.digest();
        out.write(checksum);
        out.flush();
        return checksum;
    }

    private void checkReceiverReply(DataInputStream in) throws IOException, TransferException {
        int code = in.readUnsignedByte();
        TransferStatus status;
        try {
            status = TransferStatus.fromCode(code);
        } catch (IllegalArgumentException e) {
            throw new TransferException("Receiver sent an unknown reply (" + code + ").", e);
        }

        switch (status) {
            case SUCCESS -> { /* all good */ }
            case CHECKSUM_MISMATCH ->
                    throw new TransferException("The receiver detected a corrupted file (checksum mismatch).");
            case INVALID_REQUEST ->
                    throw new TransferException("The receiver rejected the request.");
            case RECEIVER_ERROR ->
                    throw new TransferException("The receiver could not save the file.");
        }
    }
}
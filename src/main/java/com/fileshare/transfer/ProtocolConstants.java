package com.fileshare.transfer;

/** Values shared by the sender and the receiver. Package-private on purpose. */
final class ProtocolConstants {

    /** First 4 bytes of every transfer: the ASCII letters "FSHR". */
    static final int MAGIC = 0x46534852;

    /** Protocol version. Increase it whenever the message layout changes. */
    static final int VERSION = 1;

    static final int BUFFER_SIZE = 64 * 1024;
    static final int MAX_FILE_NAME_LENGTH = 255;

    static final int CONNECT_TIMEOUT_MS = 5_000;
    static final int SOCKET_TIMEOUT_MS = 30_000;

    private ProtocolConstants() {
    }
}
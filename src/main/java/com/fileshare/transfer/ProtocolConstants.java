package com.fileshare.transfer;

/** Values shared by the sender and the receiver. Package-private on purpose. */
final class ProtocolConstants {

    /** First 4 bytes of every transfer: the ASCII letters "FSHR". */
    static final int MAGIC = 0x46534852;

    /** Protocol version. 3 = request kinds (file or folder) after the v2 handshake. */
    static final int VERSION = 3;

    /** Request kinds: the byte right after the version. */
    static final int KIND_FILE = 0;
    static final int KIND_FOLDER = 1;

    static final int BUFFER_SIZE = 64 * 1024;
    static final int MAX_FILE_NAME_LENGTH = 255;

    static final int CONNECT_TIMEOUT_MS = 5_000;
    /** Receiver: time allowed for the sender to deliver the request. */
    static final int REQUEST_READ_TIMEOUT_MS = 10_000;
    /** Sender: time allowed for the receiver's decision (the receiver's own limit is at most 120 s). */
    static final int RESPONSE_WAIT_MS = 125_000;
    /** Both sides: maximum silence while file data is flowing. */
    static final int SOCKET_TIMEOUT_MS = 30_000;

    private ProtocolConstants() {
    }
}
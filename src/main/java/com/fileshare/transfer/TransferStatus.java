package com.fileshare.transfer;

/** The single status byte the receiver sends back when a transfer ends. */
enum TransferStatus {

    SUCCESS(0),
    CHECKSUM_MISMATCH(1),
    INVALID_REQUEST(2),
    RECEIVER_ERROR(3),
    BUSY(4);

    private final int code;

    TransferStatus(int code) {
        this.code = code;
    }

    int code() {
        return code;
    }

    static TransferStatus fromCode(int code) {
        for (TransferStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown status code: " + code);
    }
}
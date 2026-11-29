package com.fileshare.transfer;

/** The status bytes the receiver sends: first the decision, then the final result. */
enum TransferStatus {

    // Final results
    SUCCESS(0),
    CHECKSUM_MISMATCH(1),
    RECEIVER_ERROR(3),

    // Decision on the request
    ACCEPTED(5),
    INVALID_REQUEST(2),
    BUSY(4),
    DECLINED(6),
    TIMED_OUT(7),
    FILE_TOO_LARGE(8),
    INSUFFICIENT_SPACE(9),
    TOO_MANY_FILES(10);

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

    /** Text suitable for showing to the user on the sender side. */
    String describe() {
        return switch (this) {
            case SUCCESS -> "The transfer succeeded.";
            case ACCEPTED -> "The receiver accepted the transfer.";
            case CHECKSUM_MISMATCH -> "The receiver detected a corrupted file (checksum mismatch).";
            case INVALID_REQUEST -> "The receiver rejected the request as invalid or unsupported.";
            case RECEIVER_ERROR -> "The receiver could not save the data.";
            case BUSY -> "The receiver is busy with too many transfers. Try again later.";
            case DECLINED -> "The receiver declined the transfer.";
            case TIMED_OUT -> "The receiver did not respond in time.";
            case FILE_TOO_LARGE -> "The transfer is larger than the receiver allows.";
            case INSUFFICIENT_SPACE -> "The receiver does not have enough free disk space.";
            case TOO_MANY_FILES -> "The folder contains more files than the receiver allows.";
        };
    }
}
package com.fileshare.transfer;

import java.time.Duration;
import java.util.Objects;

/**
 * Receiver settings.
 *
 * @param requestTimeout         how long to wait for the accept/decline decision (max 120 s)
 * @param maxFileSizeBytes       larger files are rejected without asking
 * @param minFreeSpaceBytes      free space that must remain after accounting for incoming files
 * @param maxConcurrentTransfers requests beyond this get BUSY
 */
public record ReceiverConfig(Duration requestTimeout, long maxFileSizeBytes,
                             long minFreeSpaceBytes, int maxConcurrentTransfers) {

    public static final Duration MAX_REQUEST_TIMEOUT = Duration.ofSeconds(120);

    public ReceiverConfig {
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (requestTimeout.isZero() || requestTimeout.isNegative()
                || requestTimeout.compareTo(MAX_REQUEST_TIMEOUT) > 0) {
            throw new IllegalArgumentException("The request timeout must be between 1 ms and 120 seconds.");
        }
        if (maxFileSizeBytes < 1) {
            throw new IllegalArgumentException("The maximum file size must be positive.");
        }
        if (minFreeSpaceBytes < 0) {
            throw new IllegalArgumentException("The minimum free space must not be negative.");
        }
        if (maxConcurrentTransfers < 1 || maxConcurrentTransfers > 64) {
            throw new IllegalArgumentException("Concurrent transfers must be between 1 and 64.");
        }
    }

    /** 60 s to decide, 10 GiB maximum file size, 100 MiB kept free, 8 concurrent transfers. */
    public static ReceiverConfig defaults() {
        return new ReceiverConfig(Duration.ofSeconds(60), 10L * 1024 * 1024 * 1024, 100L * 1024 * 1024, 8);
    }

    public ReceiverConfig withRequestTimeout(Duration value) {
        return new ReceiverConfig(value, maxFileSizeBytes, minFreeSpaceBytes, maxConcurrentTransfers);
    }

    public ReceiverConfig withMaxFileSizeBytes(long value) {
        return new ReceiverConfig(requestTimeout, value, minFreeSpaceBytes, maxConcurrentTransfers);
    }

    public ReceiverConfig withMinFreeSpaceBytes(long value) {
        return new ReceiverConfig(requestTimeout, maxFileSizeBytes, value, maxConcurrentTransfers);
    }

    public ReceiverConfig withMaxConcurrentTransfers(int value) {
        return new ReceiverConfig(requestTimeout, maxFileSizeBytes, minFreeSpaceBytes, value);
    }
}
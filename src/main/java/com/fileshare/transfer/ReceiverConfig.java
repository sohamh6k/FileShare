package com.fileshare.transfer;

import java.time.Duration;
import java.util.Objects;

/**
 * Receiver settings.
 *
 * @param requestTimeout         how long to wait for the accept/decline decision (max 120 s)
 * @param maxFileSizeBytes       largest accepted transfer: one file, or the total size of a folder
 * @param minFreeSpaceBytes      free space that must remain after accounting for incoming data
 * @param maxConcurrentTransfers requests beyond this get BUSY
 * @param maxFileCount           largest number of files accepted in one folder
 */
public record ReceiverConfig(Duration requestTimeout, long maxFileSizeBytes, long minFreeSpaceBytes,
                             int maxConcurrentTransfers, int maxFileCount) {

    public static final Duration MAX_REQUEST_TIMEOUT = Duration.ofSeconds(120);

    public ReceiverConfig {
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (requestTimeout.isZero() || requestTimeout.isNegative()
                || requestTimeout.compareTo(MAX_REQUEST_TIMEOUT) > 0) {
            throw new IllegalArgumentException("The request timeout must be between 1 ms and 120 seconds.");
        }
        if (maxFileSizeBytes < 1) {
            throw new IllegalArgumentException("The maximum transfer size must be positive.");
        }
        if (minFreeSpaceBytes < 0) {
            throw new IllegalArgumentException("The minimum free space must not be negative.");
        }
        if (maxConcurrentTransfers < 1 || maxConcurrentTransfers > 64) {
            throw new IllegalArgumentException("Concurrent transfers must be between 1 and 64.");
        }
        if (maxFileCount < 1 || maxFileCount > FolderManifest.MAX_ENTRIES) {
            throw new IllegalArgumentException(
                    "The file count limit must be between 1 and " + FolderManifest.MAX_ENTRIES + ".");
        }
    }

    /** 60 s to decide, 10 GiB per transfer, 100 MiB kept free, 8 concurrent transfers, 10,000 files per folder. */
    public static ReceiverConfig defaults() {
        return new ReceiverConfig(Duration.ofSeconds(60), 10L * 1024 * 1024 * 1024,
                100L * 1024 * 1024, 8, 10_000);
    }

    public ReceiverConfig withRequestTimeout(Duration value) {
        return new ReceiverConfig(value, maxFileSizeBytes, minFreeSpaceBytes, maxConcurrentTransfers, maxFileCount);
    }

    public ReceiverConfig withMaxFileSizeBytes(long value) {
        return new ReceiverConfig(requestTimeout, value, minFreeSpaceBytes, maxConcurrentTransfers, maxFileCount);
    }

    public ReceiverConfig withMinFreeSpaceBytes(long value) {
        return new ReceiverConfig(requestTimeout, maxFileSizeBytes, value, maxConcurrentTransfers, maxFileCount);
    }

    public ReceiverConfig withMaxConcurrentTransfers(int value) {
        return new ReceiverConfig(requestTimeout, maxFileSizeBytes, minFreeSpaceBytes, value, maxFileCount);
    }

    public ReceiverConfig withMaxFileCount(int value) {
        return new ReceiverConfig(requestTimeout, maxFileSizeBytes, minFreeSpaceBytes, maxConcurrentTransfers, value);
    }
}
package com.fileshare.transfer;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * An immutable snapshot of one transfer at one moment.
 *
 * @param id               identifies the transfer across all its updates
 * @param bytesPerSecond   smoothed speed (average speed once COMPLETED, 0 when FAILED)
 * @param remaining        estimated time left; empty while the speed is still unknown
 * @param message          error description when FAILED, otherwise empty
 * @param localFile        the source file (SEND) or the final saved file (RECEIVE, once COMPLETED)
 */
public record TransferProgress(UUID id, Direction direction, String fileName, State state,
                               long transferredBytes, long totalBytes, double bytesPerSecond,
                               Optional<Duration> remaining, String message, Optional<Path> localFile) {

    public enum Direction { SEND, RECEIVE }

    public enum State { ACTIVE, COMPLETED, FAILED }

    /** Progress from 0.0 to 1.0 (directly usable by a JavaFX ProgressBar). */
    public double fraction() {
        if (state == State.COMPLETED) {
            return 1.0;
        }
        if (totalBytes <= 0) {
            return 0.0;
        }
        return Math.min(1.0, (double) transferredBytes / totalBytes);
    }

    /** Whole percent from 0 to 100, rounded down so 99.9% never shows as 100%. */
    public int percent() {
        return (int) Math.floor(fraction() * 100);
    }

    public boolean isFinished() {
        return state != State.ACTIVE;
    }
}
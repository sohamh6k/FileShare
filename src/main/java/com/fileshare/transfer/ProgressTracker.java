package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.transfer.TransferProgress.State;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Tracks one transfer and reports it to a listener. Used by a single thread,
 * so it needs no synchronization.
 */
final class ProgressTracker {

    private static final System.Logger LOGGER = System.getLogger(ProgressTracker.class.getName());
    private static final long EMIT_INTERVAL_NANOS = 100_000_000L; // 100 ms
    private static final double SMOOTHING = 0.3; // weight of the newest speed sample

    private UUID id = UUID.randomUUID();
    private final Direction direction;
    private final String fileName;
    private final long totalBytes;
    private final TransferListener listener;
    private final LongSupplier nanoClock;

    private long startNanos;
    private long lastEmitNanos;
    private long lastEmitBytes;
    private long transferred;
    private double speed; // bytes per second
    private boolean finished;

    ProgressTracker(Direction direction, String fileName, long totalBytes, TransferListener listener) {
        this(direction, fileName, totalBytes, listener, System::nanoTime);
    }

    /** Package-private so tests can use a fake clock. */
    ProgressTracker(Direction direction, String fileName, long totalBytes,
                    TransferListener listener, LongSupplier nanoClock) {
        this.direction = direction;
        this.fileName = fileName;
        this.totalBytes = totalBytes;
        this.listener = listener;
        this.nanoClock = nanoClock;
    }

    void start() {
        startNanos = nanoClock.getAsLong();
        lastEmitNanos = startNanos;
        emit(State.ACTIVE, "", Optional.empty());
    }

    /**
     * Call when data starts flowing (after the receiver accepted), so the time spent
     * waiting for the user does not distort the average speed.
     */
    void beginTransfer() {
        startNanos = nanoClock.getAsLong();
        lastEmitNanos = startNanos;
    }

    /** Call after every chunk. Emits an update at most every 100 ms. */
    void add(long bytes) {
        if (finished) {
            return;
        }
        transferred += bytes;
        long now = nanoClock.getAsLong();
        long elapsed = now - lastEmitNanos;
        if (elapsed >= EMIT_INTERVAL_NANOS) {
            double sample = (transferred - lastEmitBytes) * 1_000_000_000.0 / elapsed;
            speed = speed == 0 ? sample : SMOOTHING * sample + (1 - SMOOTHING) * speed;
            lastEmitNanos = now;
            lastEmitBytes = transferred;
            emit(State.ACTIVE, "", Optional.empty());
        }
    }

    void complete(Path localFile) {
        if (finished) {
            return;
        }
        finished = true;
        double seconds = (nanoClock.getAsLong() - startNanos) / 1_000_000_000.0;
        speed = seconds > 0 ? transferred / seconds : 0; // overall average
        emit(State.COMPLETED, "", Optional.of(localFile));
    }

    void fail(Throwable cause) {
        if (finished) {
            return;
        }
        finished = true;
        speed = 0;
        String message = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
        emit(State.FAILED, message, Optional.empty());
    }

    private void emit(State state, String message, Optional<Path> localFile) {
        Optional<Duration> remaining = Optional.empty();
        if (state == State.COMPLETED) {
            remaining = Optional.of(Duration.ZERO);
        } else if (state == State.ACTIVE && speed > 0) {
            remaining = Optional.of(Duration.ofSeconds((long) Math.ceil((totalBytes - transferred) / speed)));
        }
        TransferProgress progress = new TransferProgress(id, direction, fileName, state,
                transferred, totalBytes, speed, remaining, message, localFile);
        try {
            listener.transferUpdated(progress);
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "A transfer listener failed", e);
        }
    }

    ProgressTracker withId(UUID id) {
        this.id = id;
        return this;
    }
}
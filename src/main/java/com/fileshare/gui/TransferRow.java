package com.fileshare.gui;

import com.fileshare.transfer.TransferProgress;
import com.fileshare.util.Formatters;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** One line on the Transfers page. Properties are changed on the FX thread only (see {@link #post}). */
public final class TransferRow {

    public enum State { WAITING, ACTIVE, COMPLETED, FAILED, CANCELLED }

    private final TransferProgress.Direction direction;
    private final String name;
    private final ObjectProperty<State> state = new SimpleObjectProperty<>(State.WAITING);
    private final DoubleProperty progress = new SimpleDoubleProperty(-1); // -1 = indeterminate
    private final StringProperty detail = new SimpleStringProperty("Waiting…");
    private final AtomicReference<TransferProgress> pending = new AtomicReference<>();

    private UUID id;
    private long totalBytes;
    private Path savedPath;
    private boolean cancelRequested;
    private Runnable canceller = () -> { };
    private Consumer<TransferRow> onFinished = row -> { };

    public TransferRow(TransferProgress.Direction direction, String name) {
        this.direction = direction;
        this.name = name;
    }

    /**
     * Called from any thread by the transfer listener. Only the newest update is kept, and at most
     * one UI update is queued at a time, so fast transfers cannot flood the FX thread.
     */
    public void post(TransferProgress update) {
        if (pending.getAndSet(update) == null) {
            Platform.runLater(() -> {
                TransferProgress latest = pending.getAndSet(null);
                if (latest != null) {
                    apply(latest);
                }
            });
        }
    }

    void apply(TransferProgress p) {
        if (isFinished()) {
            return;
        }
        id = p.id();
        totalBytes = p.totalBytes();
        switch (p.state()) {
            case ACTIVE -> {
                state.set(State.ACTIVE);
                boolean waitingForReceiver = direction == TransferProgress.Direction.SEND
                        && p.transferredBytes() == 0 && p.bytesPerSecond() == 0;
                if (waitingForReceiver) {
                    progress.set(-1);
                    detail.set("Waiting for the receiver to accept…");
                } else {
                    progress.set(p.fraction());
                    detail.set(p.percent() + "%  ·  " + Formatters.bytes(p.transferredBytes()) + " / "
                            + Formatters.bytes(p.totalBytes()) + "  ·  " + Formatters.speed(p.bytesPerSecond())
                            + "  ·  ETA " + p.remaining().map(Formatters::duration).orElse("…"));
                }
            }
            case COMPLETED -> {
                savedPath = p.localFile().orElse(null);
                progress.set(1);
                detail.set("Completed  ·  " + Formatters.bytes(p.totalBytes()) + "  ·  avg "
                        + Formatters.speed(p.bytesPerSecond()));
                finish(State.COMPLETED);
            }
            case FAILED -> {
                if (cancelRequested) {
                    detail.set("Cancelled");
                    finish(State.CANCELLED);
                } else {
                    detail.set("Failed: " + p.message());
                    finish(State.FAILED);
                }
            }
        }
    }

    /** The user pressed Cancel. The backend then reports a failure, which is shown as "Cancelled". */
    public void requestCancel() {
        if (isFinished()) {
            return;
        }
        cancelRequested = true;
        detail.set("Cancelling…");
        canceller.run();
    }

    /** For a send that was cancelled while still waiting in the queue (the backend never started). */
    void markCancelledLocally() {
        if (!isFinished()) {
            detail.set("Cancelled");
            finish(State.CANCELLED);
        }
    }

    /** For a problem that happened before the backend could report anything. */
    void failLocally(String message) {
        if (!isFinished()) {
            detail.set("Failed: " + message);
            finish(State.FAILED);
        }
    }

    private void finish(State finalState) {
        state.set(finalState);
        onFinished.accept(this);
    }

    public boolean isFinished() {
        State current = state.get();
        return current == State.COMPLETED || current == State.FAILED || current == State.CANCELLED;
    }

    public void setCanceller(Runnable canceller) {
        this.canceller = canceller;
    }

    public void setOnFinished(Consumer<TransferRow> onFinished) {
        this.onFinished = onFinished;
    }

    public TransferProgress.Direction getDirection() {
        return direction;
    }

    public String getName() {
        return name;
    }

    public State getState() {
        return state.get();
    }

    public ObjectProperty<State> stateProperty() {
        return state;
    }

    public DoubleProperty progressProperty() {
        return progress;
    }

    public StringProperty detailProperty() {
        return detail;
    }

    public String getDetail() {
        return detail.get();
    }

    public UUID getId() {
        return id;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public Path getSavedPath() {
        return savedPath;
    }
}
package com.fileshare.gui;

import com.fileshare.transfer.FileSender;
import com.fileshare.transfer.SenderInfo;
import com.fileshare.transfer.TransferException;
import com.fileshare.transfer.TransferProgress;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** Connects the backend (sending, receiving, progress) to the lists shown in the GUI. */
public final class TransferManager {

    /** One line of the (session-only) history table. */
    public record HistoryEntry(String name, String direction, long sizeBytes, LocalDateTime time, String status) {
    }

    private final AppContext ctx;
    private final ObservableList<TransferRow> rows = FXCollections.observableArrayList();
    private final ObservableList<HistoryEntry> history = FXCollections.observableArrayList();
    private final Map<UUID, TransferRow> incoming = new ConcurrentHashMap<>();
    private final Semaphore sendQueue = new Semaphore(1, true); // one send at a time, in order
    private final Set<Thread> senderThreads = ConcurrentHashMap.newKeySet();

    public TransferManager(AppContext ctx) {
        this.ctx = ctx;
    }

    public ObservableList<TransferRow> rows() {
        return rows;
    }

    public ObservableList<HistoryEntry> history() {
        return history;
    }

    /**
     * Starts one transfer per item (a folder counts as one item). Items are sent one after another,
     * each on its own virtual thread so that cancelling = interrupting that thread.
     * Call from the FX thread.
     */
    public void send(List<Path> paths, DeviceItem target) {
        String host = target.sendHost();
        int port = target.port();
        for (Path path : paths) {
            TransferRow row = new TransferRow(TransferProgress.Direction.SEND, displayName(path));
            row.setOnFinished(this::recordHistory);
            rows.add(0, row);

            Thread thread = Thread.ofVirtual().unstarted(() -> runSend(row, path, host, port));
            row.setCanceller(thread::interrupt);
            senderThreads.add(thread);
            thread.start();
        }
    }

    private void runSend(TransferRow row, Path path, String host, int port) {
        try {
            sendQueue.acquire();
            try {
                FileSender sender = new FileSender(row::post,
                        new SenderInfo(ctx.deviceId(), ctx.settings().deviceName()));
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    sender.sendFolder(path, host, port);
                } else {
                    sender.send(path, host, port);
                }
            } finally {
                sendQueue.release();
            }
        } catch (InterruptedException e) {
            Platform.runLater(row::markCancelledLocally); // cancelled while waiting in the queue
        } catch (TransferException e) {
            // Already reported to the row through the listener as a FAILED update.
        } catch (RuntimeException e) {
            Platform.runLater(() -> row.failLocally(String.valueOf(e.getMessage())));
        } finally {
            senderThreads.remove(Thread.currentThread());
        }
    }

    /** Receiver listener: called on receiver threads for every accepted incoming transfer. */
    public void onReceiveProgress(TransferProgress progress) {
        TransferRow row = incoming.computeIfAbsent(progress.id(), id -> {
            TransferRow created = new TransferRow(TransferProgress.Direction.RECEIVE, progress.fileName());
            created.setOnFinished(this::recordHistory);
            created.setCanceller(() -> ctx.cancelIncoming(id));
            Platform.runLater(() -> rows.add(0, created));
            return created;
        });
        row.post(progress);
    }

    private void recordHistory(TransferRow row) { // FX thread
        String status = switch (row.getState()) {
            case COMPLETED -> "Completed";
            case CANCELLED -> "Cancelled";
            default -> row.getDetail();
        };
        history.add(0, new HistoryEntry(row.getName(),
                row.getDirection() == TransferProgress.Direction.SEND ? "Sent" : "Received",
                row.getTotalBytes(), LocalDateTime.now(), status));
        if (row.getId() != null) {
            incoming.remove(row.getId());
        }
    }

    public boolean hasActive() {
        return rows.stream().anyMatch(row -> !row.isFinished());
    }

    public boolean hasActiveIncoming() {
        return rows.stream().anyMatch(row -> !row.isFinished()
                && row.getDirection() == TransferProgress.Direction.RECEIVE);
    }

    public void clearFinished() {
        rows.removeIf(TransferRow::isFinished);
    }

    /** Cancels every running or queued send. (Incoming transfers are aborted when the receiver closes.) */
    public void shutdown() {
        senderThreads.forEach(Thread::interrupt);
    }

    private static String displayName(Path path) {
        return path.getFileName() != null ? path.getFileName().toString() : path.toString();
    }
}
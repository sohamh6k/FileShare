package com.fileshare.transfer;

/**
 * Receives progress updates for sending and receiving.
 * <p>
 * Called on background threads, possibly from several transfers at once.
 * A JavaFX UI must use Platform.runLater before touching controls.
 * Exceptions thrown by a listener are logged and never abort a transfer.
 */
@FunctionalInterface
public interface TransferListener {

    /** A listener that ignores everything. */
    TransferListener NONE = progress -> { };

    void transferUpdated(TransferProgress progress);
}
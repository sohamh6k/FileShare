package com.fileshare.transfer;

import java.util.concurrent.CompletableFuture;

/**
 * Decides whether an incoming transfer is accepted.
 * <p>
 * Called on a background thread. The returned future may complete much later
 * (for example when the user clicks a button): complete it with true to accept,
 * false to decline. If the request times out the receiver cancels the future, so
 * a UI can observe {@code isCancelled()} and close its dialog.
 */
@FunctionalInterface
public interface TransferRequestHandler {

    TransferRequestHandler ACCEPT_ALL = request -> CompletableFuture.completedFuture(true);
    TransferRequestHandler DECLINE_ALL = request -> CompletableFuture.completedFuture(false);

    CompletableFuture<Boolean> handle(IncomingTransferRequest request);
}
package com.fileshare.transfer;

import java.net.InetAddress;
import java.time.Instant;
import java.util.UUID;

/**
 * An incoming transfer waiting for a decision. Immutable, so it can be handed to a UI thread.
 *
 * @param senderName      name claimed by the sender (UNVERIFIED)
 * @param claimedSenderId ID claimed by the sender (UNVERIFIED)
 * @param senderAddress   network address of the connection (the only fact observed by the receiver)
 * @param fileName        the already-sanitized name the file would be saved under
 * @param expiresAt       when the request is automatically declined
 */
public record IncomingTransferRequest(UUID requestId, String senderName, UUID claimedSenderId,
                                      InetAddress senderAddress, String fileName, long fileSize,
                                      Instant expiresAt) {

    /** Always false until device authentication is implemented. */
    public boolean senderVerified() {
        return false;
    }
}
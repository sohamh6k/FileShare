package com.fileshare.transfer;

import java.net.InetAddress;
import java.time.Instant;
import java.util.UUID;

/**
 * An incoming transfer waiting for a decision. Immutable, so it can be handed to a UI thread.
 *
 * @param kind            a single file or a whole folder
 * @param senderName      name claimed by the sender (UNVERIFIED)
 * @param claimedSenderId ID claimed by the sender (UNVERIFIED)
 * @param senderAddress   network address of the connection (the only fact observed by the receiver)
 * @param fileName        the (sanitized) name of the file or folder it would be saved under
 * @param fileSize        size of the file, or total size of all files in the folder
 * @param fileCount       1 for a file, the number of files for a folder
 * @param expiresAt       when the request is automatically declined
 */
public record IncomingTransferRequest(UUID requestId, Kind kind, String senderName, UUID claimedSenderId,
                                      InetAddress senderAddress, String fileName, long fileSize,
                                      int fileCount, Instant expiresAt) {

    public enum Kind { FILE, FOLDER }

    /** Always false until device authentication is implemented. */
    public boolean senderVerified() {
        return false;
    }
}
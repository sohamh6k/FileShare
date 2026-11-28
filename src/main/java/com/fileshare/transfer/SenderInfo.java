package com.fileshare.transfer;

import java.util.Objects;
import java.util.UUID;

/**
 * What a sender CLAIMS about itself. Nothing here is verified until authentication
 * exists, so it must never be used to make trust decisions.
 */
public record SenderInfo(UUID id, String displayName) {

    public static final int MAX_NAME_LENGTH = 64;

    public SenderInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        displayName = displayName.trim();
        if (displayName.isEmpty() || displayName.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "The sender name must be 1 to " + MAX_NAME_LENGTH + " characters.");
        }
        if (displayName.codePoints().anyMatch(
                cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT)) {
            throw new IllegalArgumentException("The sender name contains invalid characters.");
        }
    }

    public static SenderInfo anonymous() {
        return new SenderInfo(UUID.randomUUID(), "Unknown sender");
    }
}
package com.fileshare.discovery;

import java.util.Objects;
import java.util.UUID;

/**
 * What a device says about itself: a unique ID, a display name and the port
 * where it accepts file transfers. Instances are immutable and always valid.
 */
public record DeviceInfo(UUID id, String displayName, int transferPort) {

    public static final int MAX_NAME_LENGTH = 64;

    public DeviceInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");

        displayName = displayName.trim();
        if (displayName.isEmpty()) {
            throw new IllegalArgumentException("The device name must not be empty.");
        }
        if (displayName.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "The device name must be at most " + MAX_NAME_LENGTH + " characters.");
        }
        // Names arrive from the network, so reject control and invisible
        // formatting characters (e.g. U+202E "right-to-left override"),
        // which can be used to disguise what is shown to the user.
        boolean hasHiddenCharacters = displayName.codePoints().anyMatch(
                cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT);
        if (hasHiddenCharacters) {
            throw new IllegalArgumentException("The device name contains invalid characters.");
        }
        if (transferPort < 1 || transferPort > 65535) {
            throw new IllegalArgumentException("Invalid transfer port: " + transferPort);
        }
    }

    /** Creates the identity of this device for the current run, with a new random ID. */
    public static DeviceInfo create(String displayName, int transferPort) {
        return new DeviceInfo(UUID.randomUUID(), displayName, transferPort);
    }

    /** First 8 characters of the ID: enough to tell devices apart on screen. */
    public String shortId() {
        return id.toString().substring(0, 8);
    }
}
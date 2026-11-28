package com.fileshare.discovery;

/** Thrown when device discovery cannot be started. The message can be shown to the user. */
public class DiscoveryException extends Exception {

    public DiscoveryException(String message) {
        super(message);
    }

    public DiscoveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
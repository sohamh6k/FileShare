package com.fileshare.transfer;

/**
 * Thrown when a file transfer cannot be completed.
 * The message is written so that it can be shown directly to the user.
 */
public class TransferException extends Exception {

    public TransferException(String message) {
        super(message);
    }

    public TransferException(String message, Throwable cause) {
        super(message, cause);
    }
}
package com.fileshare.util;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Small helper around the JDK's built-in SHA-256 implementation.
 * We use the standard library instead of writing our own hashing code.
 */
public final class Sha256 {

    /** Length of a SHA-256 hash in bytes. */
    public static final int LENGTH = 32;

    private Sha256() {
        // Utility class: not meant to be instantiated.
    }

    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform is required to support SHA-256,
            // so this can only happen if the JDK is badly broken.
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    public static String toHex(byte[] hash) {
        return HexFormat.of().formatHex(hash);
    }
}
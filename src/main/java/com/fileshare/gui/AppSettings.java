package com.fileshare.gui;

import com.fileshare.transfer.ReceiverConfig;
import com.fileshare.transfer.SenderInfo;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/** The user's settings for this session. (Saving them to disk is planned for Phase 7.) */
public final class AppSettings {

    public enum Appearance {
        SYSTEM("System"), LIGHT("Light"), DARK("Dark");

        private final String label;

        Appearance(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final long MEGABYTE = 1024L * 1024;

    private final ObjectProperty<Appearance> appearance = new SimpleObjectProperty<>(Appearance.SYSTEM);
    private final BooleanProperty discoverable = new SimpleBooleanProperty(true);
    private String deviceName = defaultDeviceName();
    private Path downloadDirectory = Path.of(System.getProperty("user.home"), "Downloads", "FileShare");
    private int requestTimeoutSeconds = (int) ReceiverConfig.defaults().requestTimeout().toSeconds();
    private long maxTransferMegabytes = ReceiverConfig.defaults().maxFileSizeBytes() / MEGABYTE;
    private int maxFileCount = ReceiverConfig.defaults().maxFileCount();
    // There is deliberately NO auto-accept setting yet: every device is unverified.

    public ObjectProperty<Appearance> appearanceProperty() {
        return appearance;
    }

    public Appearance getAppearance() {
        return appearance.get();
    }

    public BooleanProperty discoverableProperty() {
        return discoverable;
    }

    public boolean isDiscoverable() {
        return discoverable.get();
    }

    public String deviceName() {
        return deviceName;
    }

    public Path downloadDirectory() {
        return downloadDirectory;
    }

    public int requestTimeoutSeconds() {
        return requestTimeoutSeconds;
    }

    public long maxTransferMegabytes() {
        return maxTransferMegabytes;
    }

    public int maxFileCount() {
        return maxFileCount;
    }

    public void setDeviceName(String name) {
        this.deviceName = validName(name);
    }

    public void setDownloadDirectory(Path directory) {
        this.downloadDirectory = directory;
    }

    /** Validates everything first, then changes everything (all or nothing). */
    public void update(String name, Path directory, int timeoutSeconds, long megabytes, int fileCount) {
        String validName = validName(name);
        buildConfig(timeoutSeconds, megabytes, fileCount); // throws IllegalArgumentException if invalid
        this.deviceName = validName;
        this.downloadDirectory = directory;
        this.requestTimeoutSeconds = timeoutSeconds;
        this.maxTransferMegabytes = megabytes;
        this.maxFileCount = fileCount;
    }

    public ReceiverConfig receiverConfig() {
        return buildConfig(requestTimeoutSeconds, maxTransferMegabytes, maxFileCount);
    }

    private static ReceiverConfig buildConfig(int timeoutSeconds, long megabytes, int fileCount) {
        if (megabytes < 1 || megabytes > 1_000_000_000L) {
            throw new IllegalArgumentException("The maximum transfer size must be between 1 and 1000000000 MB.");
        }
        return ReceiverConfig.defaults()
                .withRequestTimeout(Duration.ofSeconds(timeoutSeconds))
                .withMaxFileSizeBytes(megabytes * MEGABYTE)
                .withMaxFileCount(fileCount);
    }

    private static String validName(String name) {
        return new SenderInfo(UUID.randomUUID(), name).displayName(); // same rules as on the network
    }

    private static String defaultDeviceName() {
        String host = System.getenv("COMPUTERNAME"); // instant on Windows, no DNS lookup
        if (host == null) {
            host = System.getenv("HOSTNAME");
        }
        if (host == null) {
            try {
                host = InetAddress.getLocalHost().getHostName();
            } catch (UnknownHostException e) {
                host = "My computer";
            }
        }
        try {
            return validName(host.length() > SenderInfo.MAX_NAME_LENGTH
                    ? host.substring(0, SenderInfo.MAX_NAME_LENGTH) : host);
        } catch (IllegalArgumentException e) {
            return "My computer";
        }
    }
}
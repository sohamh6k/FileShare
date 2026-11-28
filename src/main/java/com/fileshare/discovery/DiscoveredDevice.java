package com.fileshare.discovery;

import java.net.InetAddress;
import java.util.Objects;
import java.util.UUID;

/** A device found on the network: what it announced plus the address the announcement came from. */
public record DiscoveredDevice(DeviceInfo info, InetAddress address) {

    public DiscoveredDevice {
        Objects.requireNonNull(info, "info");
        Objects.requireNonNull(address, "address");
    }

    public UUID id() {
        return info.id();
    }

    public String displayName() {
        return info.displayName();
    }

    public int transferPort() {
        return info.transferPort();
    }

    /** One-line, human-readable description, e.g. "Alice (1a2b3c4d) at 192.168.1.20:50505". */
    public String describe() {
        return displayName() + " (" + info.shortId() + ") at "
                + address.getHostAddress() + ":" + transferPort();
    }
}
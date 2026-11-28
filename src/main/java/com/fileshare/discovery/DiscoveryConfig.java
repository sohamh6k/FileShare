package com.fileshare.discovery;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Objects;

/**
 * Network settings for discovery. Making them configurable lets tests use a
 * different group and port (so they never interfere with a running app) and
 * much shorter intervals.
 */
public record DiscoveryConfig(InetAddress group, int port,
                              Duration announceInterval, Duration deviceTimeout) {

    public DiscoveryConfig {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(announceInterval, "announceInterval");
        Objects.requireNonNull(deviceTimeout, "deviceTimeout");

        if (!group.isMulticastAddress()) {
            throw new IllegalArgumentException("Not a multicast address: " + group);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        if (announceInterval.isZero() || announceInterval.isNegative()) {
            throw new IllegalArgumentException("The announce interval must be positive.");
        }
        // Tolerate at least two lost packets before declaring a device gone.
        if (deviceTimeout.compareTo(announceInterval.multipliedBy(2)) <= 0) {
            throw new IllegalArgumentException(
                    "The device timeout must be more than twice the announce interval.");
        }
    }

    /**
     * 239.255.0.0/16 is the "organization-local" multicast range, meant for
     * private networks. Port 45454 is arbitrary (not registered with IANA).
     */
    public static DiscoveryConfig defaults() {
        try {
            return new DiscoveryConfig(
                    InetAddress.getByName("239.255.42.99"), // literal IP: no DNS lookup happens
                    45454,
                    Duration.ofSeconds(2),
                    Duration.ofSeconds(7));
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Invalid built-in discovery address", e);
        }
    }
}
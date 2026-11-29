package com.fileshare.gui;

import com.fileshare.discovery.DiscoveredDevice;

import java.util.UUID;

/**
 * A device shown in the Nearby page. Immutable. All devices are UNVERIFIED, and only devices on
 * this computer can be sent to, because the receiver accepts connections from 127.0.0.1 only.
 */
public final class DeviceItem {

    private final UUID id;
    private final String name;
    private final String address;
    private final int port;
    private final boolean manual;
    private final boolean thisComputer;

    private DeviceItem(UUID id, String name, String address, int port, boolean manual, boolean thisComputer) {
        this.id = id;
        this.name = name;
        this.address = address;
        this.port = port;
        this.manual = manual;
        this.thisComputer = thisComputer;
    }

    static DeviceItem from(DiscoveredDevice device) {
        return new DeviceItem(device.id(), device.displayName(), device.address().getHostAddress(),
                device.transferPort(), false, LocalHost.isThisComputer(device.address()));
    }

    static DeviceItem manual(int port) {
        return new DeviceItem(UUID.randomUUID(), "Manual: 127.0.0.1:" + port, "127.0.0.1", port, true, true);
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String address() {
        return address;
    }

    public int port() {
        return port;
    }

    public boolean isManual() {
        return manual;
    }

    public boolean canSend() {
        return thisComputer;
    }

    /** Always the loopback address: this version never connects to other computers. */
    public String sendHost() {
        return "127.0.0.1";
    }

    public String statusText() {
        if (manual) {
            return "Manual address · this computer only";
        }
        return thisComputer ? "Discovered · on this computer · unverified"
                : "Discovered · unverified · transfers not available yet";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DeviceItem item && item.id.equals(id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return name + " (" + address + ":" + port + ")";
    }
}
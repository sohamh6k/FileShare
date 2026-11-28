package com.fileshare.discovery;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceRegistryTest {

    private static final InetAddress WIFI_ADDRESS = InetAddress.ofLiteral("192.168.1.10");
    private static final InetAddress ETHERNET_ADDRESS = InetAddress.ofLiteral("192.168.1.20");

    private final AtomicLong fakeNanos = new AtomicLong();
    private final DeviceRegistry registry = new DeviceRegistry(Duration.ofSeconds(5), fakeNanos::get);
    private final List<String> events = new ArrayList<>();
    private final DeviceInfo alice = DeviceInfo.create("Alice", 50505);

    @BeforeEach
    void recordEvents() {
        registry.addListener(new DeviceListener() {
            @Override
            public void deviceJoined(DiscoveredDevice device) {
                events.add("joined:" + device.displayName());
            }

            @Override
            public void deviceUpdated(DiscoveredDevice device) {
                events.add("updated:" + device.displayName());
            }

            @Override
            public void deviceLeft(DiscoveredDevice device, LeaveReason reason) {
                events.add("left:" + device.displayName() + ":" + reason);
            }
        });
    }

    @Test
    void newDeviceIsReportedExactlyOnce() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));

        assertEquals(List.of("joined:Alice"), events);
        assertEquals(1, registry.getDevices().size());
    }

    @Test
    void sameDeviceSeenOnTwoAddressesIsNotDuplicated() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        registry.deviceSeen(new DiscoveredDevice(alice, ETHERNET_ADDRESS));

        assertEquals(List.of("joined:Alice"), events); // no update event for an address change
        assertEquals(1, registry.getDevices().size());
        assertEquals(ETHERNET_ADDRESS, registry.getDevices().get(0).address());
    }

    @Test
    void changedNameIsReportedAsUpdate() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        DeviceInfo renamed = new DeviceInfo(alice.id(), "Alice Laptop", alice.transferPort());
        registry.deviceSeen(new DiscoveredDevice(renamed, WIFI_ADDRESS));

        assertEquals(List.of("joined:Alice", "updated:Alice Laptop"), events);
        assertEquals(1, registry.getDevices().size());
        assertEquals("Alice Laptop", registry.getDevices().get(0).displayName());
    }

    @Test
    void differentDevicesWithTheSameNameAreKeptSeparate() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        registry.deviceSeen(new DiscoveredDevice(DeviceInfo.create("Alice", 50505), ETHERNET_ADDRESS));

        assertEquals(2, registry.getDevices().size());
    }

    @Test
    void goodbyeRemovesTheDevice() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));
        registry.deviceLeft(alice.id(), LeaveReason.GOODBYE);

        assertEquals(List.of("joined:Alice", "left:Alice:GOODBYE"), events);
        assertTrue(registry.getDevices().isEmpty());
    }

    @Test
    void goodbyeFromUnknownDeviceIsIgnored() {
        registry.deviceLeft(UUID.randomUUID(), LeaveReason.GOODBYE);

        assertTrue(events.isEmpty());
    }

    @Test
    void silentDeviceExpiresAfterTheTimeout() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));

        advanceSeconds(5);
        registry.removeExpired();
        assertEquals(1, registry.getDevices().size()); // exactly at the limit: still alive

        advanceSeconds(1);
        registry.removeExpired();
        assertTrue(registry.getDevices().isEmpty());
        assertEquals(List.of("joined:Alice", "left:Alice:TIMEOUT"), events);
    }

    @Test
    void regularAnnouncementsKeepTheDeviceAlive() {
        registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS));

        for (int i = 0; i < 10; i++) {
            advanceSeconds(2);
            registry.deviceSeen(new DiscoveredDevice(alice, WIFI_ADDRESS)); // heartbeat
            registry.removeExpired();
        }

        assertEquals(1, registry.getDevices().size());
        assertEquals(List.of("joined:Alice"), events);
    }

    private void advanceSeconds(long seconds) {
        fakeNanos.addAndGet(Duration.ofSeconds(seconds).toNanos());
    }
}
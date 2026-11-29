package com.fileshare.discovery;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DiscoveryServiceTest {

    private static DiscoveryConfig config;

    @BeforeAll
    static void prepare() throws Exception {
        assumeTrue(!DiscoveryService.findMulticastInterfaces().isEmpty(),
                "No multicast-capable network interface available");
        config = new DiscoveryConfig(
                InetAddress.getByName("239.255.42.100"), // different from the real app
                45999,
                Duration.ofMillis(100),
                Duration.ofSeconds(1));
    }

    @Test
    void twoServicesDiscoverEachOtherWithoutDuplicates() throws Exception {
        DeviceInfo alice = DeviceInfo.create("Alice", 50001);
        DeviceInfo bob = DeviceInfo.create("Bob", 50002);
        TestListener aliceHears = new TestListener();
        TestListener bobHears = new TestListener();

        try (DiscoveryService aliceService = new DiscoveryService(alice, config);
             DiscoveryService bobService = new DiscoveryService(bob, config)) {
            aliceService.addListener(aliceHears);
            bobService.addListener(bobHears);
            aliceService.start();
            bobService.start();

            assertTrue(aliceHears.joined.await(5, TimeUnit.SECONDS), "Alice never found Bob");
            assertTrue(bobHears.joined.await(5, TimeUnit.SECONDS), "Bob never found Alice");

            Thread.sleep(500); // let several more announcements arrive (interval is 100 ms)

            assertEquals(1, aliceService.getDevices().size());
            assertEquals(bob, aliceService.getDevices().get(0).info());
            assertEquals(1, bobService.getDevices().size());
            assertEquals(alice, bobService.getDevices().get(0).info());
            assertEquals(1, aliceHears.joinCount.get(), "Bob must be reported only once");
        }
    }

    @Test
    void goodbyeIsDetectedQuickly() throws Exception {
        TestListener aliceHears = new TestListener();

        try (DiscoveryService aliceService = new DiscoveryService(DeviceInfo.create("Alice", 50001), config);
             DiscoveryService bobService = new DiscoveryService(DeviceInfo.create("Bob", 50002), config)) {
            aliceService.addListener(aliceHears);
            aliceService.start();
            bobService.start();
            assertTrue(aliceHears.joined.await(5, TimeUnit.SECONDS), "Alice never found Bob");

            bobService.close();

            assertTrue(aliceHears.left.await(5, TimeUnit.SECONDS), "Alice never noticed Bob leaving");
            assertEquals(LeaveReason.GOODBYE, aliceHears.leaveReason.get());
        }
    }

    @Test
    void aServiceDoesNotDiscoverItself() throws Exception {
        try (DiscoveryService service = new DiscoveryService(DeviceInfo.create("Alone", 50001), config)) {
            service.start();

            Thread.sleep(600); // its own announcements are looped back; they must be ignored

            assertTrue(service.getDevices().isEmpty());
        }
    }

    /** Records events and lets the test wait for them. */
    private static final class TestListener implements DeviceListener {
        final CountDownLatch joined = new CountDownLatch(1);
        final CountDownLatch left = new CountDownLatch(1);
        final AtomicInteger joinCount = new AtomicInteger();
        final AtomicReference<LeaveReason> leaveReason = new AtomicReference<>();

        @Override
        public void deviceJoined(DiscoveredDevice device) {
            joinCount.incrementAndGet();
            joined.countDown();
        }

        @Override
        public void deviceUpdated(DiscoveredDevice device) {
        }

        @Override
        public void deviceLeft(DiscoveredDevice device, LeaveReason reason) {
            leaveReason.set(reason);
            left.countDown();
        }
    }

    @Test
    void aHiddenServiceIsNotDiscoveredButStillSeesOthers() throws Exception {
        TestListener aliceHears = new TestListener();
        TestListener bobHears = new TestListener();

        try (DiscoveryService alice = new DiscoveryService(DeviceInfo.create("Alice", 50001), config);
             DiscoveryService bob = new DiscoveryService(DeviceInfo.create("Bob", 50002), config)) {

            alice.addListener(aliceHears);
            bob.addListener(bobHears);

            alice.setAnnouncing(false);
            alice.start();
            bob.start();

            assertTrue(aliceHears.joined.await(5, TimeUnit.SECONDS),
                    "a hidden service still sees others");

            Thread.sleep(600);

            assertTrue(bob.getDevices().isEmpty(),
                    "Bob must not see the hidden Alice");

            alice.setAnnouncing(true);

            assertTrue(bobHears.joined.await(5, TimeUnit.SECONDS),
                    "Bob sees Alice once she is visible again");
        }
    }
}
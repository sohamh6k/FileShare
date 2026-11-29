package com.fileshare.discovery;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Announces this device on the local network and keeps a live list of the others.
 * <p>
 * Two background threads do the work:
 * <ul>
 *   <li>a receiver thread that blocks on the multicast socket and feeds the {@link DeviceRegistry};</li>
 *   <li>a scheduler thread that sends an announcement every interval and removes silent devices.</li>
 * </ul>
 * Usage: create, add listeners, {@link #start()}, and finally {@link #close()}.
 * This class knows nothing about file transfers.
 */
public final class DiscoveryService implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(DiscoveryService.class.getName());
    private static final int RECEIVE_BUFFER_SIZE = 1024;

    private final DeviceInfo self;
    private final DiscoveryConfig config;
    private final DeviceRegistry registry;
    private final InetSocketAddress groupAddress;
    private final Object sendLock = new Object();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean announcing = true;

    // Assigned in start(), before the background threads are created.
    private List<NetworkInterface> joinedInterfaces = List.of();
    private MulticastSocket receiveSocket;
    private MulticastSocket sendSocket;
    private Thread receiverThread;
    private ScheduledExecutorService scheduler;

    public DiscoveryService(DeviceInfo self, DiscoveryConfig config) {
        this.self = Objects.requireNonNull(self, "self");
        this.config = Objects.requireNonNull(config, "config");
        this.registry = new DeviceRegistry(config.deviceTimeout());
        this.groupAddress = new InetSocketAddress(config.group(), config.port());
    }

    public void addListener(DeviceListener listener) {
        registry.addListener(listener);
    }

    public void removeListener(DeviceListener listener) {
        registry.removeListener(listener);
    }

    /** A snapshot of the devices currently known (never includes this device). */
    public List<DiscoveredDevice> getDevices() {
        return registry.getDevices();
    }

    public void setAnnouncing(boolean enabled) {
        synchronized (sendLock) {
            boolean wasAnnouncing = announcing;
            announcing = enabled;

            if (wasAnnouncing && !enabled && sendSocket != null && !closed.get()) {
                send(DiscoveryMessage.Type.GOODBYE);
            }
        }
    }

    /**
     * Opens the sockets and starts announcing and listening.
     *
     * @throws DiscoveryException if there is no usable network interface or the sockets cannot be opened
     */
    public void start() throws DiscoveryException {
        if (closed.get() || !started.compareAndSet(false, true)) {
            throw new IllegalStateException("The discovery service can only be started once.");
        }

        try {
            openSockets();
        } catch (DiscoveryException e) {
            close();
            throw e;
        }

        receiverThread = Thread.ofPlatform()
                .name("fileshare-discovery-receiver")
                .daemon()
                .start(this::receiveLoop);

        scheduler = Executors.newSingleThreadScheduledExecutor(task ->
                Thread.ofPlatform().name("fileshare-discovery-announcer").daemon().unstarted(task));
        scheduler.scheduleAtFixedRate(this::announceAndSweep,
                0, config.announceInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Says goodbye to the network and releases all resources. Safe to call more than once. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }

        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                scheduler.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (sendSocket != null) {
            if (announcing) {
                send(DiscoveryMessage.Type.GOODBYE);
            }
            sendSocket.close();
        }
        if (receiveSocket != null) {
            receiveSocket.close(); // makes the blocked receive() in the receiver thread fail and exit
        }
        if (receiverThread != null) {
            try {
                receiverThread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---------- setup ----------

    private void openSockets() throws DiscoveryException {
        try {
            List<NetworkInterface> candidates = findMulticastInterfaces();
            if (candidates.isEmpty()) {
                throw new DiscoveryException("No active network interface with multicast support was found. "
                        + "Connect to a network and try again.");
            }

            // Receiving: bind to the discovery port and join the group on every interface.
            // SO_REUSEADDR lets several FileShare instances on one computer share the port.
            receiveSocket = new MulticastSocket((SocketAddress) null);
            receiveSocket.setReuseAddress(true);
            receiveSocket.bind(new InetSocketAddress(config.port()));

            List<NetworkInterface> joined = new ArrayList<>();
            for (NetworkInterface networkInterface : candidates) {
                try {
                    receiveSocket.joinGroup(groupAddress, networkInterface);
                    joined.add(networkInterface);
                } catch (IOException e) {
                    LOGGER.log(System.Logger.Level.WARNING, "Could not join the discovery group on "
                            + networkInterface.getDisplayName() + ": " + e.getMessage());
                }
            }
            if (joined.isEmpty()) {
                throw new DiscoveryException("Could not join the discovery group on any network interface.");
            }
            joinedInterfaces = joined;

            // Sending: a separate socket on an ephemeral port. The outgoing interface is
            // chosen per packet, so announcements leave through every network we are on.
            sendSocket = new MulticastSocket();
        } catch (IOException e) {
            throw new DiscoveryException("Could not open the discovery sockets: " + e.getMessage(), e);
        }
    }

    /** Interfaces that are up, support multicast, are not loopback or virtual, and have an IPv4 address. */
    static List<NetworkInterface> findMulticastInterfaces() throws SocketException {
        List<NetworkInterface> result = new ArrayList<>();
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        if (all == null) {
            return result; // no interfaces at all
        }
        for (NetworkInterface networkInterface : Collections.list(all)) {
            if (networkInterface.isUp()
                    && networkInterface.supportsMulticast()
                    && !networkInterface.isLoopback()
                    && !networkInterface.isVirtual()
                    && networkInterface.inetAddresses().anyMatch(a -> a instanceof Inet4Address)) {
                result.add(networkInterface);
            }
        }
        return result;
    }

    // ---------- sending ----------

    private void announceAndSweep() {
        try {
            synchronized (sendLock) {
                if (announcing) {
                    send(DiscoveryMessage.Type.ANNOUNCE);
                }
            }
            registry.removeExpired();
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.ERROR, "Discovery announcement failed", e);
        }
    }

    private void send(DiscoveryMessage.Type type) {
        byte[] data = new DiscoveryMessage(type, self).encode();
        DatagramPacket packet = new DatagramPacket(data, data.length, groupAddress);

        synchronized (sendLock) {
            for (NetworkInterface networkInterface : joinedInterfaces) {
                try {
                    sendSocket.setNetworkInterface(networkInterface);
                    sendSocket.send(packet);
                } catch (IOException e) {
                    // Interfaces can go down at any time; keep trying the others.
                    LOGGER.log(System.Logger.Level.DEBUG,
                            "Could not send on " + networkInterface.getDisplayName() + ": " + e.getMessage());
                }
            }
        }
    }

    // ---------- receiving ----------

    private void receiveLoop() {
        byte[] buffer = new byte[RECEIVE_BUFFER_SIZE];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

        while (!closed.get()) {
            try {
                packet.setLength(buffer.length);
                receiveSocket.receive(packet);
            } catch (IOException e) {
                if (!closed.get()) {
                    LOGGER.log(System.Logger.Level.WARNING, "Discovery receiver stopped: " + e.getMessage());
                }
                return;
            }
            handlePacket(packet);
        }
    }

    private void handlePacket(DatagramPacket packet) {
        DiscoveryMessage.decode(packet.getData(), packet.getLength()).ifPresent(message -> {
            if (message.device().id().equals(self.id())) {
                return; // our own announcement, looped back to us
            }
            switch (message.type()) {
                case ANNOUNCE -> registry.deviceSeen(new DiscoveredDevice(message.device(), packet.getAddress()));
                case GOODBYE -> registry.deviceLeft(message.device().id(), LeaveReason.GOODBYE);
            }
        });
    }
}
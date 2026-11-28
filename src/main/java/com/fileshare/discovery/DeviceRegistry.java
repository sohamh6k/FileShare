package com.fileshare.discovery;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Thread-safe list of the devices currently on the network, keyed by device ID.
 * Keying by ID is what prevents duplicates: the same device seen twice (or via
 * two network interfaces) is still one entry.
 * <p>
 * Listeners are always called <em>outside</em> the internal lock, so a listener
 * may safely call back into the registry.
 */
public final class DeviceRegistry {

    private record Entry(DiscoveredDevice device, long lastSeenNanos) {
    }

    private static final System.Logger LOGGER = System.getLogger(DeviceRegistry.class.getName());

    private final Map<UUID, Entry> entries = new HashMap<>();
    private final List<DeviceListener> listeners = new CopyOnWriteArrayList<>();
    private final long timeoutNanos;
    private final LongSupplier nanoClock;

    public DeviceRegistry(Duration timeout) {
        this(timeout, System::nanoTime);
    }

    /** Package-private so tests can supply a fake clock instead of waiting in real time. */
    DeviceRegistry(Duration timeout, LongSupplier nanoClock) {
        this.timeoutNanos = timeout.toNanos();
        this.nanoClock = nanoClock;
    }

    public void addListener(DeviceListener listener) {
        listeners.add(listener);
    }

    public void removeListener(DeviceListener listener) {
        listeners.remove(listener);
    }

    /** Records that a device just announced itself. */
    public void deviceSeen(DiscoveredDevice device) {
        long now = nanoClock.getAsLong();
        Entry previous;
        synchronized (entries) {
            previous = entries.put(device.id(), new Entry(device, now));
        }

        if (previous == null) {
            fire(listener -> listener.deviceJoined(device));
        } else if (!previous.device().info().equals(device.info())) {
            // Name or port changed. A changed IP address alone is NOT reported:
            // multi-homed devices legitimately appear from several addresses.
            fire(listener -> listener.deviceUpdated(device));
        }
    }

    /** Removes a device that said goodbye. Unknown IDs are ignored. */
    public void deviceLeft(UUID id, LeaveReason reason) {
        Entry removed;
        synchronized (entries) {
            removed = entries.remove(id);
        }
        if (removed != null) {
            fire(listener -> listener.deviceLeft(removed.device(), reason));
        }
    }

    /** Removes every device that has been silent for longer than the timeout. */
    public void removeExpired() {
        long now = nanoClock.getAsLong();
        List<DiscoveredDevice> expired = new ArrayList<>();
        synchronized (entries) {
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext()) {
                Entry entry = iterator.next();
                if (now - entry.lastSeenNanos() > timeoutNanos) {
                    iterator.remove();
                    expired.add(entry.device());
                }
            }
        }
        for (DiscoveredDevice device : expired) {
            fire(listener -> listener.deviceLeft(device, LeaveReason.TIMEOUT));
        }
    }

    /** A snapshot of the current devices, sorted by name. */
    public List<DiscoveredDevice> getDevices() {
        List<DiscoveredDevice> devices = new ArrayList<>();
        synchronized (entries) {
            for (Entry entry : entries.values()) {
                devices.add(entry.device());
            }
        }
        devices.sort(Comparator.comparing(DiscoveredDevice::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(DiscoveredDevice::id));
        return devices;
    }

    private void fire(Consumer<DeviceListener> event) {
        for (DeviceListener listener : listeners) {
            try {
                event.accept(listener);
            } catch (RuntimeException e) {
                // A faulty listener must not break discovery for everyone else.
                LOGGER.log(System.Logger.Level.WARNING, "A discovery listener failed", e);
            }
        }
    }
}
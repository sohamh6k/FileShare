package com.fileshare.discovery;

/**
 * Receives discovery events.
 * <p>
 * Methods are called on background discovery threads, never on the thread that
 * created the service. A future JavaFX UI must hand the data over to the UI
 * thread (Platform.runLater) before touching any controls.
 */
public interface DeviceListener {

    /** A device appeared for the first time. */
    void deviceJoined(DiscoveredDevice device);

    /** A known device changed its name or transfer port. */
    void deviceUpdated(DiscoveredDevice device);

    /** A device is no longer available. */
    void deviceLeft(DiscoveredDevice device, LeaveReason reason);
}
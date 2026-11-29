package com.fileshare.gui;

import com.fileshare.discovery.DeviceInfo;
import com.fileshare.discovery.DeviceListener;
import com.fileshare.discovery.DiscoveredDevice;
import com.fileshare.discovery.DiscoveryConfig;
import com.fileshare.discovery.DiscoveryException;
import com.fileshare.discovery.DiscoveryService;
import com.fileshare.discovery.LeaveReason;
import com.fileshare.transfer.FileReceiver;
import com.fileshare.transfer.IncomingTransferRequest;
import com.fileshare.transfer.TransferException;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.control.Dialog;
import javafx.stage.Stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Everything the screens share: settings, the device list, the transfer lists and the two
 * backend services (receiver and discovery). Network work runs on background threads.
 */
public final class AppContext {

    public enum StatusLevel { OK, WARNING, ERROR }

    public static final int DEFAULT_PORT = 50505;

    private final Stage stage;
    private final HostServices hostServices;
    private final int port;
    private final UUID deviceId = UUID.randomUUID(); // new on every run; stable IDs come with authentication
    private final AppSettings settings = new AppSettings();
    private final ThemeManager theme = new ThemeManager(settings);
    private final TransferManager transfers = new TransferManager(this);
    private final ObservableList<DeviceItem> devices = FXCollections.observableArrayList();
    private final ObjectProperty<DeviceItem> selectedDevice = new SimpleObjectProperty<>();
    private final StringProperty statusText = new SimpleStringProperty("Starting…");
    private final ObjectProperty<StatusLevel> statusLevel = new SimpleObjectProperty<>(StatusLevel.WARNING);

    private final Object lifecycle = new Object();
    private FileReceiver receiver;        // guarded by lifecycle
    private DiscoveryService discovery;   // guarded by lifecycle
    private boolean shutDown;             // guarded by lifecycle
    private volatile String receiverError;
    private volatile String discoveryError;

    public AppContext(Stage stage, HostServices hostServices, int port) {
        this.stage = stage;
        this.hostServices = hostServices;
        this.port = port;
        // The discoverability toggle takes effect immediately (off the FX thread).
        settings.discoverableProperty().addListener((obs, was, visible) ->
                Thread.ofVirtual().start(() -> {
                    synchronized (lifecycle) {
                        if (discovery != null) {
                            discovery.setAnnouncing(visible);
                        }
                    }
                    Platform.runLater(this::refreshStatus);
                }));
    }

    // ---------- accessors ----------

    public Stage stage() {
        return stage;
    }

    public int port() {
        return port;
    }

    public UUID deviceId() {
        return deviceId;
    }

    public AppSettings settings() {
        return settings;
    }

    public ThemeManager theme() {
        return theme;
    }

    public TransferManager transfers() {
        return transfers;
    }

    public ObservableList<DeviceItem> devices() {
        return devices;
    }

    public ObjectProperty<DeviceItem> selectedDevice() {
        return selectedDevice;
    }

    public StringProperty statusText() {
        return statusText;
    }

    public ObjectProperty<StatusLevel> statusLevel() {
        return statusLevel;
    }

    public void applyStartupOptions(String deviceName, String downloads) {
        if (deviceName != null) {
            settings.setDeviceName(deviceName);
        }
        if (downloads != null) {
            settings.setDownloadDirectory(Path.of(downloads));
        }
    }

    // ---------- services ----------

    /** (Re)starts the receiver and discovery on a background thread, then runs {@code afterOnFx} on the FX thread. */
    public void startServicesAsync(Runnable afterOnFx) {
        Thread.ofVirtual().name("fileshare-services").start(() -> {
            synchronized (lifecycle) {
                if (shutDown) {
                    return;
                }
                stopServices();
                startReceiver();
                startDiscovery();
            }
            Platform.runLater(() -> {
                devices.removeIf(device -> !device.isManual()); // discovered devices reappear within seconds
                refreshStatus();
                afterOnFx.run();
            });
        });
    }

    private void startReceiver() {
        receiverError = null;
        try {
            receiver = new FileReceiver(port, settings.downloadDirectory(), settings.receiverConfig(),
                    this::handleRequest, transfers::onReceiveProgress);
            receiver.start();
        } catch (TransferException e) {
            receiver = null;
            receiverError = e.getMessage();
        }
    }

    private void startDiscovery() {
        discoveryError = null;
        if (receiver == null) {
            discoveryError = "not announcing because the receiver is not running";
            return;
        }
        try {
            DeviceInfo self = new DeviceInfo(deviceId, settings.deviceName(), receiver.getLocalPort());
            DiscoveryService service = new DiscoveryService(self, DiscoveryConfig.defaults());
            service.addListener(new GuiDeviceListener());
            service.setAnnouncing(settings.isDiscoverable());
            service.start();
            discovery = service;
        } catch (DiscoveryException e) {
            discoveryError = e.getMessage();
        }
    }

    private void stopServices() {
        if (discovery != null) {
            discovery.close(); // sends GOODBYE
            discovery = null;
        }
        if (receiver != null) {
            try {
                receiver.close(); // aborts running transfers and deletes their partial data
            } catch (TransferException e) {
                System.err.println("Error: " + e.getMessage());
            }
            receiver = null;
        }
    }

    /** Called when the window closes. Safe to call more than once. */
    public void shutdown() {
        transfers.shutdown();
        synchronized (lifecycle) {
            if (shutDown) {
                return;
            }
            shutDown = true;
            stopServices();
        }
    }

    /** Receiver callback: shows the dialog on the FX thread and returns a future for the answer. */
    private CompletableFuture<Boolean> handleRequest(IncomingTransferRequest request) {
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        Platform.runLater(() -> IncomingRequestDialog.show(this, request, decision));
        return decision;
    }

    public void cancelIncoming(UUID transferId) {
        synchronized (lifecycle) {
            if (receiver != null) {
                receiver.cancelTransfer(transferId);
            }
        }
    }

    // ---------- devices ----------

    public void addManualDevice(int manualPort) {
        for (DeviceItem existing : devices) {
            if (existing.isManual() && existing.port() == manualPort) {
                selectedDevice.set(existing);
                return;
            }
        }
        DeviceItem item = DeviceItem.manual(manualPort);
        devices.add(item);
        selectedDevice.set(item);
    }

    private void upsert(DeviceItem item) { // FX thread
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).equals(item)) {
                devices.set(i, item);
                if (item.equals(selectedDevice.get())) {
                    selectedDevice.set(item);
                }
                return;
            }
        }
        devices.add(item);
    }

    private void remove(UUID id) { // FX thread
        devices.removeIf(device -> !device.isManual() && device.id().equals(id));
        DeviceItem selected = selectedDevice.get();
        if (selected != null && !devices.contains(selected)) {
            selectedDevice.set(null);
        }
    }

    /** Discovery events arrive on discovery threads and are forwarded to the FX thread. */
    private final class GuiDeviceListener implements DeviceListener {
        @Override
        public void deviceJoined(DiscoveredDevice device) {
            DeviceItem item = DeviceItem.from(device);
            Platform.runLater(() -> upsert(item));
        }

        @Override
        public void deviceUpdated(DiscoveredDevice device) {
            DeviceItem item = DeviceItem.from(device);
            Platform.runLater(() -> upsert(item));
        }

        @Override
        public void deviceLeft(DiscoveredDevice device, LeaveReason reason) {
            Platform.runLater(() -> remove(device.id()));
        }
    }

    // ---------- status, dialogs, helpers ----------

    private void refreshStatus() {
        String receiverText = receiverError != null
                ? "Receiver stopped: " + receiverError
                : "Receiver ready on 127.0.0.1:" + port + " (this computer only)";
        String discoveryText = discoveryError != null
                ? "Discovery unavailable: " + discoveryError
                : settings.isDiscoverable() ? "Discovery on" : "Discovery on · hidden from others";
        statusText.set(receiverText + "\n" + discoveryText);
        statusLevel.set(receiverError != null ? StatusLevel.ERROR
                : discoveryError != null ? StatusLevel.WARNING : StatusLevel.OK);
    }

    /** Shows a modal dialog styled with the current theme. */
    public <T> Optional<T> showModal(Dialog<T> dialog) {
        dialog.initOwner(stage);
        theme.register(dialog.getDialogPane());
        try {
            return dialog.showAndWait();
        } finally {
            theme.unregister(dialog.getDialogPane());
        }
    }

    /** Opens a folder in the system file manager. Files are never opened. */
    public void openFolderOf(Path saved) {
        if (saved == null) {
            return;
        }
        Path folder = Files.isDirectory(saved) ? saved : saved.getParent();
        if (folder != null) {
            hostServices.showDocument(folder.toUri().toString());
        }
    }
}
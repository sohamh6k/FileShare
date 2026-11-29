package com.fileshare.gui;

import com.fileshare.discovery.DeviceInfo;
import com.fileshare.discovery.DiscoveredDevice;
import com.fileshare.transfer.ReceiverConfig;
import com.fileshare.transfer.TransferProgress;
import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.transfer.TransferProgress.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiModelTest {

    // ---------- LocalHost ----------

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "LOCALHOST", "127.0.0.1", "127.12.3.4"})
    void localhostTextIsAccepted(String text) {
        assertTrue(LocalHost.isLocalhostText(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "192.168.1.5", "example.com", "127.0.0.1.evil.com", "::1", "127.0.0",
            "127.0.0.256", " 127.0.0.1"})
    void everythingElseIsRejected(String text) {
        assertFalse(LocalHost.isLocalhostText(text));
    }

    @Test
    void loopbackIsThisComputerButADocumentationAddressIsNot() {
        assertTrue(LocalHost.isThisComputer(InetAddress.getLoopbackAddress()));
        assertFalse(LocalHost.isThisComputer(InetAddress.ofLiteral("203.0.113.7")));
    }

    // ---------- DeviceItem ----------

    @Test
    void devicesOnThisComputerAreSendableThroughLoopbackOnly() {
        DeviceItem item = DeviceItem.from(new DiscoveredDevice(
                DeviceInfo.create("Bob", 50506), InetAddress.getLoopbackAddress()));

        assertTrue(item.canSend());
        assertEquals("127.0.0.1", item.sendHost());
        assertEquals(50506, item.port());
    }

    @Test
    void remoteDevicesAreListedButNeverSendable() {
        DeviceItem item = DeviceItem.from(new DiscoveredDevice(
                DeviceInfo.create("Carol", 50505), InetAddress.ofLiteral("203.0.113.7")));

        assertFalse(item.canSend());
        assertTrue(item.statusText().contains("not available yet"));
        assertTrue(item.statusText().contains("unverified"));
    }

    @Test
    void manualDevicesAreLocalOnly() {
        DeviceItem item = DeviceItem.manual(50505);

        assertTrue(item.isManual());
        assertTrue(item.canSend());
        assertEquals("127.0.0.1", item.address());
    }

    // ---------- AppSettings ----------

    @Test
    void defaultSettingsMatchTheBackendDefaults() {
        assertEquals(ReceiverConfig.defaults(), new AppSettings().receiverConfig());
        assertTrue(new AppSettings().isDiscoverable());
        assertTrue(new AppSettings().downloadDirectory().endsWith(Path.of("Downloads", "FileShare")));
    }

    @Test
    void invalidSettingsAreRejectedAndNothingChanges() {
        AppSettings settings = new AppSettings();
        String originalName = settings.deviceName();
        Path directory = Path.of("x");

        assertThrows(IllegalArgumentException.class, () -> settings.update("New name", directory, 0, 100, 10));
        assertThrows(IllegalArgumentException.class, () -> settings.update("New name", directory, 60, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> settings.update("New name", directory, 60, 100, 0));
        assertThrows(IllegalArgumentException.class, () -> settings.update("  ", directory, 60, 100, 10));

        assertEquals(originalName, settings.deviceName());
    }

    @Test
    void validSettingsAreAppliedTogether() {
        AppSettings settings = new AppSettings();
        settings.update("Laptop", Path.of("dl"), 30, 500, 20);

        assertEquals("Laptop", settings.deviceName());
        assertEquals(Duration.ofSeconds(30), settings.receiverConfig().requestTimeout());
        assertEquals(500L * 1024 * 1024, settings.receiverConfig().maxFileSizeBytes());
        assertEquals(20, settings.receiverConfig().maxFileCount());
    }

    // ---------- TransferRow ----------

    private static TransferProgress progress(Direction direction, State state, long done, long total,
                                             double speed, String message) {
        return new TransferProgress(UUID.randomUUID(), direction, "a.bin", state, done, total, speed,
                Optional.of(Duration.ofSeconds(5)), message, Optional.of(Path.of("saved", "a.bin")));
    }

    @Test
    void aSendWaitingForTheReceiverShowsAnIndeterminateBar() {
        TransferRow row = new TransferRow(Direction.SEND, "a.bin");
        row.apply(progress(Direction.SEND, State.ACTIVE, 0, 1000, 0, ""));

        assertEquals(TransferRow.State.ACTIVE, row.getState());
        assertEquals(-1, row.progressProperty().get());
        assertTrue(row.getDetail().contains("Waiting"));
    }

    @Test
    void activeProgressShowsPercentAndSpeed() {
        TransferRow row = new TransferRow(Direction.RECEIVE, "a.bin");
        row.apply(progress(Direction.RECEIVE, State.ACTIVE, 500, 1000, 2048, ""));

        assertEquals(0.5, row.progressProperty().get(), 0.001);
        assertTrue(row.getDetail().contains("50%"));
        assertTrue(row.getDetail().contains("2.0 KB/s"));
        assertTrue(row.getDetail().contains("ETA 5s"));
    }

    @Test
    void completionFinishesTheRowOnceAndKeepsTheSavedPath() {
        TransferRow row = new TransferRow(Direction.RECEIVE, "a.bin");
        AtomicInteger finished = new AtomicInteger();
        row.setOnFinished(r -> finished.incrementAndGet());

        row.apply(progress(Direction.RECEIVE, State.COMPLETED, 1000, 1000, 100, ""));
        row.apply(progress(Direction.RECEIVE, State.ACTIVE, 10, 1000, 100, "")); // late update: ignored

        assertEquals(TransferRow.State.COMPLETED, row.getState());
        assertEquals(1.0, row.progressProperty().get());
        assertEquals(Path.of("saved", "a.bin"), row.getSavedPath());
        assertEquals(1, finished.get());
    }

    @Test
    void failuresShowTheMessage() {
        TransferRow row = new TransferRow(Direction.SEND, "a.bin");
        row.apply(progress(Direction.SEND, State.FAILED, 10, 1000, 0, "The receiver declined the transfer."));

        assertEquals(TransferRow.State.FAILED, row.getState());
        assertEquals("Failed: The receiver declined the transfer.", row.getDetail());
    }

    @Test
    void aFailureAfterCancelRequestIsShownAsCancelled() {
        TransferRow row = new TransferRow(Direction.RECEIVE, "a.bin");
        List<String> calls = new ArrayList<>();
        row.setCanceller(() -> calls.add("cancel"));
        row.apply(progress(Direction.RECEIVE, State.ACTIVE, 10, 1000, 10, ""));

        row.requestCancel();
        row.apply(progress(Direction.RECEIVE, State.FAILED, 10, 1000, 0, "Socket closed"));

        assertEquals(List.of("cancel"), calls);
        assertEquals(TransferRow.State.CANCELLED, row.getState());
        assertEquals("Cancelled", row.getDetail());
    }

    @Test
    void cancellingAQueuedSendFinishesItLocally() {
        TransferRow row = new TransferRow(Direction.SEND, "a.bin");
        row.markCancelledLocally();

        assertEquals(TransferRow.State.CANCELLED, row.getState());
        assertTrue(row.isFinished());
    }
}
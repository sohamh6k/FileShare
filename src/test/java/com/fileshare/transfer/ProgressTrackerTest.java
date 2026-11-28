package com.fileshare.transfer;

import com.fileshare.transfer.TransferProgress.Direction;
import com.fileshare.transfer.TransferProgress.State;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgressTrackerTest {

    private static final long SECOND = 1_000_000_000L;

    private final AtomicLong clock = new AtomicLong();
    private final List<TransferProgress> events = new ArrayList<>();

    private ProgressTracker tracker(long totalBytes) {
        return new ProgressTracker(Direction.RECEIVE, "file.bin", totalBytes, events::add, clock::get);
    }

    private TransferProgress last() {
        return events.get(events.size() - 1);
    }

    @Test
    void startEmitsAnInitialActiveEvent() {
        tracker(1000).start();

        assertEquals(1, events.size());
        assertEquals(State.ACTIVE, last().state());
        assertEquals(0, last().percent());
        assertTrue(last().remaining().isEmpty()); // speed not known yet
    }

    @Test
    void updatesAreThrottled() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();

        for (int i = 0; i < 10; i++) {
            clock.addAndGet(5_000_000L); // 5 ms each, 50 ms in total
            tracker.add(10);
        }
        assertEquals(1, events.size());

        clock.addAndGet(60_000_000L); // now more than 100 ms since the last event
        tracker.add(10);
        assertEquals(2, events.size());
        assertEquals(110, last().transferredBytes());
    }

    @Test
    void calculatesPercentSpeedAndRemainingTime() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();

        clock.addAndGet(SECOND);
        tracker.add(500);

        assertEquals(50, last().percent());
        assertEquals(500.0, last().bytesPerSecond(), 0.001);
        assertEquals(Optional.of(Duration.ofSeconds(1)), last().remaining());
    }

    @Test
    void percentIsRoundedDown() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();
        clock.addAndGet(SECOND);
        tracker.add(999);

        assertEquals(99, last().percent());
    }

    @Test
    void completionReportsFullProgressAndAverageSpeed() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();
        clock.addAndGet(2 * SECOND);
        tracker.add(1000);
        tracker.complete(Path.of("file.bin"));

        assertEquals(State.COMPLETED, last().state());
        assertEquals(100, last().percent());
        assertEquals(500.0, last().bytesPerSecond(), 0.001);
        assertEquals(Optional.of(Duration.ZERO), last().remaining());
        assertEquals(Optional.of(Path.of("file.bin")), last().localFile());
    }

    @Test
    void emptyFileCompletesAt100Percent() {
        ProgressTracker tracker = tracker(0);
        tracker.start();
        tracker.complete(Path.of("empty.txt"));

        assertEquals(100, last().percent());
    }

    @Test
    void failureIsReportedOnceAndLaterEventsAreIgnored() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();
        tracker.fail(new RuntimeException("disk full"));
        int eventCount = events.size();

        tracker.complete(Path.of("file.bin"));
        tracker.fail(new RuntimeException("again"));
        tracker.add(10);

        assertEquals(eventCount, events.size());
        assertEquals(State.FAILED, last().state());
        assertEquals("disk full", last().message());
    }

    @Test
    void aFailingListenerDoesNotBreakTheTransfer() {
        ProgressTracker tracker = new ProgressTracker(Direction.SEND, "f", 10,
                progress -> {
                    throw new IllegalStateException("UI bug");
                }, clock::get);

        assertDoesNotThrow(tracker::start);
        assertDoesNotThrow(() -> tracker.add(5));
        assertDoesNotThrow(() -> tracker.complete(Path.of("f")));
    }

    @Test
    void waitingBeforeTheTransferBeginsDoesNotAffectAverageSpeed() {
        ProgressTracker tracker = tracker(1000);
        tracker.start();
        clock.addAndGet(30 * SECOND);   // the user takes 30 s to accept
        tracker.beginTransfer();
        clock.addAndGet(2 * SECOND);
        tracker.add(1000);
        tracker.complete(Path.of("file.bin"));

        assertEquals(500.0, last().bytesPerSecond(), 0.001);
    }
}
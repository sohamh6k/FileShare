package com.fileshare.transfer;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TransferModelTest {

    @Test
    void defaultConfigurationIsValid() {
        ReceiverConfig config = ReceiverConfig.defaults();
        assertEquals(Duration.ofSeconds(60), config.requestTimeout());
        assertEquals(8, config.maxConcurrentTransfers());
    }

    @Test
    void rejectsInvalidConfiguration() {
        ReceiverConfig defaults = ReceiverConfig.defaults();
        assertThrows(IllegalArgumentException.class, () -> defaults.withRequestTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> defaults.withRequestTimeout(Duration.ofSeconds(121)));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMaxFileSizeBytes(0));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMinFreeSpaceBytes(-1));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMaxConcurrentTransfers(0));
        assertThrows(IllegalArgumentException.class, () -> defaults.withMaxConcurrentTransfers(65));
    }

    @Test
    void senderNameIsTrimmedAndValidated() {
        assertEquals("Alice", new SenderInfo(UUID.randomUUID(), "  Alice ").displayName());
        assertThrows(IllegalArgumentException.class, () -> new SenderInfo(UUID.randomUUID(), "  "));
        assertThrows(IllegalArgumentException.class,
                () -> new SenderInfo(UUID.randomUUID(), "x".repeat(SenderInfo.MAX_NAME_LENGTH + 1)));
        assertThrows(IllegalArgumentException.class, () -> new SenderInfo(UUID.randomUUID(), "Eve\u202Elive"));
    }
}
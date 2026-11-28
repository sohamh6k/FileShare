package com.fileshare.discovery;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeviceInfoTest {

    @Test
    void trimsSurroundingWhitespace() {
        assertEquals("Alice", DeviceInfo.create("  Alice  ", 50505).displayName());
    }

    @Test
    void eachCreatedDeviceGetsADifferentId() {
        assertNotEquals(DeviceInfo.create("A", 1).id(), DeviceInfo.create("A", 1).id());
    }

    @Test
    void rejectsBlankName() {
        assertThrows(IllegalArgumentException.class, () -> DeviceInfo.create("   ", 50505));
    }

    @Test
    void rejectsTooLongName() {
        assertThrows(IllegalArgumentException.class,
                () -> DeviceInfo.create("x".repeat(DeviceInfo.MAX_NAME_LENGTH + 1), 50505));
    }

    @Test
    void rejectsControlAndDirectionOverrideCharacters() {
        assertThrows(IllegalArgumentException.class, () -> DeviceInfo.create("Bad\nName", 50505));
        assertThrows(IllegalArgumentException.class, () -> DeviceInfo.create("Bad\u202EName", 50505));
    }

    @Test
    void rejectsInvalidPorts() {
        assertThrows(IllegalArgumentException.class, () -> new DeviceInfo(UUID.randomUUID(), "A", 0));
        assertThrows(IllegalArgumentException.class, () -> new DeviceInfo(UUID.randomUUID(), "A", 65536));
    }
}
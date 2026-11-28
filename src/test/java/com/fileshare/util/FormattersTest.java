package com.fileshare.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FormattersTest {

    @Test
    void formatsByteSizes() {
        assertEquals("0 B", Formatters.bytes(0));
        assertEquals("1023 B", Formatters.bytes(1023));
        assertEquals("1.5 KB", Formatters.bytes(1536));
        assertEquals("1.0 MB", Formatters.bytes(1024 * 1024));
        assertEquals("2.5 GB", Formatters.bytes((long) (2.5 * 1024 * 1024 * 1024)));
    }

    @Test
    void formatsSpeed() {
        assertEquals("2.0 MB/s", Formatters.speed(2 * 1024 * 1024));
    }

    @Test
    void formatsDurations() {
        assertEquals("45s", Formatters.duration(Duration.ofSeconds(45)));
        assertEquals("2m 5s", Formatters.duration(Duration.ofSeconds(125)));
        assertEquals("1h 1m", Formatters.duration(Duration.ofSeconds(3700)));
    }
}
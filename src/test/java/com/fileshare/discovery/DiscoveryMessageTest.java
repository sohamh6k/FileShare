package com.fileshare.discovery;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryMessageTest {

    private final DeviceInfo device = DeviceInfo.create("Alice's Laptop", 50505);

    @Test
    void announceSurvivesRoundTrip() {
        DiscoveryMessage original = new DiscoveryMessage(DiscoveryMessage.Type.ANNOUNCE, device);
        byte[] data = original.encode();

        assertEquals(Optional.of(original), DiscoveryMessage.decode(data, data.length));
    }

    @Test
    void goodbyeSurvivesRoundTrip() {
        DiscoveryMessage original = new DiscoveryMessage(DiscoveryMessage.Type.GOODBYE, device);
        byte[] data = original.encode();

        assertEquals(Optional.of(original), DiscoveryMessage.decode(data, data.length));
    }

    @Test
    void ignoresWrongMagicNumber() {
        byte[] data = validMessage();
        data[0] ^= 0xFF;
        assertTrue(DiscoveryMessage.decode(data, data.length).isEmpty());
    }

    @Test
    void ignoresUnsupportedVersion() {
        byte[] data = validMessage();
        data[4] = 99; // version byte
        assertTrue(DiscoveryMessage.decode(data, data.length).isEmpty());
    }

    @Test
    void ignoresUnknownMessageType() {
        byte[] data = validMessage();
        data[5] = 99; // type byte
        assertTrue(DiscoveryMessage.decode(data, data.length).isEmpty());
    }

    @Test
    void ignoresTruncatedMessage() {
        byte[] data = validMessage();
        assertTrue(DiscoveryMessage.decode(data, data.length - 1).isEmpty());
    }

    @Test
    void ignoresTrailingBytes() {
        byte[] data = Arrays.copyOf(validMessage(), validMessage().length + 1);
        assertTrue(DiscoveryMessage.decode(data, data.length).isEmpty());
    }

    @Test
    void ignoresRandomGarbage() {
        byte[] garbage = new byte[100];
        new Random(1).nextBytes(garbage);
        assertTrue(DiscoveryMessage.decode(garbage, garbage.length).isEmpty());
    }

    @Test
    void ignoresMessageWithInvalidName() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(DiscoveryMessage.MAGIC);
            out.writeByte(DiscoveryMessage.VERSION);
            out.writeByte(DiscoveryMessage.Type.ANNOUNCE.code());
            UUID id = UUID.randomUUID();
            out.writeLong(id.getMostSignificantBits());
            out.writeLong(id.getLeastSignificantBits());
            out.writeUTF("bad\u0007name"); // contains a control character
            out.writeShort(50505);
        }
        byte[] data = bytes.toByteArray();

        assertTrue(DiscoveryMessage.decode(data, data.length).isEmpty());
    }

    private byte[] validMessage() {
        return new DiscoveryMessage(DiscoveryMessage.Type.ANNOUNCE, device).encode();
    }
}
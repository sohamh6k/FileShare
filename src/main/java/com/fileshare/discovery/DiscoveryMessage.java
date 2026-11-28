package com.fileshare.discovery;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.UUID;

/**
 * One discovery datagram. Layout (big-endian):
 * <pre>
 *   int    magic    0x46534449 ("FSDI")
 *   byte   version  1
 *   byte   type     1 = ANNOUNCE, 2 = GOODBYE
 *   long   id (most significant bits)
 *   long   id (least significant bits)
 *   UTF    display name
 *   short  transfer port (unsigned)
 * </pre>
 * Datagrams come from the network and cannot be trusted, so {@link #decode}
 * never throws: anything malformed simply yields an empty result.
 */
record DiscoveryMessage(Type type, DeviceInfo device) {

    static final int MAGIC = 0x46534449;
    static final int VERSION = 1;

    enum Type {
        ANNOUNCE(1),
        GOODBYE(2);

        private final int code;

        Type(int code) {
            this.code = code;
        }

        int code() {
            return code;
        }

        static Type fromCode(int code) {
            for (Type type : values()) {
                if (type.code == code) {
                    return type;
                }
            }
            throw new IllegalArgumentException("Unknown message type: " + code);
        }
    }

    byte[] encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeByte(VERSION);
            out.writeByte(type.code());
            out.writeLong(device.id().getMostSignificantBits());
            out.writeLong(device.id().getLeastSignificantBits());
            out.writeUTF(device.displayName());
            out.writeShort(device.transferPort());
        } catch (IOException e) {
            throw new UncheckedIOException(e); // cannot happen when writing to memory
        }
        return bytes.toByteArray();
    }

    /** Parses the first {@code length} bytes of {@code data}; empty if they are not a valid message. */
    static Optional<DiscoveryMessage> decode(byte[] data, int length) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data, 0, length))) {
            if (in.readInt() != MAGIC) {
                return Optional.empty();
            }
            if (in.readUnsignedByte() != VERSION) {
                return Optional.empty();
            }
            Type type = Type.fromCode(in.readUnsignedByte());
            UUID id = new UUID(in.readLong(), in.readLong());
            String name = in.readUTF();
            int port = in.readUnsignedShort();
            if (in.available() > 0) {
                return Optional.empty(); // unexpected trailing bytes
            }
            return Optional.of(new DiscoveryMessage(type, new DeviceInfo(id, name, port)));
        } catch (IOException | IllegalArgumentException e) {
            // Truncated data, unknown type, invalid name or port: ignore the packet.
            return Optional.empty();
        }
    }
}
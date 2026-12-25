package weft.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** Random values of all kinds, read by both. */
class NbtInputTest {

    private static final String[] WORDS = {"palette", "Name", "minecraft:stone", "", "\u0000", "\uD55C\uAD6D\uC5B4", "caf\u00E9", "minecraft:deepslate_redstone_ore", "Aa", "BB"};

    @Test
    void readsWhatTheOtherReads() throws IOException {
        for (long seed = 0; seed < 300; ++seed) {
            final SplittableRandom random = new SplittableRandom(seed);
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            final DataOutputStream out = new DataOutputStream(bytes);
            final int count = random.nextInt(6000);
            final int[] kinds = random.ints(count, 0, 9).toArray();
            for (final int kind : kinds) {
                switch (kind) {
                    case 0 -> out.writeByte(random.nextInt());
                    case 1 -> out.writeShort(random.nextInt());
                    case 2 -> out.writeInt(random.nextInt());
                    case 3 -> out.writeLong(random.nextLong());
                    case 4 -> out.writeDouble(random.nextDouble());
                    case 5 -> {
                        final byte[] some = new byte[random.nextInt(random.nextInt(30) == 0 ? 20_000 : 50)];
                        random.nextBytes(some);
                        out.writeInt(some.length);
                        out.write(some);
                    }
                    case 6 -> out.writeUTF(random.nextInt(50) == 0 ? "x".repeat(random.nextInt(20_000)) : "name" + random.nextInt(9000));
                    default -> out.writeUTF(WORDS[random.nextInt(WORDS.length)]);
                }
            }
            final DataInputStream expected = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
            final InputStream slow = new ByteArrayInputStream(bytes.toByteArray()) {
                @Override
                public synchronized int read(final byte[] to, final int offset, final int length) {
                    return super.read(to, offset, length < 2 ? length : 1 + random.nextInt(length)); // as an unpacker does
                }
            };
            final NbtInput input = new NbtInput(slow);
            for (final int kind : kinds) {
                switch (kind) {
                    case 0 -> assertEquals(expected.readByte(), input.readByte());
                    case 1 -> assertEquals(expected.readUnsignedShort(), input.readUnsignedShort());
                    case 2 -> assertEquals(expected.readInt(), input.readInt());
                    case 3 -> assertEquals(expected.readLong(), input.readLong());
                    case 4 -> assertEquals(expected.readDouble(), input.readDouble());
                    case 5 -> {
                        final byte[] some = new byte[expected.readInt()];
                        final byte[] same = new byte[input.readInt()];
                        if (random.nextInt(4) == 0) {
                            assertEquals(some.length, expected.skipBytes(some.length));
                            assertEquals(same.length, input.skipBytes(same.length));
                        } else {
                            expected.readFully(some);
                            input.readFully(same);
                            assertArrayEquals(some, same);
                        }
                    }
                    default -> assertEquals(expected.readUTF(), input.readUTF());
                }
            }
            assertThrows(EOFException.class, input::readByte);
            assertThrows(EOFException.class, input::readUTF);
        }
        assertThrows(EOFException.class, () -> new NbtInput(new ByteArrayInputStream(new byte[] {0, 9, 65})).readUTF());
    }
}

package weft.world;

import com.velocitypowered.natives.compression.VelocityCompressor;
import com.velocitypowered.natives.util.Natives;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UTFDataFormatException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.zip.DataFormatException;
import weft.Switch;

/**
 * Packs chunks for the region files with libdeflate, which the server has on board for its network packets, instead of Java's zlib. The result is the same format, which every
 * program reads, and unpacks to the same bytes; at the same level it is about as small and takes less than half of the time. Where the library does not exist (Windows),
 * Java's zlib and its level stay.
 */
public final class SavePack {

    static final Switch SWITCH = Switch.of("savepack", true);
    private static final boolean NATIVE = SWITCH.enabled() && Natives.compress.getLoadedVariant().startsWith("libdeflate");
    private static final int LEVEL = level();
    private static final int KEEP = 4 << 20;
    private static final ThreadLocal<SavePack> MINE = ThreadLocal.withInitial(SavePack::new);

    private final VelocityCompressor compressor = Natives.compress.get().create(LEVEL); // lives as long as the worker threads, which is as long as the server
    private byte[] raw = new byte[1 << 18];
    private ByteBuf in = Unpooled.directBuffer(1 << 18);
    private ByteBuf out = Unpooled.directBuffer(1 << 16);
    private boolean used;

    private SavePack() {
    }

    /**
     * The packing level: -Dweft.savepack.level, else compression-level of paper-global.yml (which Paper itself only uses for the network), else 1. Paper's files have
     * level 6; level 1 makes them about a tenth larger and is much faster. What is in them is the same.
     */
    private static int level() {
        final io.papermc.paper.configuration.GlobalConfiguration paper = io.papermc.paper.configuration.GlobalConfiguration.get(); // null in tests
        final int level = Integer.getInteger("weft.savepack.level", paper == null ? 1 : paper.misc.compressionLevel.or(1));
        return level < 1 || level > 12 ? 6 : level; // -1 is the usual level; 0 would not pack at all
    }

    /** A stream that packs everything at once when it is closed, or null if this is not possible. */
    public static OutputStream open(final OutputStream target) {
        if (!NATIVE || !SWITCH.on()) {
            return null;
        }
        final SavePack mine = MINE.get();
        if (mine.used) {
            return null;
        }
        mine.used = true;
        return mine.new Collector(target);
    }

    /** The stream of a region file around a collector. A tag is written into the array of the collector without passing through the layers in between, see NbtIo. */
    public static final class Stream extends DataOutputStream {

        private final Collector collector;

        private Stream(final Collector collector) {
            super(collector);
            this.collector = collector;
        }

        /** Where to write directly, or null. {@link #size()} does not count what is written there; nobody asks for it. */
        public Collector direct() {
            return SaveSections.SWITCH.on() ? this.collector : null;
        }
    }

    public static DataOutputStream stream(final OutputStream packer) {
        return packer instanceof Collector collector ? new Stream(collector) : new DataOutputStream(packer);
    }

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);

    public final class Collector extends OutputStream implements DataOutput {

        private final OutputStream target;
        private int size;
        private boolean closed;

        private Collector(final OutputStream target) {
            this.target = target;
        }

        private void grow(final int needed) {
            SavePack.this.raw = java.util.Arrays.copyOf(SavePack.this.raw, Math.max(needed, SavePack.this.raw.length * 2));
        }

        private byte[] room(final int length) {
            if (this.size + length > SavePack.this.raw.length) {
                this.grow(Math.addExact(this.size, length));
            }
            return SavePack.this.raw;
        }

        @Override
        public void write(final byte[] from) {
            this.write(from, 0, from.length);
        }

        @Override
        public void writeBoolean(final boolean value) {
            this.write(value ? 1 : 0);
        }

        @Override
        public void writeByte(final int value) {
            this.write(value);
        }

        @Override
        public void writeShort(final int value) {
            final byte[] raw = this.room(2);
            raw[this.size] = (byte) (value >>> 8);
            raw[this.size + 1] = (byte) value;
            this.size += 2;
        }

        @Override
        public void writeChar(final int value) {
            this.writeShort(value);
        }

        @Override
        public void writeInt(final int value) {
            INT.set(this.room(4), this.size, value);
            this.size += 4;
        }

        @Override
        public void writeLong(final long value) {
            LONG.set(this.room(8), this.size, value);
            this.size += 8;
        }

        public void writeLongs(final long[] values) {
            final byte[] raw = this.room(Math.multiplyExact(values.length, 8));
            int at = this.size;
            for (final long value : values) {
                LONG.set(raw, at, value);
                at += 8;
            }
            this.size = at;
        }

        @Override
        public void writeFloat(final float value) {
            this.writeInt(Float.floatToIntBits(value));
        }

        @Override
        public void writeDouble(final double value) {
            this.writeLong(Double.doubleToLongBits(value));
        }

        @Override
        public void writeBytes(final String value) {
            for (int i = 0; i < value.length(); ++i) {
                this.write(value.charAt(i));
            }
        }

        @Override
        public void writeChars(final String value) {
            for (int i = 0; i < value.length(); ++i) {
                this.writeShort(value.charAt(i));
            }
        }

        /** As {@link DataOutputStream#writeUTF}; nothing is written if the text is too long. */
        @Override
        public void writeUTF(final String value) throws IOException {
            final int length = value.length();
            if (length > 65535) {
                throw new UTFDataFormatException("encoded string (" + length + " characters) too long");
            }
            final byte[] raw = this.room(2 + 3 * length);
            final int start = this.size + 2;
            int at = start;
            for (int i = 0; i < length; ++i) {
                final char c = value.charAt(i);
                if (c - 1 < 127 && c != 0) {
                    raw[at++] = (byte) c;
                } else if (c < 0x800) {
                    raw[at++] = (byte) (0xC0 | c >> 6);
                    raw[at++] = (byte) (0x80 | c & 0x3F);
                } else {
                    raw[at++] = (byte) (0xE0 | c >> 12);
                    raw[at++] = (byte) (0x80 | c >> 6 & 0x3F);
                    raw[at++] = (byte) (0x80 | c & 0x3F);
                }
            }
            if (at - start > 65535) {
                throw new UTFDataFormatException("encoded string (" + (at - start) + " bytes) too long");
            }
            raw[start - 2] = (byte) (at - start >>> 8);
            raw[start - 1] = (byte) (at - start);
            this.size = at;
        }

        @Override
        public void write(final int value) {
            if (this.size == SavePack.this.raw.length) {
                this.grow(this.size + 1);
            }
            SavePack.this.raw[this.size++] = (byte) value;
        }

        @Override
        public void write(final byte[] from, final int offset, final int length) {
            if (this.size + length > SavePack.this.raw.length) {
                this.grow(Math.addExact(this.size, length));
            }
            System.arraycopy(from, offset, SavePack.this.raw, this.size, length);
            this.size += length;
        }

        @Override
        public void close() throws IOException {
            if (this.closed) {
                return;
            }
            this.closed = true;
            final SavePack pack = SavePack.this;
            try {
                pack.in.clear().writeBytes(pack.raw, 0, this.size);
                pack.out.clear();
                pack.compressor.deflate(pack.in, pack.out);
                pack.out.readBytes(this.target, pack.out.readableBytes());
            } catch (final DataFormatException ex) {
                throw new IOException(ex);
            } finally {
                if (pack.raw.length > KEEP) {
                    pack.raw = new byte[1 << 18];
                    pack.in.release();
                    pack.in = Unpooled.directBuffer(1 << 18);
                    pack.out.release();
                    pack.out = Unpooled.directBuffer(1 << 16);
                }
                pack.used = false;
                this.target.close();
            }
        }
    }
}

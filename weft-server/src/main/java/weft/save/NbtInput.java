package weft.save;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Reads the same as a {@link DataInputStream}, for the tags of a chunk. Numbers come straight from the buffer, and a name that was read before ("palette", "minecraft:stone") is found again by its
 * bytes instead of being made anew: a chunk has several hundred names and only some dozen different ones.
 */
public final class NbtInput implements DataInput {

    public static final Switch SWITCH = Switch.of("load.names", true);

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    /** Longer ones are texts of players and the like. */
    private static final int LONGEST_NAME = 64;
    private static final int NAMES = 1 << 12;
    /** Each at the place of its hash, the last one stays. Shared by all threads: it does not matter which of two equal ones somebody gets. */
    private static final AtomicReferenceArray<String> KNOWN = new AtomicReferenceArray<>(NAMES);

    private final InputStream in;
    private final byte[] buffer = new byte[8192];
    private int at;
    private int end;

    public NbtInput(final InputStream in) {
        this.in = in;
    }

    /** The tag of a chunk, which the caller closes afterwards. In the verify mode it is read in both ways. */
    public static CompoundTag read(final InputStream in) throws IOException {
        if (!Weft.VERIFY) {
            return NbtIo.read(new NbtInput(in));
        }
        final byte[] all = in.readAllBytes();
        final CompoundTag tag = NbtIo.read(new NbtInput(new ByteArrayInputStream(all)));
        final CompoundTag paper = NbtIo.read(new DataInputStream(new ByteArrayInputStream(all)));
        Verify.check("load.names", tag.equals(paper) || tag.toString().equals(paper.toString()), () -> "another tag"); // the texts, because a number that is none equals nothing
        return tag;
    }

    /** Makes room and reads until so many bytes are there, not more than the buffer has. */
    private void need(final int count) throws IOException {
        if (this.end - this.at < count && !this.has(count)) {
            throw new EOFException();
        }
    }

    private boolean has(final int count) throws IOException {
        final int left = this.end - this.at;
        System.arraycopy(this.buffer, this.at, this.buffer, 0, left);
        this.at = 0;
        this.end = left;
        while (this.end < count) {
            final int read = this.in.read(this.buffer, this.end, this.buffer.length - this.end);
            if (read < 0) {
                return false;
            }
            this.end += read;
        }
        return true;
    }

    @Override
    public void readFully(final byte[] bytes) throws IOException {
        this.readFully(bytes, 0, bytes.length);
    }

    @Override
    public void readFully(final byte[] bytes, final int offset, final int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, bytes.length);
        int done = Math.min(length, this.end - this.at);
        System.arraycopy(this.buffer, this.at, bytes, offset, done);
        this.at += done;
        while (done < length) {
            final int read = this.in.read(bytes, offset + done, length - done);
            if (read < 0) {
                throw new EOFException();
            }
            done += read;
        }
    }

    @Override
    public int skipBytes(final int count) throws IOException {
        int done = Math.max(0, Math.min(count, this.end - this.at));
        this.at += done;
        while (done < count) {
            final long skipped = this.in.skip(count - done);
            if (skipped <= 0L) {
                break;
            }
            done += (int) skipped;
        }
        return done;
    }

    @Override
    public boolean readBoolean() throws IOException {
        return this.readByte() != 0;
    }

    @Override
    public byte readByte() throws IOException {
        this.need(1);
        return this.buffer[this.at++];
    }

    @Override
    public int readUnsignedByte() throws IOException {
        return this.readByte() & 0xFF;
    }

    @Override
    public short readShort() throws IOException {
        this.need(2);
        final short value = (short) SHORT.get(this.buffer, this.at);
        this.at += 2;
        return value;
    }

    @Override
    public int readUnsignedShort() throws IOException {
        return this.readShort() & 0xFFFF;
    }

    @Override
    public char readChar() throws IOException {
        return (char) this.readShort();
    }

    @Override
    public int readInt() throws IOException {
        this.need(4);
        final int value = (int) INT.get(this.buffer, this.at);
        this.at += 4;
        return value;
    }

    @Override
    public long readLong() throws IOException {
        this.need(8);
        final long value = (long) LONG.get(this.buffer, this.at);
        this.at += 8;
        return value;
    }

    @Override
    public float readFloat() throws IOException {
        return Float.intBitsToFloat(this.readInt());
    }

    @Override
    public double readDouble() throws IOException {
        return Double.longBitsToDouble(this.readLong());
    }

    @Override
    public String readLine() {
        throw new UnsupportedOperationException();
    }

    @Override
    public String readUTF() throws IOException {
        this.need(2);
        final int length = (short) SHORT.get(this.buffer, this.at) & 0xFFFF;
        if (length == 0) {
            this.at += 2;
            return "";
        }
        if (length > LONGEST_NAME || this.end - this.at < 2 + length && !this.has(2 + length)) {
            return DataInputStream.readUTF(this); // also says what is wrong with it
        }
        final byte[] buffer = this.buffer;
        final int from = this.at + 2;
        int hash = 0;
        int all = 0;
        for (int i = from; i < from + length; ++i) {
            final byte b = buffer[i];
            hash = hash * 31 + b; // as String does it
            all |= b;
        }
        if (all < 0) {
            return DataInputStream.readUTF(this);
        }
        this.at = from + length;
        final int place = (hash ^ hash >>> 12) & NAMES - 1;
        final String known = KNOWN.getPlain(place);
        if (known != null && known.length() == length && known.hashCode() == hash && isAt(known, buffer, from)) {
            return known;
        }
        @SuppressWarnings("deprecation") final String name = new String(buffer, 0, from, length); // each byte is a character
        KNOWN.setRelease(place, name);
        return name;
    }

    private static boolean isAt(final String name, final byte[] buffer, final int from) {
        for (int i = 0; i < name.length(); ++i) {
            if (name.charAt(i) != buffer[from + i]) {
                return false;
            }
        }
        return true;
    }
}

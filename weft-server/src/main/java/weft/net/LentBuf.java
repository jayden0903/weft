package weft.net;

import io.netty.buffer.AbstractReferenceCountedByteBuf;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.GatheringByteChannel;
import java.nio.channels.ScatteringByteChannel;
import javax.annotation.Nullable;

/**
 * The bytes of one packet for a handler of a plugin. It is a buffer like the one that Netty's encoder makes, but it has no memory of its own as long as nobody writes into it or asks for
 * its address: until then it shows a part of an array that never changes any more. Most handlers only want to know how long a packet is, or which one, and for them no memory
 * has to be found, filled and given back.
 *
 * <p>Whoever keeps it may do so for as long as he likes, as with any buffer. See {@link LoopBytes} for who makes it.</p>
 */
final class LentBuf extends AbstractReferenceCountedByteBuf {

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    private static final int USUAL = 256; // what Netty's encoder begins with

    @Nullable
    private final LoopBytes loop;
    private ByteBufAllocator alloc;
    private byte[] source;
    private int from;
    private int length;
    /** So many bytes in front of it in the array are free and belong to this packet. */
    private int room;
    /** Instead of the array, since somebody has written into it. */
    @Nullable
    private volatile ByteBuf own;

    LentBuf(@Nullable final LoopBytes loop) {
        super(Integer.MAX_VALUE);
        this.loop = loop;
    }

    /** A new packet in here. Nobody else has this object. */
    LentBuf show(final ByteBufAllocator alloc, final byte[] source, final int from, final int length, final int room) {
        this.resetRefCnt();
        this.alloc = alloc;
        this.source = source;
        this.from = from;
        this.length = length;
        this.room = room;
        this.setIndex(0, 0);
        this.markReaderIndex();
        this.markWriterIndex();
        this.setIndex(0, length);
        return this;
    }

    // ---- for the server, which knows what this is

    /** Whether it still says what it said in the beginning. */
    boolean isWhole() {
        return this.own == null && this.readerIndex() == 0 && this.writerIndex() == this.length;
    }

    byte[] source() {
        return this.source;
    }

    int from() {
        return this.from;
    }

    int length() {
        return this.length;
    }

    /**
     * How much room in front of it can be written into. None if somebody else has this buffer too: he may write the same one to another player, on another thread, where something else
     * comes in front of it.
     */
    int roomOfItsOnlyOwner() {
        return this.refCnt() == 1 ? this.room : 0;
    }

    int room() {
        return this.room;
    }

    /** What can be read of any buffer, into an array. */
    static void copy(final ByteBuf bytes, final byte[] into, final int at) {
        if (bytes instanceof final LentBuf lent && lent.own == null) {
            System.arraycopy(lent.source, lent.from + bytes.readerIndex(), into, at, bytes.readableBytes());
        } else {
            bytes.getBytes(bytes.readerIndex(), into, at, bytes.readableBytes());
        }
    }

    @Override
    protected void deallocate() {
        final ByteBuf own = this.own;
        if (own != null) {
            this.own = null;
            own.release();
        }
        this.source = null;
        if (this.loop != null && this.loop.isHere()) {
            this.loop.back(this); // nobody has it until then, and whoever asks is told so
        }
    }

    private ByteBuf own() {
        final ByteBuf own = this.own;
        return own != null ? own : this.makeOwn();
    }

    private synchronized ByteBuf makeOwn() { // two threads may read it at once, and to ask for its address is reading
        ByteBuf own = this.own;
        if (own == null) {
            own = this.alloc.directBuffer(this.capacity(), this.maxCapacity());
            own.setBytes(0, this.source, this.from, this.length);
            this.own = own;
        }
        return own;
    }

    /** Whether these bytes are in the array. What lies behind the packet is not for anybody. */
    private boolean has(final int index, final int bytes) {
        return this.own == null && index + bytes <= this.length;
    }

    // ---- a buffer

    @Override
    public int capacity() {
        final ByteBuf own = this.own;
        return own != null ? own.capacity() : this.length <= USUAL ? USUAL : Integer.highestOneBit(this.length - 1) << 1;
    }

    @Override
    public ByteBuf capacity(final int newCapacity) {
        this.checkNewCapacity(newCapacity);
        this.own().capacity(newCapacity);
        this.trimIndicesToCapacity(newCapacity);
        return this;
    }

    @Override
    public ByteBufAllocator alloc() {
        return this.alloc;
    }

    @Override
    @Deprecated
    public ByteOrder order() {
        return ByteOrder.BIG_ENDIAN;
    }

    @Override
    @Nullable
    public ByteBuf unwrap() {
        return null;
    }

    @Override
    public boolean isDirect() {
        return true;
    }

    @Override
    public boolean isContiguous() {
        return true;
    }

    @Override
    public boolean hasArray() {
        return false;
    }

    @Override
    public byte[] array() {
        throw new UnsupportedOperationException("direct buffer");
    }

    @Override
    public int arrayOffset() {
        throw new UnsupportedOperationException("direct buffer");
    }

    /** Not before it has some: whoever does not need it takes the bytes in another way then, which is cheaper. */
    @Override
    public boolean hasMemoryAddress() {
        final ByteBuf own = this.own;
        return own != null && own.hasMemoryAddress();
    }

    @Override
    public long memoryAddress() {
        this.ensureAccessible();
        return this.own().memoryAddress();
    }

    @Override
    protected byte _getByte(final int index) {
        return this.has(index, 1) ? this.source[this.from + index] : this.own().getByte(index);
    }

    @Override
    protected short _getShort(final int index) {
        return this.has(index, 2) ? (short) SHORT.get(this.source, this.from + index) : this.own().getShort(index);
    }

    @Override
    protected short _getShortLE(final int index) {
        return Short.reverseBytes(this._getShort(index));
    }

    @Override
    protected int _getUnsignedMedium(final int index) {
        return (this._getByte(index) & 0xFF) << 16 | this._getShort(index + 1) & 0xFFFF;
    }

    @Override
    protected int _getUnsignedMediumLE(final int index) {
        return Integer.reverseBytes(this._getUnsignedMedium(index)) >>> 8;
    }

    @Override
    protected int _getInt(final int index) {
        return this.has(index, 4) ? (int) INT.get(this.source, this.from + index) : this.own().getInt(index);
    }

    @Override
    protected int _getIntLE(final int index) {
        return Integer.reverseBytes(this._getInt(index));
    }

    @Override
    protected long _getLong(final int index) {
        return this.has(index, 8) ? (long) LONG.get(this.source, this.from + index) : this.own().getLong(index);
    }

    @Override
    protected long _getLongLE(final int index) {
        return Long.reverseBytes(this._getLong(index));
    }

    @Override
    protected void _setByte(final int index, final int value) {
        this.own().setByte(index, value);
    }

    @Override
    protected void _setShort(final int index, final int value) {
        this.own().setShort(index, value);
    }

    @Override
    protected void _setShortLE(final int index, final int value) {
        this.own().setShortLE(index, value);
    }

    @Override
    protected void _setMedium(final int index, final int value) {
        this.own().setMedium(index, value);
    }

    @Override
    protected void _setMediumLE(final int index, final int value) {
        this.own().setMediumLE(index, value);
    }

    @Override
    protected void _setInt(final int index, final int value) {
        this.own().setInt(index, value);
    }

    @Override
    protected void _setIntLE(final int index, final int value) {
        this.own().setIntLE(index, value);
    }

    @Override
    protected void _setLong(final int index, final long value) {
        this.own().setLong(index, value);
    }

    @Override
    protected void _setLongLE(final int index, final long value) {
        this.own().setLongLE(index, value);
    }

    @Override
    public ByteBuf getBytes(final int index, final ByteBuf into, final int intoIndex, final int length) {
        this.checkDstIndex(index, length, intoIndex, into.capacity());
        if (this.has(index, length)) {
            into.setBytes(intoIndex, this.source, this.from + index, length);
        } else {
            this.own().getBytes(index, into, intoIndex, length);
        }
        return this;
    }

    @Override
    public ByteBuf getBytes(final int index, final byte[] into, final int intoIndex, final int length) {
        this.checkDstIndex(index, length, intoIndex, into.length);
        if (this.has(index, length)) {
            System.arraycopy(this.source, this.from + index, into, intoIndex, length);
        } else {
            this.own().getBytes(index, into, intoIndex, length);
        }
        return this;
    }

    @Override
    public ByteBuf getBytes(final int index, final ByteBuffer into) {
        final int length = into.remaining();
        this.checkIndex(index, length);
        if (this.has(index, length)) {
            into.put(this.source, this.from + index, length);
        } else {
            this.own().getBytes(index, into);
        }
        return this;
    }

    @Override
    public ByteBuf getBytes(final int index, final OutputStream into, final int length) throws IOException {
        this.checkIndex(index, length);
        if (this.has(index, length)) { // the stream gets the array itself only from its own copy
            into.write(java.util.Arrays.copyOfRange(this.source, this.from + index, this.from + index + length));
        } else {
            this.own().getBytes(index, into, length);
        }
        return this;
    }

    @Override
    public int getBytes(final int index, final GatheringByteChannel into, final int length) throws IOException {
        this.checkIndex(index, length);
        return this.own().getBytes(index, into, length);
    }

    @Override
    public int getBytes(final int index, final FileChannel into, final long position, final int length) throws IOException {
        this.checkIndex(index, length);
        return this.own().getBytes(index, into, position, length);
    }

    @Override
    public ByteBuf setBytes(final int index, final ByteBuf from, final int fromIndex, final int length) {
        this.checkSrcIndex(index, length, fromIndex, from.capacity());
        this.own().setBytes(index, from, fromIndex, length);
        return this;
    }

    @Override
    public ByteBuf setBytes(final int index, final byte[] from, final int fromIndex, final int length) {
        this.checkSrcIndex(index, length, fromIndex, from.length);
        this.own().setBytes(index, from, fromIndex, length);
        return this;
    }

    @Override
    public ByteBuf setBytes(final int index, final ByteBuffer from) {
        this.checkIndex(index, from.remaining());
        this.own().setBytes(index, from);
        return this;
    }

    @Override
    public int setBytes(final int index, final InputStream from, final int length) throws IOException {
        this.checkIndex(index, length);
        return this.own().setBytes(index, from, length);
    }

    @Override
    public int setBytes(final int index, final ScatteringByteChannel from, final int length) throws IOException {
        this.checkIndex(index, length);
        return this.own().setBytes(index, from, length);
    }

    @Override
    public int setBytes(final int index, final FileChannel from, final long position, final int length) throws IOException {
        this.checkIndex(index, length);
        return this.own().setBytes(index, from, position, length);
    }

    @Override
    public ByteBuf copy(final int index, final int length) {
        this.checkIndex(index, length);
        return this.alloc.directBuffer(length, this.maxCapacity()).writeBytes(this, index, length);
    }

    @Override
    public int nioBufferCount() {
        return 1;
    }

    @Override
    public ByteBuffer nioBuffer(final int index, final int length) {
        this.checkIndex(index, length);
        return this.own().nioBuffer(index, length);
    }

    @Override
    public ByteBuffer internalNioBuffer(final int index, final int length) {
        this.checkIndex(index, length);
        return this.own().internalNioBuffer(index, length);
    }

    @Override
    public ByteBuffer[] nioBuffers(final int index, final int length) {
        return new ByteBuffer[]{this.nioBuffer(index, length)};
    }
}

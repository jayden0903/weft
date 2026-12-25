package weft.net;

import com.velocitypowered.natives.util.Natives;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Method;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundleDelimiterPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Handlers of plugins that see every packet, and change, keep, drop and add some: they and the player get exactly what they get from Paper's pipeline. */
class SeenPacketsTest {

    private static ProtocolInfo<ClientGamePacketListener> play;
    private static ClientboundBundleDelimiterPacket delimiter;

    @BeforeAll
    static void start() throws Exception {
        SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        TapeConnectionTest.configure();
        play = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY));
        play.bundlerInfo().unbundlePacket(new ClientboundBundlePacket(List.of()), packet -> delimiter = (ClientboundBundleDelimiterPacket) packet); // no other one can be sent
    }

    private static Vec3 vector(final SplittableRandom random) {
        final double size = Math.pow(10.0, random.nextInt(-3, 8));
        return new Vec3(random.nextDouble(-size, size), random.nextDouble(-size, size), random.nextDouble(-size, size));
    }

    private static Packet<? super ClientGamePacketListener> packet(final SplittableRandom random) {
        final int id = random.nextInt(4) == 0 ? random.nextInt() : random.nextInt(1 << random.nextInt(1, 30));
        final BlockPos pos = new BlockPos(random.nextInt(-30_000_000, 30_000_000), random.nextInt(-2048, 2048), random.nextInt(-30_000_000, 30_000_000));
        final short x = (short) random.nextInt(), y = (short) random.nextInt(), z = (short) random.nextInt();
        final byte yaw = (byte) random.nextInt(), pitch = (byte) random.nextInt();
        final boolean ground = random.nextBoolean();
        return switch (random.nextInt(13)) {
            case 0 -> new ClientboundSetEntityMotionPacket(id, vector(random));
            case 1 -> new ClientboundMoveEntityPacket.Pos(id, x, y, z, ground);
            case 2 -> new ClientboundMoveEntityPacket.PosRot(id, x, y, z, yaw, pitch, ground);
            case 3 -> new ClientboundMoveEntityPacket.Rot(id, yaw, pitch, ground);
            case 4 -> new ClientboundEntityPositionSyncPacket(id, new PositionMoveRotation(vector(random), vector(random), random.nextInt() / 1000.0F, random.nextInt() / 1000.0F), ground);
            case 5 -> new ClientboundBlockDestructionPacket(id, pos, random.nextInt(-1, 11));
            case 6 -> new ClientboundBlockUpdatePacket(pos, Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(Block.BLOCK_STATE_REGISTRY.size())));
            case 7 -> new ClientboundHurtAnimationPacket(id, random.nextInt() / 1000.0F);
            case 8 -> delimiter;
            case 9, 10 -> new ClientboundRemoveEntitiesPacket(random.ints(random.nextInt(1, 6)).toArray()); // by its codec
            default -> { // so large that it is compressed
                final int[] ids = new int[random.nextInt(4) == 0 ? random.nextInt(1, 12_000) : random.nextInt(50, 900)];
                Arrays.setAll(ids, i -> random.nextInt(7) * 1000);
                yield new ClientboundRemoveEntitiesPacket(ids);
            }
        };
    }

    /** The fast way to write a packet and its codec say the same. In {@code weft$put} each kind has to know itself. */
    @Test
    void quickBytesAreThoseOfTheCodec() {
        final SplittableRandom random = new SplittableRandom(11L);
        final byte[] out = new byte[QuickBytes.MOST + 8];
        int quick = 0;
        for (int i = 0; i < 200_000; ++i) {
            final Packet<? super ClientGamePacketListener> packet = packet(random);
            final int to = packet.weft$put(out, 4);
            if (to < 0) {
                continue;
            }
            ++quick;
            assertTrue(to - 4 <= QuickBytes.MOST);
            final ByteBuf expected = Unpooled.buffer();
            play.codec().encode(expected, packet);
            assertArrayEquals(ByteBufUtil.getBytes(expected), Arrays.copyOfRange(out, 4, to), packet.toString());
        }
        assertTrue(quick > 100_000, "quick: " + quick);
    }

    /** A handler that does everything a handler may do. Two of them with the same seed do the same as long as they get the same. */
    private static final class Meddler extends ChannelOutboundHandlerAdapter {

        private final String name;
        private final SplittableRandom random;
        private final List<String> seen;
        private final int calm; // of 100 it leaves so many alone
        private final Queue<Object[]> delayed = new ArrayDeque<>();
        private final List<ByteBuf> kept = new ArrayList<>();
        private final List<byte[]> keptBytes = new ArrayList<>();
        private final List<Integer> keptAt = new ArrayList<>();
        private int number;

        Meddler(final String name, final long seed, final List<String> seen, final int calm) {
            this.name = name;
            this.random = new SplittableRandom(seed);
            this.seen = seen;
            this.calm = calm;
        }

        private void later(final ChannelHandlerContext context) {
            for (Object[] one; (one = this.delayed.poll()) != null;) {
                context.write(one[0], (ChannelPromise) one[1]);
            }
        }

        @Override
        public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) {
            final int id = ++this.number;
            if (message instanceof final ByteBuf bytes) {
                this.seen.add(this.name + id + " " + bytes.isDirect() + bytes.isReadOnly() + bytes.isReadable() + bytes.isContiguous() + bytes.readerIndex() + "/" + bytes.refCnt() + "/" + bytes.maxCapacity()
                    + bytes.order() + bytes.nioBufferCount() + " " + ByteBufUtil.hexDump(bytes) + " " + bytes.hashCode());
            } else {
                this.seen.add(this.name + id + " " + message);
            }
            if (this.random.nextInt(100) < this.calm) {
                context.write(message, promise);
                return;
            }
            final int what = this.random.nextInt(16);
            if (what == 0) {
                this.delayed.add(new Object[] {message, promise});
                return;
            }
            if (what == 1) {
                this.later(context);
            }
            if (what == 2) {
                ReferenceCountUtil.release(message);
                promise.trySuccess();
                return;
            }
            if (what == 3 && !promise.isVoid()) {
                promise.addListener(future -> this.seen.add(this.name + id + " done " + future.isSuccess()));
            }
            if (what == 4) {
                promise.cancel(false);
            }
            if (!(message instanceof final ByteBuf bytes)) {
                if (what == 5) {
                    context.write(message);
                } else if (what == 6) {
                    context.write(new ClientboundHurtAnimationPacket(id, 1.0F));
                }
                context.write(message, promise);
                return;
            }
            final int at = bytes.readerIndex() + this.random.nextInt(bytes.readableBytes());
            Object out = bytes;
            switch (what) {
                case 5 -> bytes.setByte(at, this.random.nextInt());
                case 6 -> bytes.writeBytes(new byte[this.random.nextInt(1, 700)]);
                case 7 -> {
                    out = bytes.copy();
                    bytes.release();
                }
                case 8 -> out = bytes.readRetainedSlice(this.random.nextInt(1, bytes.readableBytes() + 1));
                case 9 -> {
                    this.kept.add(bytes.retain());
                    this.keptAt.add(bytes.readerIndex()); // the compressor may move it
                    this.keptBytes.add(ByteBufUtil.getBytes(bytes));
                }
                case 10 -> context.write(Unpooled.wrappedBuffer(new byte[] {1, 2, (byte) id}));
                case 11 -> this.seen.add(ByteBufUtil.hexDump(Unpooled.wrappedBuffer(bytes.nioBuffer())));
                case 12 -> {
                    if (bytes.hasMemoryAddress()) {
                        bytes.memoryAddress();
                    }
                    bytes.internalNioBuffer(bytes.readerIndex(), bytes.readableBytes()).put((byte) 9);
                }
                case 13 -> {
                    final byte first = bytes.readByte();
                    if (!bytes.isReadable()) {
                        bytes.readerIndex(bytes.readerIndex() - 1);
                    }
                    this.seen.add("first " + first);
                }
                case 14 -> out = bytes.retainedDuplicate().writeByte(3);
                default -> {
                }
            }
            if (what == 8 || what == 14) {
                bytes.release();
            }
            if (((ByteBuf) out).isReadable()) {
                context.write(out, promise);
            } else {
                ReferenceCountUtil.release(out);
                promise.trySuccess();
            }
        }

        @Override
        public void flush(final ChannelHandlerContext context) {
            if (this.random.nextInt(4) != 0) {
                this.later(context);
            }
            context.flush();
        }

        void end(final ChannelHandlerContext context) {
            this.later(context);
            for (int i = 0; i < this.kept.size(); ++i) {
                this.seen.add("kept " + Arrays.equals(this.keptBytes.get(i), ByteBufUtil.getBytes(this.kept.get(i), this.keptAt.get(i), this.keptBytes.get(i).length)));
                this.kept.get(i).release();
            }
        }
    }

    private static final class Line implements AutoCloseable {

        private static int numbers;
        private final DefaultEventLoopGroup group = new DefaultEventLoopGroup(1);
        private final Queue<byte[]> arrived = new ConcurrentLinkedQueue<>();
        private final List<Meddler> meddlers = new ArrayList<>();
        private final List<String> seen = new ArrayList<>();
        private final Channel channel;

        Line(final boolean weft, final int where, final int threshold, final long seed, final int calm, final boolean encrypted) throws Exception {
            final LocalAddress address = new LocalAddress("seen-" + ++numbers);
            new ServerBootstrap().group(this.group).channel(LocalServerChannel.class).childHandler(new ChannelInboundHandlerAdapter() {
                @Override
                public boolean isSharable() {
                    return true;
                }

                @Override
                public void channelRead(final ChannelHandlerContext context, final Object message) {
                    Line.this.arrived.add(ByteBufUtil.getBytes((ByteBuf) message));
                    ((ByteBuf) message).release();
                }
            }).bind(address).sync();
            this.channel = new Bootstrap().group(this.group).channel(LocalChannel.class).handler(new ChannelInitializer<>() {
                @Override
                protected void initChannel(final Channel channel) {
                }
            }).connect(address).sync().channel();
            this.channel.config().setAllocator(PooledByteBufAllocator.DEFAULT); // as a socket has it
            this.on(() -> {
                final Varint21LengthFieldPrepender prepender = weft ? create() : new Varint21LengthFieldPrepender();
                final PacketEncoder<ClientGamePacketListener> encoder = new PacketEncoder<>(play);
                encoder.weft$isUsual = weft;
                if ((where & 1) != 0) this.add("raw", seed, calm);
                if (encrypted) this.channel.pipeline().addLast("encrypt", cipher());
                this.channel.pipeline().addLast("prepender", prepender);
                if (threshold >= 0) this.channel.pipeline().addLast("compress", compressor(threshold, weft));
                if ((where & 2) != 0) this.add("out", seed + 1, calm);
                this.channel.pipeline().addLast("encoder", encoder);
                if ((where & 4) != 0) this.add("pkt", seed + 2, calm);
                if (weft) prepender.weft$collector().setPlay(this.channel.pipeline().context(prepender), true);
            });
        }

        private void add(final String name, final long seed, final int calm) {
            final Meddler meddler = new Meddler(name, seed, this.seen, calm);
            this.meddlers.add(meddler);
            this.channel.pipeline().addLast(name, meddler);
        }

        void on(final Runnable what) throws Exception {
            this.group.next().submit(what).get(20, TimeUnit.SECONDS);
        }

        byte[] arrived() throws Exception {
            this.on(() -> {
            });
            this.on(() -> {
            });
            final ByteBuf all = Unpooled.buffer();
            for (byte[] part; (part = this.arrived.poll()) != null;) {
                all.writeBytes(part);
            }
            return ByteBufUtil.getBytes(all);
        }

        @Override
        public void close() {
            this.group.shutdownGracefully(0L, 1L, TimeUnit.SECONDS);
        }
    }

    private static Varint21LengthFieldPrepender create() {
        try {
            final Method create = Varint21LengthFieldPrepender.class.getDeclaredMethod("weft$create");
            create.setAccessible(true);
            return (Varint21LengthFieldPrepender) create.invoke(null);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static CipherEncoder cipher() {
        try {
            return new CipherEncoder(Natives.cipher.get().forEncryption(new SecretKeySpec(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16}, "AES")));
        } catch (final GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    private static CompressionEncoder compressor(final int threshold, final boolean ofServer) {
        final CompressionEncoder compressor = new CompressionEncoder(threshold);
        if (ofServer) {
            try {
                final Method method = CompressionEncoder.class.getDeclaredMethod("weft$ofServer", int.class);
                method.setAccessible(true);
                method.invoke(compressor, -1);
            } catch (final ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        return compressor;
    }

    /** All places a handler can be at, with compression and without. */
    @Test
    void sameForEverybody() throws Exception {
        for (int where = 0; where < 8; ++where) {
            for (final int threshold : new int[] {-1, 256, 0}) {
                for (final int calm : new int[] {100, 60}) {
                    this.compare(where, threshold, calm, 77L * where + threshold + calm, false);
                }
                this.compare(where, threshold, 60, 1000L + where, true);
            }
        }
    }

    private void compare(final int where, final int threshold, final int calm, final long seed, final boolean encrypted) throws Exception {
        final String name = "handlers " + where + ", threshold " + threshold + ", calm " + calm + ", encrypted " + encrypted;
        final SplittableRandom random = new SplittableRandom(seed);
        try (Line weft = new Line(true, where, threshold, seed, calm, encrypted); Line paper = new Line(false, where, threshold, seed, calm, encrypted)) {
            for (int round = 0; round < 40; ++round) {
                final List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
                for (int i = random.nextInt(80); i >= 0; --i) {
                    packets.add(packets.isEmpty() || random.nextInt(8) != 0 ? packet(random) : packets.get(random.nextInt(packets.size())));
                }
                final boolean voids = random.nextInt(5) == 0;
                final byte[][] bytes = new byte[2][];
                final List<List<ChannelFuture>> written = List.of(new ArrayList<>(), new ArrayList<>());
                for (int side = 0; side < 2; ++side) {
                    final Line line = side == 0 ? weft : paper;
                    final List<ChannelFuture> futures = written.get(side);
                    line.on(() -> {
                        for (final Packet<?> packet : packets) {
                            if (voids && calm == 100) {
                                line.channel.write(packet, line.channel.voidPromise());
                            } else {
                                futures.add(line == weft ? line.channel.write(packet, new PacketPromise(line.channel)) : line.channel.write(packet)); // as the server does it
                            }
                        }
                        line.channel.flush();
                    });
                    bytes[side] = line.arrived();
                }
                assertSame(paper.seen, weft.seen, name);
                assertArrayEquals(bytes[1], bytes[0], name);
                for (int i = 0; i < written.get(0).size(); ++i) {
                    assertEquals(written.get(1).get(i).isDone(), written.get(0).get(i).isDone(), name);
                    assertEquals(written.get(1).get(i).isSuccess(), written.get(0).get(i).isSuccess(), name);
                    if (calm == 100 && !written.get(1).get(i).isSuccess()) throw new AssertionError(name, written.get(1).get(i).cause());
                }
                paper.seen.clear();
                weft.seen.clear();
            }
            for (final Line line : calm < 100 ? List.<Line>of() : List.of(weft, paper)) { // the socket gets one piece
                line.on(() -> {
                    line.channel.write(new ClientboundHurtAnimationPacket(1, 1.0F));
                    line.channel.write(new ClientboundHurtAnimationPacket(2, 1.0F));
                    assertEquals(line == weft, line.channel.unsafe().outboundBuffer().totalPendingWriteBytes() == 0L, name);
                    line.channel.flush();
                });
            }
            for (final Line line : List.of(weft, paper)) {
                line.on(() -> {
                    for (int i = line.meddlers.size() - 1; i >= 0; --i) {
                        line.meddlers.get(i).end(line.channel.pipeline().context(line.meddlers.get(i)));
                    }
                    line.channel.flush();
                });
            }
            assertArrayEquals(paper.arrived(), weft.arrived(), name);
            assertSame(paper.seen, weft.seen, name);
            assertTrue(weft.seen.stream().noneMatch("kept false"::equals), name);
        }
    }

    private static void assertSame(final List<String> paper, final List<String> weft, final String name) {
        for (int i = 0; i < Math.min(paper.size(), weft.size()); ++i) {
            assertEquals(shortened(paper.get(i)), shortened(weft.get(i)), name + ", line " + i + " after " + shortened(i == 0 ? "" : paper.get(i - 1)));
            assertEquals(paper.get(i), weft.get(i), name);
        }
        assertEquals(paper.size(), weft.size(), name);
    }

    private static String shortened(final String line) {
        return line.length() < 200 ? line : line.substring(0, 160) + "..." + line.substring(line.length() - 30);
    }

    /** Handlers come and go between two packets of the same tick. One next to the socket comes after a flush: what was written before that it would get in one piece. */
    @Test
    void handlersComeAndGo() throws Exception {
        for (int seed = 0; seed < 120; ++seed) {
            final int threshold = seed % 3 == 0 ? -1 : seed % 3 == 1 ? 256 : 0;
            final int calm = seed % 5 == 0 ? 100 : 70;
            final String name = "seed " + seed;
            try (Line weft = new Line(true, seed % 8, threshold, seed, calm, seed % 4 == 0); Line paper = new Line(false, seed % 8, threshold, seed, calm, seed % 4 == 0)) {
                for (int round = 0; round < 12; ++round) {
                    final long steps = seed * 1000L + round;
                    final List<Packet<?>> packets = new ArrayList<>();
                    for (int i = 0; i < 60; ++i) {
                        packets.add(packet(new SplittableRandom(steps * 100L + i)));
                    }
                    for (final Line line : List.of(weft, paper)) {
                        line.on(() -> comeAndGo(line, new SplittableRandom(steps), packets, threshold >= 0, calm));
                    }
                    for (final Line line : List.of(paper, weft)) { // a slice counts for itself in Paper, and together with the whole buffer here
                        line.seen.replaceAll(one -> one.replaceFirst("^(new\\d+-\\d+ (?:true|false){4}\\d+)/\\d+/", "$1/"));
                    }
                    if (seed % 4 == 0) { // Paper encrypts the buffer that somebody has kept
                        paper.seen.removeIf(line -> line.startsWith("kept"));
                        weft.seen.removeIf(line -> line.startsWith("kept"));
                    }
                    assertSame(paper.seen, weft.seen, name + ", round " + round);
                    assertArrayEquals(paper.arrived(), weft.arrived(), name + ", round " + round);
                }
            }
        }
    }

    private static void comeAndGo(final Line line, final SplittableRandom random, final List<Packet<?>> packets, final boolean compresses, final int calm) {
        final io.netty.channel.ChannelPipeline pipeline = line.channel.pipeline();
        for (int step = random.nextInt(60); step >= 0; --step) {
            final int what = random.nextInt(20);
            if (what == 0 && line.meddlers.size() < 6) {
                final Meddler meddler = new Meddler("new" + step + "-", random.nextLong(), line.seen, calm);
                switch (random.nextInt(4)) {
                    case 0 -> {
                        pipeline.flush();
                        pipeline.addBefore("prepender", null, meddler);
                    }
                    case 1 -> pipeline.addAfter("prepender", null, meddler);
                    case 2 -> pipeline.addAfter(compresses ? "compress" : "prepender", null, meddler);
                    default -> pipeline.addAfter("encoder", null, meddler);
                }
                line.meddlers.add(meddler);
            } else if (what == 1 && !line.meddlers.isEmpty()) {
                final Meddler meddler = line.meddlers.remove(random.nextInt(line.meddlers.size()));
                meddler.end(pipeline.context(meddler));
                pipeline.remove(meddler);
            } else if (what == 2) {
                pipeline.flush();
            } else {
                line.channel.write(packets.get(step), pipeline.get(Varint21LengthFieldPrepender.class).weft$collector() == null ? line.channel.newPromise() : new PacketPromise(line.channel));
            }
        }
        pipeline.flush();
    }

    /** What was written before the connection closes is told, and nothing stays in memory. */
    @Test
    void closed() throws Exception {
        for (final boolean flushes : new boolean[] {true, false}) {
            for (final boolean weft : new boolean[] {true, false}) {
                try (Line line = new Line(weft, 1, -1, 1L, 100, false)) {
                    final List<ChannelFuture> written = new ArrayList<>();
                    line.on(() -> {
                        written.add(line.channel.write(new ClientboundHurtAnimationPacket(1, 1.0F)));
                        if (flushes) line.channel.flush();
                        written.add(line.channel.write(new ClientboundHurtAnimationPacket(2, 1.0F)));
                        line.channel.close();
                        written.add(line.channel.write(new ClientboundHurtAnimationPacket(3, 1.0F)));
                    });
                    line.arrived();
                    assertEquals(flushes, written.get(0).isSuccess());
                    assertTrue(written.get(1).isDone() && !written.get(1).isSuccess());
                    assertTrue(written.get(2).isDone() && !written.get(2).isSuccess());
                }
            }
        }
    }

    /** Nobody tells a promise without a listener what became of its packet, but whoever asks or waits hears it, on every thread. */
    @Test
    void whoAsksHearsIt() throws Exception {
        for (int where = 0; where < 2; ++where) {
            try (Line line = new Line(true, where, -1, 1L, 100, false)) {
                for (int round = 0; round < 300; ++round) {
                    final PacketPromise[] promises = new PacketPromise[7];
                    final Queue<Integer> told = new ConcurrentLinkedQueue<>();
                    line.on(() -> {
                        for (int i = 0; i < promises.length; ++i) {
                            promises[i] = new PacketPromise(line.channel);
                            line.channel.write(new ClientboundHurtAnimationPacket(i, 1.0F), promises[i]);
                            promises[i].fireExceptionOnFailure();
                        }
                        promises[0].addListener(future -> told.add(0));
                    });
                    assertTrue(!promises[1].isDone() && !promises[1].isSuccess() && promises[1].cause() == null && !promises[1].cancel(false));
                    final Thread waits = new Thread(() -> {
                        promises[2].awaitUninterruptibly();
                        told.add(2);
                    });
                    final Thread waitsLong = new Thread(() -> {
                        if (promises[3].awaitUninterruptibly(10L, TimeUnit.SECONDS)) told.add(3);
                    });
                    waits.start();
                    waitsLong.start();
                    final Thread listens = new Thread(() -> promises[4].addListener(future -> told.add(4)));
                    listens.start();
                    if (round % 3 == 0) Thread.sleep(1L);
                    line.on(line.channel::flush);
                    promises[5].sync().get();
                    promises[6].addListener(future -> told.add(6));
                    for (final Thread thread : List.of(waits, waitsLong, listens)) {
                        thread.join(5_000L);
                        assertTrue(!thread.isAlive());
                    }
                    line.arrived();
                    assertEquals(List.of(0, 2, 3, 4, 6), told.stream().sorted().toList());
                    for (final PacketPromise promise : promises) {
                        assertTrue(promise.isDone() && promise.isSuccess() && !promise.isCancelled() && !promise.trySuccess() && !promise.tryFailure(new RuntimeException()));
                    }
                }
            }
        }
    }

    /** Every packet that does not arrive is one exception in the pipeline, as with a listener for each. */
    @Test
    void everyLostPacketIsReported() throws Exception {
        for (int where = 0; where < 2; ++where) {
            try (Line line = new Line(true, where, -1, 1L, 100, false)) {
                final List<Throwable> causes = new ArrayList<>();
                final List<PacketPromise> promises = new ArrayList<>();
                line.on(() -> {
                    line.channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                        @Override
                        public void exceptionCaught(final ChannelHandlerContext context, final Throwable cause) {
                            causes.add(cause);
                        }
                    });
                    for (int i = 0; i < 5; ++i) {
                        final PacketPromise promise = new PacketPromise(line.channel);
                        promises.add(promise);
                        line.channel.write(new ClientboundHurtAnimationPacket(i, 1.0F), promise);
                        promise.fireExceptionOnFailure();
                    }
                    line.channel.close();
                });
                line.arrived();
                assertEquals(5, causes.size());
                for (final PacketPromise promise : promises) {
                    assertTrue(promise.isDone() && !promise.isSuccess() && promise.cause() != null);
                }
                assertEquals(5, causes.size());
            }
        }
    }

    /** A plugin writes the same buffer to two players, of whom only one has compression: something else comes in front of the packet for each of them. */
    @Test
    void sameBufferForTwoPlayers() throws Exception {
        final List<byte[]> arrived = new ArrayList<>();
        for (final boolean weft : new boolean[] {true, false}) {
            try (Line compressed = new Line(weft, 0, 256, 1L, 100, false); Line plain = new Line(weft, 1, -1, 1L, 100, false)) {
                final List<Object[]> held = new ArrayList<>();
                final List<ByteBuf> both = new ArrayList<>();
                compressed.on(() -> {
                    compressed.channel.pipeline().addFirst("holds", new ChannelOutboundHandlerAdapter() {
                        @Override
                        public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) {
                            held.add(new Object[] {message, promise});
                        }
                    });
                    compressed.channel.pipeline().addAfter("compress", "both", new ChannelOutboundHandlerAdapter() {
                        @Override
                        public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) {
                            both.add(((ByteBuf) message).retain());
                            context.write(message, promise);
                        }
                    });
                    compressed.channel.write(new ClientboundHurtAnimationPacket(1, 1.0F));
                });
                plain.on(() -> {
                    plain.channel.pipeline().context("encoder").write(both.get(0).readerIndex(0)); // the first player's handlers have read it
                    plain.channel.flush();
                });
                compressed.on(() -> {
                    for (final Object[] one : held) {
                        compressed.channel.pipeline().context("holds").write(one[0], (ChannelPromise) one[1]);
                    }
                    compressed.channel.flush();
                });
                arrived.add(compressed.arrived());
                arrived.add(plain.arrived());
            }
        }
        assertArrayEquals(arrived.get(2), arrived.get(0));
        assertArrayEquals(arrived.get(3), arrived.get(1));
        assertEquals(1, arrived.get(0).length - arrived.get(1).length); // the 0 that says that it is not compressed
    }
}

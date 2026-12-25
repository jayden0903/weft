package weft.net;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Players on one network thread, with real sockets and with handlers as plugins put them between the encoder and the compressor. */
class TapeConnectionTest {

    private static ProtocolInfo<ClientGamePacketListener> play;
    private static NioEventLoopGroup loops;

    @BeforeAll
    static void start() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        configure();
        play = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY));
        System.setProperty("weft.net.loops", "1");
        loops = NetLoops.nio(Thread::new);
        System.clearProperty("weft.net.loops");
        final Field compressed = Tape.class.getDeclaredField("compressed"); // as all players here
        compressed.setAccessible(true);
        compressed.set(null, true);
    }

    /** {@link Connection} asks for the limits in Paper's configuration. */
    static void configure() throws Exception {
        if (GlobalConfiguration.get() == null) {
            final Field instance = GlobalConfiguration.class.getDeclaredField("instance");
            instance.setAccessible(true);
            final GlobalConfiguration configuration = new GlobalConfiguration();
            configuration.misc = configuration.new Misc();
            configuration.packetLimiter = configuration.new PacketLimiter();
            instance.set(null, configuration);
        }
    }

    @AfterAll
    static void stop() {
        loops.shutdownGracefully(0L, 1L, TimeUnit.SECONDS);
    }

    /** A handler that is given the bytes of every packet. */
    private abstract static class Plugin extends ChannelOutboundHandlerAdapter {

        @Override
        public final void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
            this.packet(context, (ByteBuf) message, promise);
        }

        abstract void packet(ChannelHandlerContext context, ByteBuf packet, ChannelPromise promise) throws Exception;
    }

    private static final class PassesOn extends Plugin {
        @Override
        void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
            context.write(packet, promise);
        }
    }

    /** The entity number in a packet of {@link #packet}. */
    private static int number(final ByteBuf packet) {
        return packet.getByte(packet.readerIndex() + 2);
    }

    private static byte kind() {
        final ByteBuf bytes = Unpooled.buffer();
        play.codec().encode(bytes, packet(1));
        return bytes.getByte(0);
    }

    private static ClientboundRemoveEntitiesPacket packet(final int number) {
        return new ClientboundRemoveEntitiesPacket(number);
    }

    private static final class Player implements AutoCloseable {

        final Socket client;
        final Connection connection;
        final TapeConnection tape;

        Player(final Plugin plugin) throws Exception {
            final CompletableFuture<Connection> connected = new CompletableFuture<>();
            final Channel listener = new ServerBootstrap().group(loops).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<>() {
                @Override
                protected void initChannel(final Channel channel) {
                    final Connection connection = new Connection(PacketFlow.SERVERBOUND);
                    channel.pipeline().addLast("timeout", new ReadTimeoutHandler(30));
                    Connection.configureSerialization(channel.pipeline(), PacketFlow.SERVERBOUND, false, null);
                    channel.pipeline().addAfter("prepender", "compress", new CompressionEncoder(256));
                    connection.configurePacketHandler(channel.pipeline());
                    connection.channel = channel;
                    channel.eventLoop().execute(() -> connected.complete(connection));
                }
            }).bind(InetAddress.getLoopbackAddress(), 0).sync().channel();
            final InetSocketAddress address = (InetSocketAddress) listener.localAddress();
            this.client = new Socket(address.getAddress(), address.getPort());
            this.client.setSoTimeout(1000);
            this.connection = connected.get(10, TimeUnit.SECONDS);
            listener.close().sync();
            this.connection.weft$playProtocol = play;
            this.connection.setupOutboundProtocol(play);
            if (plugin != null) {
                this.connection.channel.pipeline().addBefore("encoder", "plugin", plugin);
            }
            this.tape = TapeConnection.of(this.connection);
        }

        /** The entity numbers of the packets that have reached the client. */
        List<Integer> received(final int expected) throws IOException {
            final List<Integer> numbers = new ArrayList<>();
            final DataInputStream in = new DataInputStream(this.client.getInputStream());
            try {
                while (numbers.size() < expected) {
                    final byte[] packet = new byte[in.readUnsignedByte()];
                    in.readFully(packet);
                    assertEquals(4, packet.length); // not compressed, the kind of packet, one entity, its number
                    assertEquals(0, packet[0]);
                    assertEquals(1, packet[2]);
                    numbers.add((int) packet[3]);
                }
            } catch (final SocketTimeoutException | java.io.EOFException e) {
                // that was all
            }
            return numbers;
        }

        @Override
        public void close() throws Exception {
            this.connection.channel.close().sync();
            this.client.close();
        }
    }

    /** Nobody, somebody or everybody gets a packet, as bytes or as an object, with or without a plugin that looks at it: always in the order in which it was sent. */
    @Test
    void theOrderOfManyPackets() throws Exception {
        final SplittableRandom random = new SplittableRandom(7L);
        try (Player plain = new Player(null); Player bytes = new Player(new PassesOn()); Player objects = new Player(null); Player both = new Player(new PassesOn())) {
            final List<Player> players = List.of(plain, bytes, objects, both);
            for (final Player player : List.of(objects, both)) {
                player.connection.channel.pipeline().addBefore("packet_handler", "objects", new ChannelOutboundHandlerAdapter() {
                    @Override
                    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
                        super.write(context, message, promise);
                    }
                });
            }
            final TapeReader reader = plain.tape.reader;
            final Map<Player, List<Integer>> sent = new HashMap<>();
            players.forEach(player -> sent.put(player, new ArrayList<>()));
            for (int round = 0; round < 100; ++round) {
                loops.next().submit(() -> {
                    ++reader.drain;
                    Tape.Segment segment = new Tape.Segment(0L);
                    int at = 0;
                    for (int i = random.nextInt(80); i >= 0; --i) {
                        final int number = random.nextInt(100);
                        final boolean asBytes = random.nextInt(3) != 0;
                        if (random.nextInt(30) == 0) {
                            segment = new Tape.Segment(0L);
                            at = 0;
                        }
                        System.arraycopy(new byte[] {4, 0, kind(), 1, (byte) number}, 0, segment.bytes, at, 5);
                        final SharedPacket packet = new SharedPacket(packet(number));
                        for (final Player player : players) {
                            if (random.nextInt(4) != 0) {
                                sent.get(player).add(number);
                                if (asBytes) {
                                    player.tape.deliver(segment, at, at + 5);
                                } else {
                                    player.tape.deliver(packet);
                                }
                            }
                        }
                        at += 5;
                    }
                    for (final TapeConnection connection : reader.touched) {
                        connection.end();
                    }
                    reader.touched.clear();
                    for (final Player player : players) { // as a task that comes after what was read
                        if (random.nextInt(3) == 0) {
                            sent.get(player).add(101);
                            player.connection.weft$write(player.connection.channel, packet(101));
                        }
                        player.tape.flush();
                    }
                    return null;
                }).get(10, TimeUnit.SECONDS);
            }
            for (final Player player : players) {
                assertEquals(sent.get(player), player.received(sent.get(player).size()));
            }
        }
    }

    /** What the event loop does with a piece of the tape. */
    private static void send(final List<Player> players, final int... numbers) throws Exception {
        send(players, false, numbers);
    }

    /** @param bytes whether the packets are written on the tape as bytes, as those that move somebody are */
    private static void send(final List<Player> players, final boolean bytes, final int... numbers) throws Exception {
        send(players, bytes, false, numbers);
    }

    private static void send(final List<Player> players, final boolean bytes, final boolean news, final int... numbers) throws Exception {
        final TapeReader reader = players.get(0).tape.reader;
        final Tape.Segment segment = new Tape.Segment(0L);
        for (int i = 0; i < numbers.length; ++i) {
            System.arraycopy(new byte[] {4, 0, kind(), 1, (byte) numbers[i]}, 0, segment.bytes, 5 * i, 5);
        }
        loops.next().submit(() -> {
            ++reader.drain;
            for (int i = 0; i < numbers.length; ++i) {
                final SharedPacket packet = new SharedPacket(packet(numbers[i]), false, news);
                for (final Player player : players) {
                    if (bytes) {
                        player.tape.deliver(segment, 5 * i, 5 * i + 5);
                    } else {
                        player.tape.deliver(packet);
                    }
                }
            }
            for (final TapeConnection connection : reader.touched) {
                connection.end();
            }
            reader.touched.clear();
            for (final Player player : players) {
                player.tape.flush();
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    @Test
    void everythingArrives() throws Exception {
        try (Player first = new Player(new PassesOn()); Player second = new Player(null)) {
            send(List.of(first, second), 1, 2, 3);
            send(List.of(second), true, 4, 5);
            send(List.of(first, second), true, 6, 7);
            send(List.of(first, second), 8);
            assertEquals(List.of(1, 2, 3, 6, 7, 8), first.received(6));
            assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8), second.received(8));
        }
    }

    /**
     * A plugin sees a packet for one player and sends something to another one. In Paper that comes after everything which was sent to
     * the other one before that packet, on whichever threads the two are.
     */
    @Test
    void whatAPluginSendsToSomebodyElseComesAfterWhatWasSentBefore() throws Exception {
        for (final BiFunction<Player, Integer, Object> way : List.<BiFunction<Player, Integer, Object>>of(
            (player, number) -> player.connection.channel.writeAndFlush(packet(number)),
            (player, number) -> { player.connection.weft$write(player.connection.channel, packet(number)); return null; }, // what Connection.send does on the network thread
            (player, number) -> player.connection.channel.pipeline().context("encoder").write(player.connection.channel.alloc().buffer().writeByte(kind()).writeByte(1).writeByte(number)))) {
            for (final boolean bytes : new boolean[] {false, true}) {
                for (final boolean looks : new boolean[] {false, true}) { // whether a plugin looks at what the other one gets, too
                    this.sendsToSomebodyElse(way, bytes, looks);
                }
            }
        }
    }

    private void sendsToSomebodyElse(final BiFunction<Player, Integer, Object> way, final boolean bytes, final boolean looks) throws Exception {
        final Player[] other = new Player[1];
        final Plugin plugin = new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                if (number(packet) == 2) {
                    way.apply(other[0], 9);
                }
                context.write(packet, promise);
            }
        };
        try (Player first = new Player(plugin); Player second = new Player(looks ? new PassesOn() : null)) {
            other[0] = second;
            send(List.of(first, second), bytes, 1, 2, 3);
            assertEquals(List.of(1, 2, 3), first.received(3));
            final List<Integer> received = second.received(4);
            assertEquals(4, received.size(), received.toString());
            assertTrue(received.indexOf(1) < received.indexOf(9), received.toString());
            assertEquals(List.of(1, 2, 3), received.stream().filter(number -> number != 9).toList());
        }
    }

    /**
     * A plugin sees a packet for one player and puts a handler into the pipeline of another one. As in Paper the new one sees everything
     * that comes from then on, also if nothing had to be shown to anybody there before.
     */
    @Test
    void whoIsPutIntoSomebodyElsesPipelineMissesNothing() throws Exception {
        assumeTrue(Pass.SWITCH.enabled());
        for (final boolean bytes : new boolean[] {false, true}) {
            final List<Integer> seen = new ArrayList<>();
            final Player[] other = new Player[1];
            final Plugin plugin = new Plugin() {
                @Override
                void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                    if (number(packet) == 2) {
                        other[0].connection.channel.pipeline().addBefore("encoder", "new", new Plugin() {
                            @Override
                            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                                seen.add(number(packet));
                                context.write(packet, promise);
                            }
                        });
                    }
                    context.write(packet, promise);
                }
            };
            try (Player first = new Player(plugin); Player second = new Player(new Watcher())) {
                other[0] = second;
                send(List.of(first, second), bytes, 1, 2, 3, 4);
                assertEquals(List.of(1, 2, 3, 4), first.received(4));
                assertEquals(List.of(1, 2, 3, 4), second.received(4));
                assertTrue(seen.containsAll(List.of(2, 3, 4)), seen.toString()); // one that comes later than in Paper is not lost
            }
        }
    }

    private static final int KIND = 71; // checked by the tests: with another number everything would be given to the plugin

    /** A plugin that is known: it says beforehand what it would do nothing with. */
    /** An anti-cheat that sends a packet of its own as soon as another one has been written. Between two ticks that is at once, in a tick when all are flushed. */
    @Test
    void whatFollowsAWrittenPacketComesDirectlyBehindItBetweenTwoTicks() throws Exception {
        for (final boolean objects : new boolean[] {false, true}) {
            try (Player player = new Player(new Plugin() {
                @Override
                void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                    final int number = number(packet);
                    if (number == 2) {
                        promise.addListener(future -> context.write(context.alloc().buffer().writeByte(0).writeByte(kind()).writeByte(1).writeByte(50).skipBytes(1)));
                    }
                    context.write(packet, promise);
                }
            })) {
                if (objects) {
                    player.connection.channel.pipeline().addBefore("packet_handler", "objects", new ChannelOutboundHandlerAdapter() {
                        @Override
                        public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
                            super.write(context, message, promise);
                        }
                    });
                }
                send(List.of(player), false, true, 1, 2, 3);
                send(List.of(player), 1, 2, 3);
                assertEquals(List.of(1, 2, 50, 3, 1, 2, 3), player.received(7));
                send(List.of(player), 4);
                assertEquals(List.of(50, 4), player.received(2));
            }
        }
    }

    /** The answer to a player's own packet is flushed once, as in Paper, also if it was made between two ticks and a handler waits for it. */
    @Test
    void anAnswerIsFlushedOnce() throws Exception {
        final int[] flushes = {0};
        try (Player player = new Player(new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                promise.addListener(future -> {
                });
                context.write(packet, promise);
            }

            @Override
            public void flush(final ChannelHandlerContext context) throws Exception {
                ++flushes[0];
                super.flush(context);
            }
        })) {
            send(List.of(player), 1);
            assertEquals(List.of(1), player.received(1));
            for (final boolean news : new boolean[] {false, true}) {
                final SharedPacket shared = new SharedPacket(packet(2), true, news);
                final int before = loops.next().submit(() -> flushes[0]).get(10, TimeUnit.SECONDS);
                loops.next().submit(() -> player.tape.reader.deliver(player.tape, shared)).get(10, TimeUnit.SECONDS);
                assertEquals(List.of(2), player.received(1));
                assertEquals(before + 1, loops.next().submit(() -> flushes[0]).get(10, TimeUnit.SECONDS));
            }
        }
    }

    /** A listener that a handler adds to every packet to tidy up after itself is no reason to flush between two ticks, any other one is. */
    @Test
    void whoKeepsBooksIsToldWhenAllAreFlushed() throws Exception {
        final int[] flushes = {0}, told = {0};
        try (Player player = new Player(new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                final PacketPromise own = (PacketPromise) promise;
                own.expectBookkeeping(true);
                promise.addListener(future -> ++told[0]);
                if (number(packet) == 3) {
                    promise.addListener(future -> told[0] += 100);
                }
                own.expectBookkeeping(false);
                context.write(packet, promise);
            }

            @Override
            public void flush(final ChannelHandlerContext context) throws Exception {
                ++flushes[0];
                super.flush(context);
            }
        })) {
            for (final int number : new int[] {1, 2, 3, 4}) {
                final int now = loops.next().submit(() -> {
                    ++player.tape.reader.drain;
                    player.tape.deliver(new SharedPacket(packet(number), true, true));
                    player.tape.end();
                    player.tape.reader.touched.clear();
                    return told[0] * 10 + flushes[0];
                }).get(10, TimeUnit.SECONDS);
                assertEquals(number < 3 ? 0 : 1031, now);
            }
            loops.next().submit(player.tape::flush).get(10, TimeUnit.SECONDS);
            assertEquals(List.of(1, 2, 3, 4), player.received(4));
            assertEquals(104, loops.next().submit(() -> told[0]).get(10, TimeUnit.SECONDS));
        }
    }

    private static class Watcher extends Plugin implements PacketWatcher {

        int answer = IGNORES;
        int seen;
        int missed;
        int own;
        int ownSeen;
        boolean changes;
        boolean writes;
        int late;
        int heard; // of these it has not missed anything
        int told;
        int given;

        @Override
        void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
            if (number(packet) == 110) {
                ++this.ownSeen;
                context.write(packet, promise);
                return;
            }
            ++this.seen;
            if (this.writes && number(packet) % 5 == 0) { // as GrimAC does with its transactions
                ++this.own;
                context.channel().pipeline().write(TapeConnectionTest.packet(110));
            }
            if (this.changes) {
                this.answer = (this.answer + number(packet)) % 4;
            }
            context.write(packet, promise);
        }

        @Override
        public int weft$do(final ChannelHandlerContext context, final int packet, final byte[] bytes, final int from, final int to) {
            assertEquals(3, to - from);
            final int number = bytes[from + 2];
            if (number % 3 == 0 && number != 99) {
                return CANNOT;
            }
            if (this.changes) {
                this.answer = (this.answer + number) % 4;
            }
            if (number == 99) { // sees this one too, as with a handler that is given it
                context.pipeline().addAfter("prepender", "late" + ++this.late, new PassesOn());
                return WROTE;
            }
            if (this.writes && number % 5 == 0) {
                ++this.own;
                context.channel().pipeline().write(TapeConnectionTest.packet(110));
                return WROTE;
            }
            return DONE;
        }

        @Override
        public int weft$give(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
            assertEquals(3, packet.readableBytes());
            final int number = number(packet);
            if (number == 110) { // his own, which he does nothing with
                return DONE;
            }
            ++this.given;
            if (number % 4 == 0) {
                return CANNOT;
            }
            if (this.changes) {
                this.answer = (this.answer + number) % 4;
            }
            if (this.writes && number % 5 == 0) {
                ++this.own;
                context.channel().pipeline().write(TapeConnectionTest.packet(110));
            }
            if (number % 7 == 0) { // wants to know when it has been written
                promise.addListener(future -> this.told += future.isSuccess() ? 1 : 1000);
                ++this.heard;
                return WROTE;
            }
            if (number % 11 == 0) {
                packet.clear().writeByte(KIND).writeByte(1).writeByte(number + 1).setByte(2, number);
                ++this.heard;
                return CHANGED;
            }
            return WROTE;
        }

        @Override
        public int weft$look(final int packet) {
            return packet == KIND ? this.answer : ACTS;
        }

        @Override
        public boolean weft$isHis(final int entity) {
            assertEquals(1, entity); // the first number in the packet
            return this.seen % 2 == 0;
        }

        @Override
        public void weft$missed() {
            ++this.missed;
        }
    }

    /** It may do more than what it inherits says. */
    private static final class MoreThanAWatcher extends Watcher {
    }

    @Test
    void whatNobodyActsOnGoesPast() throws Exception {
        assumeTrue(Pass.SWITCH.enabled());
        final Watcher idle = new Watcher(), busy = new Watcher(), unknown = new MoreThanAWatcher(), beside = new Watcher(), his = new Watcher();
        busy.answer = PacketWatcher.ACTS;
        his.answer = PacketWatcher.ASKS;
        try (Player first = new Player(idle); Player second = new Player(busy); Player third = new Player(unknown); Player fourth = new Player(beside); Player fifth = new Player(his)) {
            fourth.connection.channel.pipeline().addBefore("encoder", "other", new PassesOn()); // sees everything, so everything takes the usual way
            final List<Player> all = List.of(first, second, third, fourth, fifth);
            for (final boolean bytes : new boolean[] {false, true}) {
                send(all, bytes, 1, 2, 3, 4);
            }
            for (final Player player : all) {
                loops.next().submit(() -> player.connection.weft$write(player.connection.channel, packet(5))).get(10, TimeUnit.SECONDS); // on its own
                player.connection.channel.flush();
                assertEquals(List.of(1, 2, 3, 4, 1, 2, 3, 4, 5), player.received(9));
            }
        }
        assertEquals(List.of(0, 9), List.of(idle.seen, idle.missed));
        assertEquals(List.of(9, 0), List.of(busy.seen, busy.missed));
        assertEquals(List.of(9, 0), List.of(unknown.seen, unknown.missed));
        assertEquals(List.of(9, 0), List.of(beside.seen, beside.missed));
        assertEquals(List.of(1, 8), List.of(his.seen, his.missed)); // the first one was his
    }

    /** One that acts on a part, changes its mind with every packet and writes packets of its own: all in Paper's order. */
    @Test
    void theOrderWithPacketsThatGoPast() throws Exception {
        assumeTrue(Pass.SWITCH.enabled());
        final SplittableRandom random = new SplittableRandom(11L);
        final List<Watcher> watchers = new ArrayList<>();
        final List<Player> players = new ArrayList<>();
        final List<List<Integer>> sent = new ArrayList<>();
        try {
            for (int i = 0; i < 5; ++i) {
                final Watcher watcher = new Watcher();
                watcher.changes = i != 0 && i != 4;
                watcher.writes = i != 1;
                watcher.answer = i == 0 ? PacketWatcher.ACTS : i == 4 ? PacketWatcher.DOES : PacketWatcher.IGNORES;
                watchers.add(watcher);
                players.add(new Player(watcher));
                sent.add(new ArrayList<>());
            }
            for (int round = 0; round < 60; ++round) {
                final int[] numbers = random.ints(random.nextInt(1, 40), 0, 100).toArray();
                send(players, random.nextBoolean(), numbers);
                for (final List<Integer> list : sent) {
                    for (final int number : numbers) {
                        list.add(number);
                    }
                }
                for (final Watcher watcher : watchers) { // or one that ignores everything would never change again
                    final int answer = random.nextInt(4);
                    final Player player = players.get(watchers.indexOf(watcher));
                    loops.next().submit(() -> {
                        watcher.answer = watcher.changes ? answer : watcher.answer;
                        for (; watcher.late > 0; --watcher.late) {
                            player.connection.channel.pipeline().remove("late" + watcher.late);
                        }
                    }).get(10, TimeUnit.SECONDS);
                }
            }
            for (int i = 0; i < players.size(); ++i) {
                final Watcher watcher = watchers.get(i);
                final List<Integer> received = players.get(i).received(sent.get(i).size() + watcher.own);
                assertEquals(sent.get(i), received.stream().filter(number -> number != 110).toList());
                assertEquals(watcher.own, received.stream().filter(number -> number == 110).count());
                for (int k = 0; k < received.size(); ++k) {
                    if (received.get(k) == 110) {
                        assertEquals(0, received.get(k + 1) % 5); // right before the packet it was written for
                    }
                }
                assertEquals(received.size(), watcher.seen + watcher.ownSeen + watcher.missed + watcher.heard);
                assertTrue(watcher.told < 1000 && (i != 4 || watcher.told > 10 && watcher.heard > watcher.told), watcher.told + " told, " + watcher.heard + " heard, " + watcher.given + " given");
                assertTrue(i == 0 ? watcher.missed == 0 : watcher.missed > 100 && watcher.seen > 30, watcher.seen + " seen, " + watcher.missed + " missed");
            }
        } finally {
            for (final Player player : players) {
                player.close();
            }
        }
    }

    /** What somebody makes of a packet that he is given: nothing, an error, another one. */
    @Test
    void whatSomebodyIsGiven() throws Exception {
        assumeTrue(Pass.SWITCH.enabled());
        final Watcher watcher = new Watcher() {
            @Override
            public int weft$do(final ChannelHandlerContext context, final int packet, final byte[] bytes, final int from, final int to) {
                return CANNOT;
            }

            @Override
            public int weft$give(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                switch (number(packet)) {
                    case 2 -> packet.clear();
                    case 4 -> packet.setByte(packet.readerIndex() + 2, 40);
                    default -> {
                        return DONE;
                    }
                }
                return CHANGED;
            }
        };
        watcher.answer = PacketWatcher.DOES;
        // an anonymous class is not the one that is known, so it says it itself
        try (Player player = new Player(new Known(watcher))) {
            for (final boolean bytes : new boolean[] {false, true}) {
                send(List.of(player), bytes, 1, 2, 3, 4, 5);
                assertEquals(List.of(1, 3, 40, 5), player.received(4));
            }
            for (int number = 1; number <= 5; ++number) {
                final Packet<?> packet = packet(number);
                loops.next().submit(() -> player.connection.weft$write(player.connection.channel, packet)).get(10, TimeUnit.SECONDS); // on its own
            }
            player.connection.channel.flush();
            assertEquals(List.of(1, 3, 40, 5), player.received(4));
        }
        assertEquals(0, watcher.seen);
    }

    private static final class Known extends Plugin implements PacketWatcher {

        private final Watcher how;

        Known(final Watcher how) {
            this.how = how;
        }

        @Override
        void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
            this.how.packet(context, packet, promise);
        }

        @Override
        public int weft$look(final int packet) {
            return this.how.weft$look(packet);
        }

        @Override
        public boolean weft$isHis(final int entity) {
            return this.how.weft$isHis(entity);
        }

        @Override
        public int weft$give(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
            return this.how.weft$give(context, packet, promise);
        }

        @Override
        public void weft$missed() {
            this.how.weft$missed();
        }
    }

    /** Small, compressed and very large packets, on the tape and alone: the same bytes at the socket whether they go past or through. */
    @Test
    void theSameBytes() throws Exception {
        assumeTrue(Pass.SWITCH.enabled());
        final SplittableRandom random = new SplittableRandom(3L);
        final Watcher past = new Watcher(), through = new Watcher();
        through.answer = PacketWatcher.ACTS;
        try (Player first = new Player(past); Player second = new Player(through)) {
            for (final int size : new int[] {1, 100, 254, 255, 1000, 5000, 60000}) {
                final ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(random.ints(size, 0, Integer.MAX_VALUE).toArray());
                final List<byte[]> received = new ArrayList<>();
                for (final Player player : List.of(first, second)) {
                    loops.next().submit(() -> {
                        ++player.tape.reader.drain;
                        player.tape.deliver(new SharedPacket(packet));
                        player.tape.end();
                        player.tape.reader.touched.clear();
                        player.connection.weft$write(player.connection.channel, packet); // alone
                        player.tape.flush();
                        return null;
                    }).get(10, TimeUnit.SECONDS);
                    final java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
                    player.client.setSoTimeout(200);
                    try {
                        for (int next; (next = player.client.getInputStream().read()) >= 0; ) {
                            all.write(next);
                        }
                    } catch (final SocketTimeoutException e) {
                        // that was all
                    }
                    received.add(all.toByteArray());
                }
                org.junit.jupiter.api.Assertions.assertArrayEquals(received.get(1), received.get(0), "packet with " + size);
            }
        }
        assertEquals(0, through.missed);
        assertTrue(past.missed >= 7 && past.missed + past.seen == 14, past.seen + " seen, " + past.missed + " missed"); // large ones that are shared take the usual way
    }

    /** Numbers of packets and entities, however long, and packets that are cut off. */
    @Test
    void numbersInFront() throws Exception {
        final int[] asked = {0};
        final PacketWatcher watcher = new PacketWatcher() {
            @Override
            public int weft$look(final int packet) {
                return packet == 5 || packet == 300 ? ASKS : packet == 6 ? IGNORES : ACTS;
            }

            @Override
            public boolean weft$isHis(final int entity) {
                asked[0] = entity;
                return entity == 70000;
            }

            @Override
            public void weft$missed() {
            }
        };
        for (final int packet : new int[] {5, 300}) {
            for (final int entity : new int[] {0, 1, 127, 128, 70000, Integer.MAX_VALUE, -1}) {
                final ByteBuf bytes = Unpooled.buffer();
                net.minecraft.network.VarInt.write(bytes, packet);
                net.minecraft.network.VarInt.write(bytes, entity);
                assertEquals(entity != 70000, Pass.ignores(watcher, bytes));
                assertEquals(entity, asked[0]);
                assertFalse(Pass.ignores(watcher, bytes.slice(0, bytes.readableBytes() - 1)));
            }
        }
        assertTrue(Pass.ignores(watcher, Unpooled.wrappedBuffer(new byte[] {6, 0})));
        assertFalse(Pass.ignores(watcher, Unpooled.wrappedBuffer(new byte[] {6})));
        assertFalse(Pass.ignores(watcher, Unpooled.EMPTY_BUFFER));
        assertFalse(Pass.ignores(watcher, Unpooled.wrappedBuffer(new byte[] {(byte) 134, 0, 1}))); // six, written longer than it has to be
        assertFalse(Pass.ignores(watcher, Unpooled.wrappedBuffer(new byte[] {(byte) 134, (byte) 128, 0, 1})));
        assertFalse(Pass.ignores(watcher, Unpooled.wrappedBuffer(new byte[] {5, -1, -1, -1, -1, -1, 1})));
    }

    private static String line(final ClientboundSystemChatPacket packet) {
        return packet.content().getString() + packet.content().getStyle().getColor();
    }

    /** What has arrived there, a text as it is and the others by their entity. */
    private static List<String> read(final Player player, final int expected) throws IOException {
        final List<String> read = new ArrayList<>();
        final DataInputStream in = new DataInputStream(player.client.getInputStream());
        while (read.size() < expected) {
            final byte[] packet = new byte[in.readUnsignedByte()];
            in.readFully(packet);
            assertEquals(0, packet[0]); // not compressed
            final Object found = play.codec().decode(Unpooled.wrappedBuffer(packet, 1, packet.length - 1));
            read.add(found instanceof final ClientboundSystemChatPacket chat ? line(chat) : String.valueOf(((ClientboundRemoveEntitiesPacket) found).getEntityIds().getInt(0)));
        }
        return read;
    }

    /**
     * One packet of the server for several players, one after the other. A plugin changes what it sees of one of them, another plugin looks only at what a second one gets, and the third has none.
     * Nobody else gets the change, also not the same player the next time, and everything stays in order and is flushed.
     */
    @Test
    void aPluginChangesWhatOnePlayerGets() throws Exception {
        try (Player changed = new Player(null); Player watched = new Player(null); Player plain = new Player(new PassesOn())) {
            final List<Object> seen = new ArrayList<>();
            for (final Player player : List.of(changed, watched)) {
                player.connection.channel.pipeline().addBefore("packet_handler", "objects", new ChannelOutboundHandlerAdapter() {
                    @Override
                    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
                        if (message instanceof final ClientboundSystemChatPacket chat) {
                            seen.add(chat);
                            if (player == changed) {
                                ((MutableComponent) chat.content()).withStyle(ChatFormatting.BLUE);
                                chat.content().getSiblings().add(Component.literal("!"));
                            }
                        }
                        super.write(context, message, promise);
                    }
                });
            }
            final ClientboundSystemChatPacket packet = new ClientboundSystemChatPacket(Component.literal("hp ").append("20"), true);
            final SharedPacket shared = new SharedPacket(packet, true);
            final List<Player> players = List.of(changed, watched, plain);
            for (int round = 0; round < 3; ++round) {
                send(players, true, 1, 2);
                for (final Player player : players) {
                    loops.next().submit(() -> player.tape.reader.deliver(player.tape, shared)).get(10, TimeUnit.SECONDS);
                }
                send(players, 3);
                assertEquals(List.of("1", "2", "hp 20!blue", "3"), read(changed, 4));
                assertEquals(List.of("1", "2", "hp 20null", "3"), read(watched, 4));
                assertEquals(List.of("1", "2", "hp 20null", "3"), read(plain, 4));
            }
            loops.next().submit(() -> plain.tape.reader.deliver(plain.tape, shared)).get(10, TimeUnit.SECONDS);
            assertEquals(List.of("hp 20null"), read(plain, 1)); // nobody else has flushed it
            assertEquals("hp 20null", line(packet));
            assertEquals(6, seen.size());
            for (int i = 0; i < seen.size(); ++i) {
                assertNotSame(packet, seen.get(i));
                for (int k = 0; k < i; ++k) {
                    assertNotSame(seen.get(k), seen.get(i));
                    assertNotSame(((ClientboundSystemChatPacket) seen.get(k)).content(), ((ClientboundSystemChatPacket) seen.get(i)).content());
                }
            }
        }
    }

    /** A handler passes on a copy and frees the packet, however often somebody has retained it. */
    @Test
    void aHandlerFreesThePacket() throws Exception {
        final Plugin plugin = new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                final ByteBuf copy = packet.copy();
                packet.release(packet.refCnt());
                context.write(copy, promise);
            }
        };
        try (Player player = new Player(plugin)) {
            send(List.of(player), 1, 2, 3);
            assertEquals(List.of(1, 2, 3), player.received(3));
            assertTrue(player.connection.isConnected());
        }
    }

    /** A new buffer has its marks at 0. */
    @Test
    void aHandlerGoesBackToTheMarkOfANewBuffer() throws Exception {
        final Plugin plugin = new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                if (number(packet) == 1) {
                    packet.skipBytes(2).markReaderIndex().readerIndex(0);
                } else {
                    packet.skipBytes(1).resetReaderIndex();
                }
                context.write(packet, promise);
            }
        };
        try (Player player = new Player(plugin)) {
            send(List.of(player), 1, 2, 3);
            assertEquals(List.of(1, 2, 3), player.received(3));
        }
    }

    /** A handler keeps packets and passes them on later, one of them on another thread. */
    @Test
    void aHandlerKeepsPackets() throws Exception {
        final List<ByteBuf> kept = new ArrayList<>();
        final Plugin plugin = new Plugin() {
            @Override
            void packet(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
                if (number(packet) % 2 == 0) {
                    context.write(packet, promise);
                    return;
                }
                kept.add(packet);
                final Runnable later = () -> context.writeAndFlush(packet, promise);
                if (number(packet) == 1) {
                    new Thread(later).start();
                } else {
                    context.executor().schedule(later, 50L, TimeUnit.MILLISECONDS);
                }
            }
        };
        try (Player player = new Player(plugin)) {
            send(List.of(player), 1, 2, 3, 4, 5, 6);
            final List<Integer> received = player.received(6);
            assertEquals(List.of(1, 2, 3, 4, 5, 6), received.stream().sorted().toList(), received.toString());
            for (final ByteBuf packet : kept) {
                assertEquals(0, packet.refCnt());
            }
        }
    }

    /** As {@code Connection.send} does it on the network thread. */
    private static void sendAndFlush(final Player player, final int number) throws Exception {
        final java.lang.reflect.Method method = Connection.class.getDeclaredMethod("doSendPacket", Channel.class, Packet.class, net.minecraft.network.PacketSendListener.class, boolean.class);
        method.setAccessible(true);
        method.invoke(player.connection, player.connection.channel, packet(number), null, true);
    }

    private static void onLoop(final java.util.concurrent.Callable<?> what) throws Exception {
        loops.next().submit(what).get(20, TimeUnit.SECONDS);
    }

    /** The event loop is behind, and the flush that a packet was left to comes after a lot of work: nobody waits for all of that. */
    @Test
    void aFlushThatIsFarAwayIsNotWaitedFor() throws Exception {
        try (Player first = new Player(null)) {
            final TapeReader reader = first.tape.reader;
            for (final boolean round : new boolean[] {false, true}) { // left by a packet, left by the end of a tick
                onLoop(() -> {
                    reader.flushAll(false);
                    return null;
                });
                final long[] sent = new long[1];
                final java.util.concurrent.CompletableFuture<Object> end = new java.util.concurrent.CompletableFuture<>();
                onLoop(() -> {
                    if (round) reader.flushAll(false);
                    for (int i = 0; i < 100; ++i) {
                        loops.next().execute(() -> {
                            try {
                                Thread.sleep(5L);
                            } catch (final Exception e) {
                                end.completeExceptionally(e);
                            }
                        });
                    }
                    reader.flushAll(false);
                    loops.next().execute(() -> end.complete(null));
                    sent[0] = System.nanoTime();
                    if (round) {
                        first.tape.dirty = true;
                        first.connection.weft$write(first.connection.channel, packet(3));
                    } else {
                        sendAndFlush(first, 3);
                    }
                    return null;
                });
                assertEquals(List.of(3), first.received(1));
                final long late = (System.nanoTime() - sent[0]) / 1_000_000L;
                assertTrue(late < 200L, "late by " + late + " ms, round " + round);
                end.get(20, TimeUnit.SECONDS);
            }
        }
    }

    /** A new player, and the flush in the queue comes before his connection is known to the one who flushes: it is not left to that one. */
    @Test
    void aNewConnectionIsNotForgotten() throws Exception {
        try (Player player = new Player(null)) {
            final TapeReader reader = player.tape.reader;
            onLoop(() -> {
                reader.flushDirty();
                return null;
            });
            onLoop(() -> {
                reader.flushDirty();
                player.connection.weft$tape = null;
                TapeConnection.of(player.connection);
                sendAndFlush(player, 5);
                return null;
            });
            assertEquals(List.of(5), player.received(1));
        }
    }

    /** A plugin closes the channel itself: what Paper has flushed before arrives. */
    @Test
    void whatWasLeftArrivesBeforeTheEnd() throws Exception {
        for (int way = 0; way < 3; ++way) {
            final int how = way;
            try (Player player = new Player(way == 2 ? new PassesOn() : null)) {
                final TapeReader reader = player.tape.reader;
                onLoop(() -> {
                    reader.flushAll(false);
                    return null;
                });
                onLoop(() -> {
                    if (how == 1) { // the end of a tick, and another one is in the queue
                        player.tape.dirty = true;
                        player.connection.weft$write(player.connection.channel, packet(4));
                        reader.flushAll(false);
                        loops.next().execute(() -> player.connection.channel.close());
                    }
                    reader.flushAll(false);
                    if (how != 1) {
                        sendAndFlush(player, 4);
                        player.connection.channel.close();
                    }
                    return null;
                });
                assertEquals(List.of(4), player.received(2), "way " + way);
            }
        }
    }
}

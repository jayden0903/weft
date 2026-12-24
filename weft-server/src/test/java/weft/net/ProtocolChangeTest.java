package weft.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.authlib.GameProfile;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.server.network.config.JoinWorldTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Real connections, a network thread that is busy, and a tick thread as the server thread for each task. Paper's server thread stands
 * still in all three until the network thread has time again.
 */
class ProtocolChangeTest {

    private static final long BUSY_MILLIS = 1500L;
    private static final long QUICK_MILLIS = 700L; // the first use of a class takes its time

    private final LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
    private volatile Thread main = Thread.currentThread(); // this one, or the tick thread that runs a task just now
    private final NioEventLoopGroup network = new NioEventLoopGroup(1);
    private MinecraftServer server;
    private ServerPlayer player;
    private Connection connection;
    private Socket client;
    private Channel listening;

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        io.papermc.paper.configuration.GlobalConfigTestingBase.setupGlobalConfigForTest(RegistryAccess.EMPTY);
        assumeTrue(ProtocolChange.NO_WAIT.enabled());
    }

    @BeforeEach
    void connect() throws Exception {
        this.server = mock(MinecraftServer.class);
        when(this.server.isSameThread()).thenAnswer(call -> Thread.currentThread() == this.main);
        when(this.server.registryAccess()).thenReturn(RegistryAccess.EMPTY.freeze());
        doAnswer(call -> this.tasks.add(call.getArgument(0))).when(this.server).executeIfPossible(any());
        this.player = mock(ServerPlayer.class);
        final ServerLevel level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(this.server);
        when(this.player.serverLevel()).thenReturn(level);
        this.connection = new Connection(PacketFlow.SERVERBOUND);
        this.listening = new ServerBootstrap().group(this.network).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                Connection.configureSerialization(channel.pipeline(), PacketFlow.SERVERBOUND, false, null);
                ProtocolChangeTest.this.connection.configurePacketHandler(channel.pipeline());
            }
        }).bind("127.0.0.1", 0).sync().channel();
        this.client = new Socket("127.0.0.1", ((InetSocketAddress) this.listening.localAddress()).getPort());
        for (int i = 0; i < 500 && this.connection.channel == null; ++i) {
            Thread.sleep(10L);
        }
        assertNotNull(this.connection.channel);
        // as after the packet of the handshake
        this.connection.channel.eventLoop().submit(() -> this.connection.channel.pipeline().replace("decoder", "inbound_config", new UnconfiguredPipelineHandler.Inbound())).sync();
    }

    @AfterEach
    void close() throws Exception {
        if (this.client != null) this.client.close();
        this.network.shutdownGracefully(0L, 1L, TimeUnit.SECONDS).sync();
    }

    private <T extends net.minecraft.network.PacketListener> void clientSends(final ProtocolInfo<T> protocol, final Packet<? super T> packet) throws Exception {
        this.clientSends(frame(protocol, packet));
    }

    /** All of it in one go. */
    private void clientSends(final ByteBuf... frames) throws Exception {
        final ByteBuf all = Unpooled.wrappedBuffer(frames);
        final byte[] bytes = new byte[all.readableBytes()];
        all.readBytes(bytes);
        this.client.getOutputStream().write(bytes);
        this.client.getOutputStream().flush();
    }

    private static <T extends net.minecraft.network.PacketListener> ByteBuf frame(final ProtocolInfo<T> protocol, final Packet<? super T> packet) {
        final ByteBuf body = Unpooled.buffer();
        protocol.codec().encode(body, packet);
        final ByteBuf frame = Unpooled.buffer();
        VarInt.write(frame, body.readableBytes());
        return frame.writeBytes(body);
    }

    /** The next thing for the server thread, and the network thread is busy from now on. */
    private Runnable next(final CountDownLatch busy) throws Exception {
        final Runnable task = this.tasks.poll(10L, TimeUnit.SECONDS);
        assertNotNull(task, "nothing came for the server thread");
        if (busy != null) {
            this.network.next().execute(() -> {
                try {
                    busy.await(BUSY_MILLIS, TimeUnit.MILLISECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        return task;
    }

    private void quickly(final Runnable task) throws Exception {
        final long millis = this.asServer(task);
        assertTrue(millis < QUICK_MILLIS, "the server thread stood still for " + millis + " ms");
    }

    /** Areas know who runs a task by its tick thread. Returns how many milliseconds the task took. */
    private long asServer(final Runnable task) throws Exception {
        final Thread before = this.main;
        final AtomicReference<Throwable> failed = new AtomicReference<>();
        final AtomicLong nanos = new AtomicLong();
        final Thread server = new TickThread(() -> {
            final long start = System.nanoTime();
            try {
                task.run();
            } catch (final Throwable e) {
                failed.set(e);
            }
            nanos.set(System.nanoTime() - start);
        }, "test server");
        this.main = server;
        server.start();
        server.join();
        this.main = before;
        if (failed.get() != null) {
            throw new AssertionError("the task failed", failed.get());
        }
        return nanos.get() / 1_000_000L;
    }

    /** The last packet of a phase: the encoder goes, and the place is free for the next one. */
    private void serverSends(final Packet<?> packet) throws Exception {
        this.connection.channel.writeAndFlush(packet).sync();
        assertNotNull(this.connection.channel.pipeline().get("outbound_config"));
    }

    private ConnectionProtocol reads() throws Exception {
        return this.protocol(PacketDecoder.class, "decoder");
    }

    private ConnectionProtocol writes() throws Exception {
        return this.protocol(PacketEncoder.class, "encoder");
    }

    private ConnectionProtocol protocol(final Class<?> type, final String name) throws Exception {
        final Field protocol = type.getDeclaredField("protocolInfo");
        protocol.setAccessible(true);
        final Object handler = this.connection.channel.pipeline().get(name);
        return type.isInstance(handler) ? ((ProtocolInfo<?>) protocol.get(handler)).id() : null;
    }

    private ServerConfigurationPacketListenerImpl configuring() {
        return new ServerConfigurationPacketListenerImpl(this.server, this.connection, CommonListenerCookie.createInitial(new GameProfile(new UUID(1L, 2L), "somebody"), false), this.player);
    }

    private ServerLoginPacketListenerImpl loggingIn() throws Exception {
        final ServerLoginPacketListenerImpl login = new ServerLoginPacketListenerImpl(this.server, this.connection, false);
        this.connection.setupOutboundProtocol(LoginProtocols.CLIENTBOUND);
        this.connection.setupInboundProtocol(LoginProtocols.SERVERBOUND, login);
        login.authenticatedProfile = new GameProfile(new UUID(1L, 2L), "somebody");
        login.state = ServerLoginPacketListenerImpl.State.PROTOCOL_SWITCHING;
        final Field player = ServerLoginPacketListenerImpl.class.getDeclaredField("player");
        player.setAccessible(true);
        player.set(login, this.player);
        this.serverSends(new ClientboundLoginFinishedPacket(login.authenticatedProfile));
        return login;
    }

    @Test
    void acknowledgedLogin() throws Exception {
        this.loggingIn();

        final CountDownLatch busy = new CountDownLatch(1);
        this.clientSends(LoginProtocols.SERVERBOUND, ServerboundLoginAcknowledgedPacket.INSTANCE);
        this.quickly(this.next(busy));

        final ServerConfigurationPacketListenerImpl configuring = assertInstanceOf(ServerConfigurationPacketListenerImpl.class, this.connection.getPacketListener());
        assertTrue(configuring.weft$waitingToJoin, "the configuration has not begun");
        assertNull(this.tasks.poll(50L, TimeUnit.MILLISECONDS), "nothing goes on before the network thread is there");
        busy.countDown();
        assertNotNull(this.tasks.poll(10L, TimeUnit.SECONDS), "it goes on after the change");
        assertEquals(ConnectionProtocol.CONFIGURATION, this.reads());
        assertEquals(ConnectionProtocol.CONFIGURATION, this.writes());
    }

    /** What a client with mods sends in one go: the server has to begin before it hears of the client's channels, as in Paper. */
    @Test
    void whatComesRightBehindTheAcknowledgementDoesNotOvertake() throws Exception {
        final ServerLoginPacketListenerImpl login = this.loggingIn();
        final var channels = new net.minecraft.network.protocol.common.custom.DiscardedPayload(net.minecraft.resources.ResourceLocation.withDefaultNamespace("register"), "a:b".getBytes());
        this.clientSends(frame(LoginProtocols.SERVERBOUND, ServerboundLoginAcknowledgedPacket.INSTANCE),
            frame(ConfigurationProtocols.SERVERBOUND, new net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket(channels)));
        final Runnable acknowledged = this.next(null);
        assertSame(login, this.connection.getPacketListener());
        this.asServer(acknowledged);
        final Runnable first = this.next(null);
        this.next(null); // that is about the channels
        this.asServer(first);
        org.mockito.Mockito.verify(this.server).getServerModName(); // the configuration begins
    }

    @Test
    void clientLeavesWhileTheNetworkThreadIsBusy() throws Exception {
        this.loggingIn();
        final CountDownLatch busy = new CountDownLatch(1);
        this.clientSends(LoginProtocols.SERVERBOUND, ServerboundLoginAcknowledgedPacket.INSTANCE);
        final Runnable task = this.next(busy);
        this.connection.channel.close(); // stands in the queue before the changes
        this.quickly(task);
        busy.countDown();
        final Runnable rest = this.tasks.poll(10L, TimeUnit.SECONDS);
        assertNotNull(rest);
        this.asServer(rest); // startConfiguration would fail here, the server is a dummy
        assertFalse(this.connection.isConnected());
        org.mockito.Mockito.verify(this.server, org.mockito.Mockito.never()).getServerModName();
    }

    @Test
    void finishedConfiguration() throws Exception {
        final ServerConfigurationPacketListenerImpl configuring = this.configuring();
        this.connection.setupOutboundProtocol(ConfigurationProtocols.CLIENTBOUND);
        this.connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, configuring);
        final Field current = ServerConfigurationPacketListenerImpl.class.getDeclaredField("currentTask");
        current.setAccessible(true);
        current.set(configuring, new JoinWorldTask());
        this.serverSends(ClientboundFinishConfigurationPacket.INSTANCE);

        final CountDownLatch busy = new CountDownLatch(1);
        final ProtocolInfo<ServerGamePacketListener> protocol = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY));
        this.clientSends(frame(ConfigurationProtocols.SERVERBOUND, ServerboundFinishConfigurationPacket.INSTANCE), frame(protocol, new ServerboundKeepAlivePacket(2L)));
        this.quickly(this.next(busy));
        assertTrue(configuring.weft$waitingToJoin);
        busy.countDown();
        final CountDownLatch again = new CountDownLatch(1);
        this.next(again); // would place the player
        assertEquals(ConnectionProtocol.PLAY, this.reads());
        assertEquals(ConnectionProtocol.PLAY, this.writes());
        assertSame(configuring, this.connection.getPacketListener());
        assertFalse(this.connection.channel.config().isAutoRead(), "nothing is read before there is somebody who takes it");

        // what placeNewPlayer does
        final ServerGamePacketListenerImpl playing = mock(ServerGamePacketListenerImpl.class);
        when(playing.flow()).thenReturn(PacketFlow.SERVERBOUND);
        when(playing.protocol()).thenReturn(ConnectionProtocol.PLAY);
        when(playing.shouldHandleMessage(any())).thenReturn(true);
        final CountDownLatch handled = new CountDownLatch(2);
        doAnswer(call -> {
            handled.countDown();
            return null;
        }).when(playing).handleKeepAlive(any());
        this.quickly(() -> this.connection.setupInboundProtocol(protocol, playing));
        assertSame(playing, this.connection.getPacketListener());
        again.countDown();
        this.clientSends(protocol, new ServerboundKeepAlivePacket(3L));
        assertTrue(handled.await(10L, TimeUnit.SECONDS), "packets of the game arrive");
    }

    /** The same account twice, both behind the check of the login: whoever is second is not placed, however long the change took. */
    @Test
    void theSameAccountComesInWhileTheNetworkThreadIsBusy() throws Exception {
        final net.minecraft.server.players.PlayerList players = mock(net.minecraft.server.players.PlayerList.class);
        when(this.server.getPlayerList()).thenReturn(players);
        final ServerConfigurationPacketListenerImpl configuring = this.configuring();
        this.connection.setupOutboundProtocol(ConfigurationProtocols.CLIENTBOUND);
        this.connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, configuring);
        final Field current = ServerConfigurationPacketListenerImpl.class.getDeclaredField("currentTask");
        current.setAccessible(true);
        current.set(configuring, new JoinWorldTask());
        this.serverSends(ClientboundFinishConfigurationPacket.INSTANCE);

        final CountDownLatch busy = new CountDownLatch(1);
        this.clientSends(ConfigurationProtocols.SERVERBOUND, ServerboundFinishConfigurationPacket.INSTANCE);
        this.quickly(this.next(busy));
        when(players.getPlayer(new UUID(1L, 2L))).thenReturn(mock(ServerPlayer.class));
        busy.countDown();
        this.asServer(this.next(null));
        org.mockito.Mockito.verify(players).getPlayer(new UUID(1L, 2L)); // asked after the change, not before
        org.mockito.Mockito.verify(players, org.mockito.Mockito.never()).getPlayerForLogin(any(), any(), any());
        org.mockito.Mockito.verify(players, org.mockito.Mockito.never()).placeNewPlayer(any(), any(), any());
    }
}

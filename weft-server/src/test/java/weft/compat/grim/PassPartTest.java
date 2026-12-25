package weft.compat.grim;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import sun.misc.Unsafe;
import weft.compat.PatchedPlugin;
import weft.net.PacketWatcher;

/**
 * What {@link Listeners} says about GrimAC, against its classes: {@code -Dweft.grim.jar=<GrimAC 2.3.74> -Dweft.via.jar=<ViaVersion>}, skipped without. Listeners are made
 * without a constructor and everything they hold is null, so one that does more than ask for the type of the packet fails.
 */
@Tag("Normal")
class PassPartTest {

    private static final String EVENTS = "ac.grim.grimac.shaded.com.github.retrooper.packetevents.";
    private static final String HANDLERS = "ac.grim.grimac.shaded.io.github.retrooper.packetevents.";
    private static final String GRIM = "ac.grim.grimac.";
    private static final int HIS = 77, VEHICLE = 88, OTHER = 300;

    private static Path file;
    private static JarFile jar;
    private static Unsafe unsafe;
    private static ClassLoader loader;
    private static Object[] types;
    private static Object version, client, user, player, vehicles, manager, api;

    @BeforeAll
    static void load() throws Exception {
        final String name = System.getProperty("weft.grim.jar");
        final String via = System.getProperty("weft.via.jar"); // GrimAC has fields of its types
        assumeTrue(name != null && Files.exists(Path.of(name)) && via != null && Files.exists(Path.of(via)), "no jar of GrimAC and ViaVersion");
        file = Path.of(name);
        jar = new JarFile(file.toFile());
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe) field.get(null);

        final PatchedPlugin part = new PassPart();
        final Map<String, byte[]> classes = new HashMap<>();
        for (final String path : part.table(PassPart.VERSION).keySet()) {
            classes.put(path + ".class", PassSums.read(jar, path));
        }
        final Map<String, byte[]> patched = part.patch(PassPart.VERSION, classes);
        loader = new URLClassLoader(new URL[] {file.toUri().toURL(), Path.of(via).toUri().toURL()}, PassPartTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                final byte[] bytes = patched.get(name.replace('.', '/') + ".class");
                return bytes == null ? super.findClass(name) : this.defineClass(name, bytes, 0, bytes.length);
            }
        };
        types = type(EVENTS + "protocol.packettype.PacketType$Play$Server").getEnumConstants();
        version = constant(EVENTS + "manager.server.ServerVersion", "V_1_21_4");
        client = constant(EVENTS + "protocol.player.ClientVersion", "V_1_21_4");

        type(EVENTS + "protocol.packettype.PacketType").getMethod("prepare").invoke(null); // the numbers

        api = mock(type(EVENTS + "PacketEventsAPI"), withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        final Object server = mock(type(EVENTS + "manager.server.ServerManager"), call -> call.getMethod().getName().equals("getVersion") ? version : call.callRealMethod());
        doReturn(server).when(api);
        type(EVENTS + "PacketEventsAPI").getMethod("getServerManager").invoke(api);
        doReturn(type(HANDLERS + "netty.NettyManagerImpl").getConstructor().newInstance()).when(api);
        type(EVENTS + "PacketEventsAPI").getMethod("getNettyManager").invoke(api);
        type(EVENTS + "PacketEvents").getMethod("setAPI", type(EVENTS + "PacketEventsAPI")).invoke(null, api);
        final Method early = type(EVENTS + "settings.PacketEventsSettings").getMethod("preViaInjection", boolean.class);
        early.invoke(settings(), true); // as GrimAC sets them
        settings().getClass().getMethod("reEncodeByDefault", boolean.class).invoke(settings(), false);

        // the one object that listeners find by themselves
        final Object grim = grim();
        final Object players = type(GRIM + "utils.anticheat.PlayerDataManager").getConstructor().newInstance();
        put(grim, "playerDataManager", players);
        put(grim, "eventBus", mock(type(GRIM + "api.event.EventBus"))); // classes of checks ask it when they are loaded
        user = user(client);
        player = blank(GRIM + "player.GrimPlayer");
        vehicles = blank(GRIM + "utils.latency.CompensatedEntities");
        put(player, "user", user);
        put(player, "entityID", HIS);
        put(player, "compensatedEntities", vehicles);
        put(player, "lastTransactionSent", new AtomicInteger(5));
        ((Map<Object, Object>) get(players, "playerDataMap")).put(user, player);
        manager = blank(GRIM + "manager.CheckManager");
        put(manager, "packetSendListeners", checks(Listeners.tables().get(1).keySet(), GRIM + "checks.type.PacketSendListener"));
        put(manager, "preViaPacketSendListeners", checks(Listeners.tables().get(2).keySet(), GRIM + "checks.type.PreViaPacketSendListener"));
        put(player, "checkManager", manager);
    }

    @AfterAll
    static void close() throws Exception {
        if (jar != null) {
            jar.close();
        }
    }

    /** {@code GrimAPI.INSTANCE} needs a running server for its constructor. */
    private static Object grim() throws Exception {
        final Class<?> type = type(GRIM + "GrimAPI", false);
        try {
            unsafe.ensureClassInitialized(type);
        } catch (final Throwable e) {
            throw new IllegalStateException("cannot be made without a server", e);
        }
        final Field instance = type.getField("INSTANCE");
        final Object grim = unsafe.allocateInstance(type);
        unsafe.putObject(unsafe.staticFieldBase(instance), unsafe.staticFieldOffset(instance), grim);
        return grim;
    }

    // ---- small tools

    private static Class<?> type(final String name) throws Exception {
        return type(name, true);
    }

    private static Class<?> type(final String name, final boolean initialise) throws Exception {
        return Class.forName(name, initialise, loader);
    }

    private static Object constant(final String type, final String name) throws Exception {
        final Field field = type(type).getField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object settings() throws Exception {
        return type(EVENTS + "PacketEventsAPI").getMethod("getSettings").invoke(api);
    }

    private static Object blank(final String type) throws Exception {
        return unsafe.allocateInstance(type(type));
    }

    private static Object user(final Object client) throws Exception {
        final Class<?> state = type(EVENTS + "protocol.ConnectionState");
        return type(EVENTS + "protocol.player.User").getConstructor(Object.class, state, type(EVENTS + "protocol.player.ClientVersion"), type(EVENTS + "protocol.player.UserProfile"))
            .newInstance(null, constant(EVENTS + "protocol.ConnectionState", "PLAY"), client, type(EVENTS + "protocol.player.UserProfile").getConstructor(java.util.UUID.class, String.class).newInstance(null, "somebody"));
    }

    private static Field field(final Object of, final String name) throws Exception {
        for (Class<?> type = of.getClass(); type != null; type = type.getSuperclass()) {
            for (final Field field : type.getDeclaredFields()) {
                if (field.getName().equals(name) && !Modifier.isStatic(field.getModifiers())) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object get(final Object of, final String name) throws Exception {
        return field(of, name).get(of);
    }

    private static void put(final Object of, final String name, final Object value) throws Exception {
        final Field field = field(of, name);
        if (field.getType() == int.class) {
            unsafe.putInt(of, unsafe.objectFieldOffset(field), (int) value);
        } else {
            unsafe.putObject(of, unsafe.objectFieldOffset(field), value);
        }
    }

    private static Object checks(final Set<String> names, final String as) throws Exception {
        final Object out = Array.newInstance(type(as), names.size());
        int i = 0;
        for (final String name : new TreeSet<>(names)) {
            final Object check = blank(name);
            put(check, "player", player);
            Array.set(out, i++, check);
        }
        return out;
    }

    /** All fields of an object, the things in them by identity. */
    private static Map<String, Object> fields(final Object of) throws Exception {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (Class<?> type = of.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (final Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.getName().startsWith("weft$")) {
                    field.setAccessible(true);
                    final Object value = field.get(of);
                    out.put(type.getName() + '.' + field.getName(), value == null || field.getType().isPrimitive() ? value : System.identityHashCode(value));
                }
            }
        }
        return out;
    }

    private static ByteBuf packet(final int number, final int entity) {
        final ByteBuf out = Unpooled.buffer();
        number(out, number);
        number(out, entity);
        return out;
    }

    private static void number(final ByteBuf out, final int number) {
        int rest = number;
        while ((rest & ~127) != 0) {
            out.writeByte(rest & 127 | 128);
            rest >>>= 7;
        }
        out.writeByte(rest);
    }

    private static int numberOf(final String type) throws Exception {
        final Object found = constant(EVENTS + "protocol.packettype.PacketType$Play$Server", type);
        return (int) found.getClass().getMethod("getId", type(EVENTS + "protocol.player.ClientVersion")).invoke(found, client);
    }

    /** As the server makes it for the types that only matter with one's own number, otherwise nothing but the entity. */
    private static ByteBuf content(final Object type, final int entity) throws Exception {
        final int number = (int) type.getClass().getMethod("getId", type(EVENTS + "protocol.player.ClientVersion")).invoke(type, client);
        final ByteBuf out = packet(Math.max(number, 0), entity);
        switch (((Enum<?>) type).name()) {
            case "ENTITY_VELOCITY" -> out.writeShort(100).writeShort(-200).writeShort(300);
            case "ENTITY_ANIMATION" -> out.writeByte(2);
            case "ENTITY_METADATA" -> {
                out.writeByte(0);
                number(out, 0);
                out.writeByte(8).writeByte(255);
            }
            default -> { }
        }
        return out;
    }

    private static Object event(final Object type, final ByteBuf bytes) throws Exception {
        final Object event = blank(EVENTS + "event.simple.PacketPlaySendEvent");
        put(event, "packetType", type);
        put(event, "connectionState", constant(EVENTS + "protocol.ConnectionState", "PLAY"));
        put(event, "user", user);
        put(event, "serverVersion", version);
        put(event, "byteBuf", bytes);
        return event;
    }

    /** What it does with the packet, null if nothing. For {@code reads} it may read it. */
    private static String does(final Object listener, final String method, final Object type, final int entity, final boolean reads) throws Exception {
        final ByteBuf bytes = content(type, entity);
        bytes.skipBytes(1); // its number
        final String content = ByteBufUtil.hexDump(bytes);
        final Object event = event(type, bytes);
        final List<Object> looked = List.of(listener, event, player, vehicles, manager);
        final List<Map<String, Object>> before = new ArrayList<>();
        for (final Object object : looked) {
            before.add(fields(object));
        }
        final Method call = listener.getClass().getMethod(method, type(EVENTS + "event.PacketSendEvent"));
        try {
            call.invoke(listener, event);
        } catch (final java.lang.reflect.InvocationTargetException e) {
            return "uses what is not there: " + e.getCause();
        }
        if (reads) {
            put(event, "lastUsedWrapper", null); // as the one who calls the listeners does
            bytes.readerIndex(1);
        }
        for (int i = 0; i < before.size(); ++i) {
            final Map<String, Object> after = fields(looked.get(i));
            for (final Map.Entry<String, Object> entry : before.get(i).entrySet()) {
                if (!java.util.Objects.equals(entry.getValue(), after.get(entry.getKey()))) {
                    return "changes " + entry.getKey();
                }
            }
        }
        if (((AtomicInteger) get(player, "lastTransactionSent")).get() != 5) {
            return "a transaction";
        }
        return bytes.readerIndex() == 1 && ByteBufUtil.hexDump(bytes).equals(content) ? null : "the packet";
    }

    // ---- the tests

    @Test
    void sums() throws Exception {
        final StringBuilder out = new StringBuilder();
        new PassPart().table(PassPart.VERSION).forEach((name, sum) -> out.append(sum).append(' ').append(name.substring(PassSums.GRIM.length())).append('\n'));
        assertEquals(PassSums.grim(jar), out.toString(), "run PassSums");
        assertNull(new PassPart().table("2.3.75"));
    }

    /** One player of GrimAC that sees some entities, and what he has been sent. */
    private static final class Seen {

        final Object player = blank(GRIM + "player.GrimPlayer");
        final Object entities = blank(GRIM + "events.packets.PacketEntityReplication");
        final List<Object> tasks = new java.util.LinkedList<>();
        final Map<Integer, Object> places;
        final AtomicInteger sent = new AtomicInteger(5);
        final StringBuilder log = new StringBuilder();

        Seen() throws Exception {
            final Object world = blank(GRIM + "utils.latency.CompensatedEntities"), tasks = blank(GRIM + "utils.latency.LatencyUtils");
            this.places = (Map<Integer, Object>) field(world, "serverPositionsMap").getType().getConstructor().newInstance();
            put(world, "serverPositionsMap", this.places);
            put(world, "selfTrackedEntity", place(0));
            put(world, "player", this.player);
            for (int entity = OTHER; entity < OTHER + 6; ++entity) {
                this.places.put(entity, place(entity));
            }
            put(tasks, "player", this.player);
            final Field list = field(tasks, "transactionMap");
            if (list.getType().isAssignableFrom(java.util.LinkedList.class)) {
                list.set(tasks, this.tasks);
            }
            put(this.player, "user", type(EVENTS + "protocol.player.User").getConstructors()[0].newInstance(this, constant(EVENTS + "protocol.ConnectionState", "PLAY"), client, null));
            put(this.player, "entityID", HIS);
            put(this.player, "compensatedEntities", world);
            put(this.player, "latencyUtils", tasks);
            put(this.player, "lastTransactionSent", this.sent);
            put(this.player, "lastTransactionReceived", new AtomicInteger(0));
            put(this.player, "transactionIDCounter", new AtomicInteger(0));
            put(this.player, "didWeSendThatTrans", java.util.concurrent.ConcurrentHashMap.newKeySet());
            put(this.entities, "player", this.player);
            put(this.entities, "hasSentPreWavePacket", new java.util.concurrent.atomic.AtomicBoolean(true));
        }

        private static Object place(final int entity) throws Exception {
            return type(GRIM + "utils.data.TrackerData").getConstructor(double.class, double.class, double.class, float.class, float.class, type(EVENTS + "protocol.entity.type.EntityType"), int.class)
                .newInstance(entity * 1.25, 64.0, -entity / 3.0, 10.0F, -5.0F, null, 5);
        }

        /** Everything that the packets have left, in the end with the tasks. */
        String state(final boolean all) throws Exception {
            final StringBuilder out = new StringBuilder(this.log).append(this.sent);
            for (final Map.Entry<Integer, Object> entry : new java.util.TreeMap<>(this.places).entrySet()) {
                out.append('\n').append(entry.getKey()).append(entry.getValue());
            }
            out.append(get(get(this.player, "compensatedEntities"), "selfTrackedEntity")).append(this.tasks.size());
            for (final Object pair : all ? this.tasks : this.tasks.subList(Math.max(0, this.tasks.size() - 2), this.tasks.size())) {
                out.append('\n').append(get(pair, "first"));
                final Object task = get(pair, "second");
                for (final Field field : task.getClass().getDeclaredFields()) {
                    field.setAccessible(true);
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getName().equals("player")) {
                        out.append(' ').append(field.get(task));
                    }
                }
            }
            return out.toString();
        }
    }

    /** What {@link Moves} takes from the bytes leaves the same as the packet itself. */
    @Test
    void moves() throws Exception {
        final Object sender = mock(type(EVENTS + "manager.protocol.ProtocolManager"), call -> {
            if (call.getMethod().getName().equals("writePacket")) {
                final Seen to = call.getArgument(0);
                to.log.append(" ping after ").append(to.sent.getAndIncrement());
            }
            return null;
        });
        doReturn(sender).when(api);
        type(EVENTS + "PacketEventsAPI").getMethod("getProtocolManager").invoke(api);
        final Seen usual = new Seen(), direct = new Seen();
        final Method whole = usual.entities.getClass().getMethod("onPacketSend", type(EVENTS + "event.PacketSendEvent"));
        final Method raw = usual.entities.getClass().getMethod("weft$move", int.class, byte[].class, int.class, int.class);
        final Method knows = usual.entities.getClass().getMethod("weft$knows", int.class);
        final Method expects = usual.entities.getClass().getMethod("weft$expects", int.class, byte[].class, int.class, int.class, boolean.class, boolean.class);
        final java.util.Random random = new java.util.Random(26);
        int written = 0, done = 0;
        for (int i = 0; i < 20_000; ++i) {
            final int kind = random.nextInt(4);
            final int entity = random.nextInt(20) == 0 ? HIS : random.nextInt(20) == 0 ? 5_000_000 : OTHER + random.nextInt(6);
            final Object type = constant(EVENTS + "protocol.packettype.PacketType$Play$Server", Moves.TYPES.get(kind));
            final ByteBuf bytes = packet(numberOf(Moves.TYPES.get(kind)), entity);
            if (kind == Moves.SYNC) {
                for (int d = 0; d < 6; ++d) {
                    bytes.writeDouble(random.nextGaussian() * 1000.0);
                }
                bytes.writeFloat(random.nextFloat() * 360.0F).writeFloat(random.nextFloat() * 90.0F);
            } else {
                if (kind != Moves.ROTATION) {
                    bytes.writeShort(random.nextInt()).writeShort(random.nextInt()).writeShort(random.nextInt());
                }
                if (kind != Moves.STEP) {
                    bytes.writeByte(random.nextInt()).writeByte(random.nextInt());
                }
            }
            bytes.writeBoolean(random.nextBoolean());
            for (final Seen seen : List.of(usual, direct)) {
                if (i % 7 == 0) {
                    ((java.util.concurrent.atomic.AtomicBoolean) get(seen.entities, "hasSentPreWavePacket")).set(false);
                }
                if (i % 11 == 0) {
                    seen.sent.incrementAndGet(); // a ping of the server
                }
            }
            final byte[] shifted = new byte[bytes.readableBytes() + 5];
            bytes.getBytes(bytes.readerIndex(), shifted, 3, bytes.readableBytes());
            final int to = shifted.length - 2;
            final Object expected = expects.invoke(usual.entities, kind, shifted, 3, to, true, false);
            if (i % 7 == 0) { // just what the start of a tick does
                assertEquals(expected, expects.invoke(usual.entities, kind, shifted, 3, to, true, true));
            }
            bytes.skipBytes(1);
            final Object event = event(type, bytes);
            put(event, "user", get(usual.player, "user"));
            whole.invoke(usual.entities, event);
            assertEquals(expected, knows.invoke(usual.entities, entity));
            assertFalse((boolean) event.getClass().getMethod("isCancelled").invoke(event));
            final int before = direct.sent.get();
            final int did = (int) raw.invoke(direct.entities, kind, shifted, 3, to);
            assertEquals(direct.sent.get() == before ? PacketWatcher.DONE : PacketWatcher.WROTE, did);
            assertEquals(usual.state(false), direct.state(false));
            assertEquals(PacketWatcher.CANNOT, raw.invoke(direct.entities, kind, shifted, 3, to - 1)); // not as long as it has to be
            assertEquals(PacketWatcher.CANNOT, raw.invoke(direct.entities, kind, shifted, 3, to + 1));
            if (did == PacketWatcher.WROTE) {
                ++written;
            } else {
                ++done;
            }
        }
        assertEquals(usual.state(true), direct.state(true));
        assertTrue(written > 2000 && done > 2000 && usual.tasks.size() > 30_000, written + " " + done + " " + usual.tasks.size());
    }

    /** The tables for what clients send are what comes out when every listener and check is run with every type of packet. */
    @Test
    void receivers() throws Exception {
        final Path via = Path.of(System.getProperty("weft.via.jar"));
        final String[] bases = {ReceiveTable.LISTENER, ReceiveTable.CHECK, ReceiveTable.EARLY};
        for (int what = 0; what < bases.length; ++what) {
            assertEquals(ReceiveTable.text(ReceiveTable.make(file, via, bases[what], what == Receivers.EARLY_CHECK ? "onPreViaPacketReceive" : "onPacketReceive")), Receivers.text(what), "run ReceiveTable");
        }
        // who has to be called is, in the same order
        final Object[] all = (Object[]) checks(Receivers.tables().get(Receivers.CHECK).keySet(), GRIM + "checks.type.PacketReceiveListener");
        final Object[] acting = Receivers.acting(all, Receivers.CHECK, "PONG");
        assertTrue(acting.length > 0 && acting.length < all.length / 2, acting.length + " of " + all.length);
        assertSame(all.getClass(), acting.getClass());
        int next = 0;
        for (final Object check : all) {
            final Set<String> types = Receivers.tables().get(Receivers.CHECK).get(check.getClass().getName());
            if (types.contains("@all") || types.contains("PONG")) {
                assertSame(check, acting[next++]);
            }
        }
        assertEquals(acting.length, next);
    }

    /** Every class in the jar that can be a listener or a check for packets that are sent is in the tables. */
    @Test
    void complete() throws Exception {
        final Map<String, ClassReader> all = new HashMap<>();
        for (final java.util.jar.JarEntry entry : jar.stream().filter(e -> e.getName().startsWith("ac/grim/") && e.getName().endsWith(".class")).toList()) {
            final ClassReader reader = new ClassReader(jar.getInputStream(entry).readAllBytes());
            all.put(reader.getClassName(), reader);
        }
        final Set<String> listeners = new TreeSet<>(), checks = new TreeSet<>(), early = new TreeSet<>();
        for (final ClassReader reader : all.values()) {
            if ((reader.getAccess() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) != 0) {
                continue;
            }
            final String name = reader.getClassName().replace('/', '.');
            if (is(all, reader.getClassName(), (EVENTS + "event.PacketListenerCommon").replace('.', '/'))) {
                listeners.add(name);
            }
            if (is(all, reader.getClassName(), "ac/grim/grimac/checks/type/PacketSendListener")) {
                checks.add(name);
            }
            if (is(all, reader.getClassName(), "ac/grim/grimac/checks/type/PreViaPacketSendListener")) {
                early.add(name);
            }
        }
        // for other versions of the server, what others register through an interface, and one that nobody registers
        for (final String other : List.of(GRIM + "events.packets.worldreader.PacketWorldReaderEight", GRIM + "events.packets.worldreader.BasePacketWorldReader",
            EVENTS + "event.PacketListener$1", EVENTS + "manager.InternalPacketListener")) {
            assertTrue(listeners.remove(other), other);
        }
        assertEquals(new TreeSet<>(Listeners.tables().get(0).keySet()), listeners);
        assertEquals(new TreeSet<>(Listeners.tables().get(1).keySet()), checks);
        assertEquals(new TreeSet<>(Listeners.tables().get(2).keySet()), early);
        final Set<String> names = new HashSet<>();
        for (final Object type : types) {
            names.add(((Enum<?>) type).name());
        }
        for (final Map<String, Set<String>> table : Listeners.tables()) {
            table.values().forEach(acts -> acts.forEach(type -> assertTrue(names.contains(type.replace("*", "").replace("+", "")), type)));
        }
    }

    static boolean is(final Map<String, ClassReader> all, final String name, final String what) {
        final ClassReader reader = name == null ? null : all.get(name);
        if (name != null && name.equals(what)) {
            return true;
        }
        if (reader == null) {
            return false;
        }
        for (final String above : reader.getInterfaces()) {
            if (is(all, above, what)) {
                return true;
            }
        }
        return is(all, reader.getSuperName(), what);
    }

    /** Whoever is left out would have done nothing. */
    @Test
    void idle() throws Exception {
        final StringBuilder wrong = new StringBuilder();
        int idle = 0, others = 0, act = 0;
        for (int table = 0; table < 3; ++table) {
            for (final Map.Entry<String, Set<String>> entry : new java.util.TreeMap<>(Listeners.tables().get(table)).entrySet()) {
                final Object listener = blank(entry.getKey());
                if (table > 0) {
                    put(listener, "player", player);
                }
                for (final Object type : types) {
                    final String name = ((Enum<?>) type).name();
                    if (entry.getValue().contains(name) || entry.getValue().contains(name + '+')) {
                        continue;
                    }
                    final boolean reads = entry.getValue().contains(name + '*');
                    for (final Integer vehicle : Arrays.asList(null, VEHICLE)) {
                        put(vehicles, "serverPlayerVehicle", vehicle);
                        for (final int entity : reads ? new int[] {OTHER, 0, -1} : new int[] {OTHER, HIS, VEHICLE}) {
                            final String did = does(listener, table == 2 ? "onPreViaPacketSend" : "onPacketSend", type, entity, reads);
                            if (did != null) {
                                wrong.append(entry.getKey()).append(' ').append(name).append(" entity ").append(entity).append(" vehicle ").append(vehicle).append(": ").append(did).append('\n');
                            }
                            if (reads) {
                                ++others;
                            } else {
                                ++idle;
                            }
                        }
                        if (reads && does(listener, table == 2 ? "onPreViaPacketSend" : "onPacketSend", type, vehicle == null || !name.equals("ENTITY_VELOCITY") ? HIS : vehicle, true) != null) {
                            ++act;
                        }
                    }
                }
            }
        }
        put(vehicles, "serverPlayerVehicle", null);
        assertEquals("", wrong.toString());
        assertTrue(act >= 6, "only " + act + " did something with a packet about the player himself, so the test does not see it"); // the test of the test
        System.out.println("idle " + idle + ", about others " + others + ", did something with his own " + act);
    }

    /** What a handler of GrimAC says beforehand, and what it then does. */
    @Test
    void handler() throws Exception {
        final Object events = type(EVENTS + "PacketEventsAPI").getMethod("getEventManager").invoke(api);
        final Method register = type(EVENTS + "event.EventManager").getMethod("registerListener", type(EVENTS + "event.PacketListenerCommon"));
        for (final String name : new TreeSet<>(Listeners.tables().get(0).keySet())) {
            final Object listener = blank(name);
            put(listener, "priority", constant(EVENTS + "event.PacketListenerPriority", "NORMAL"));
            register.invoke(events, listener);
        }
        final Class<?> encoder = type(HANDLERS + "injector.handlers.PacketEventsEncoder");
        assertTrue(List.of(encoder.getInterfaces()).contains(PacketWatcher.class));
        final Object own = user(client);
        ((Map<Object, Object>) get(get(constant(GRIM + "GrimAPI", "INSTANCE"), "playerDataManager"), "playerDataMap")).put(own, player);
        final Object late = encoder.getConstructor(own.getClass(), boolean.class).newInstance(own, false);
        final Object early = encoder.getConstructor(own.getClass(), boolean.class).newInstance(own, true);
        // without ViaVersion the one handler does both
        final Class<?> via = type(HANDLERS + "util.viaversion.ViaVersionUtil");
        final Field available = via.getDeclaredField("available");
        available.setAccessible(true);
        available.set(null, constant(HANDLERS + "util.viaversion.ViaState", "ENABLED"));
        final PacketWatcher first = (PacketWatcher) late, second = (PacketWatcher) early;
        final int given = PassPart.DIRECT.on() ? PacketWatcher.DOES : PacketWatcher.ACTS;
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertEquals(PacketWatcher.IGNORES, second.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("PARTICLE")));
        assertEquals(PacketWatcher.ASKS, first.weft$look(numberOf("ENTITY_VELOCITY")));
        assertEquals(PacketWatcher.IGNORES, second.weft$look(numberOf("ENTITY_VELOCITY")));
        assertEquals(PacketWatcher.ASKS, first.weft$look(numberOf("ENTITY_ANIMATION")));
        assertEquals(PacketWatcher.ASKS, second.weft$look(numberOf("ENTITY_ANIMATION")));
        assertEquals(given, first.weft$look(numberOf("ENTITY_METADATA")));
        assertEquals(PacketWatcher.ASKS, second.weft$look(numberOf("ENTITY_METADATA")));
        assertEquals(given, first.weft$look(numberOf("PING")));
        assertEquals(PacketWatcher.IGNORES, second.weft$look(numberOf("PING")));
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("BUNDLE")));
        assertEquals(given, second.weft$look(numberOf("BUNDLE")));
        assertEquals(PacketWatcher.ACTS, first.weft$look(200)); // no such packet
        assertEquals(PacketWatcher.ACTS, first.weft$look(1000));
        assertTrue(first.weft$isHis(HIS));
        assertFalse(first.weft$isHis(OTHER));
        put(vehicles, "serverPlayerVehicle", VEHICLE);
        assertTrue(first.weft$isHis(VEHICLE));
        put(vehicles, "serverPlayerVehicle", null);
        assertFalse(first.weft$isHis(VEHICLE));
        available.set(null, constant(HANDLERS + "util.viaversion.ViaState", "DISABLED"));
        assertEquals(given, first.weft$look(numberOf("BUNDLE")));
        assertEquals(PacketWatcher.ASKS, first.weft$look(numberOf("ENTITY_ANIMATION")));
        available.set(null, constant(HANDLERS + "util.viaversion.ViaState", "ENABLED"));

        // through a pipeline: idle ones come out as they went in, without an event
        final EmbeddedChannel channel = new EmbeddedChannel((ChannelHandler) early, (ChannelHandler) late);
        for (final Object type : new Object[] {"ENTITY_HEAD_LOOK", "ENTITY_VELOCITY", "ENTITY_ANIMATION"}) {
            final ByteBuf bytes = content(constant(EVENTS + "protocol.packettype.PacketType$Play$Server", (String) type), OTHER);
            final byte[] expected = ByteBufUtil.getBytes(bytes);
            assertTrue(channel.writeOutbound(bytes));
            final ByteBuf out = channel.readOutbound();
            assertSame(bytes, out);
            assertArrayEquals(expected, ByteBufUtil.getBytes(out));
        }

        // held back
        final Method hold = encoder.getMethod("setHold", type("io.netty.channel.Channel"), boolean.class);
        hold.invoke(late, channel, true);
        assertEquals(PacketWatcher.ACTS, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        final ByteBuf one = content(constant(EVENTS + "protocol.packettype.PacketType$Play$Server", "ENTITY_HEAD_LOOK"), 1), two = content(constant(EVENTS + "protocol.packettype.PacketType$Play$Server", "PARTICLE"), 2);
        channel.writeOutbound(one);
        channel.writeOutbound(two);
        assertNull(channel.readOutbound());
        hold.invoke(late, channel, false);
        channel.flushOutbound();
        assertSame(one, channel.readOutbound());
        assertSame(two, channel.readOutbound());

        // the configuration phase, for one side or both
        final Object play = constant(EVENTS + "protocol.ConnectionState", "PLAY"), configuration = constant(EVENTS + "protocol.ConnectionState", "CONFIGURATION");
        final Method lateState = own.getClass().getMethod("setPostViaEncoderState", play.getClass()), earlyState = own.getClass().getMethod("setPreViaEncoderState", play.getClass());
        lateState.invoke(own, configuration);
        assertEquals(PacketWatcher.ACTS, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertEquals(PacketWatcher.IGNORES, second.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        earlyState.invoke(own, configuration);
        lateState.invoke(own, play);
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertEquals(PacketWatcher.ACTS, second.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        earlyState.invoke(own, play);

        // another version of the client: its numbers are others
        final Method says = own.getClass().getMethod("setClientVersion", client.getClass().getName().contains("$") ? client.getClass().getSuperclass() : client.getClass());
        says.invoke(own, constant(EVENTS + "protocol.player.ClientVersion", "V_1_21_2"));
        assertEquals(PacketWatcher.ACTS, second.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("ENTITY_HEAD_LOOK"))); // sees what the server sends
        says.invoke(own, (Object) null);
        assertEquals(PacketWatcher.ACTS, second.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        says.invoke(own, client);

        final Method writes = settings().getClass().getMethod("reEncodeByDefault", boolean.class);
        writes.invoke(settings(), true);
        assertEquals(PacketWatcher.ACTS, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        writes.invoke(settings(), false);
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));

        // somebody else listens
        final Object stranger = mock(type(EVENTS + "event.PacketListenerAbstract"), withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        register.invoke(events, stranger);
        for (int number = 0; number < 256; ++number) {
            assertEquals(PacketWatcher.ACTS, first.weft$look(number));
            assertEquals(PacketWatcher.ACTS, second.weft$look(number));
        }
        type(EVENTS + "event.EventManager").getMethod("unregisterListener", type(EVENTS + "event.PacketListenerCommon")).invoke(events, stranger);
        assertEquals(PacketWatcher.IGNORES, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        put(late, "user", null);
        assertEquals(PacketWatcher.ACTS, first.weft$look(numberOf("ENTITY_HEAD_LOOK")));
        assertNotNull(channel);
    }
}

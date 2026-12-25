package weft.compat.grim;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.jar.JarFile;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import weft.compat.ClassSum;
import weft.net.RandomItems;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link Reads} inside the real classes of GrimAC, beside the same classes as they are in its jar. Needs
 * {@code -Dweft.grim.jar=<grimac-bukkit-2.3.74.jar>}, otherwise it is skipped.
 */
class GrimReadsTest {

    private static final String EVENTS = "ac.grim.grimac.shaded.com.github.retrooper.packetevents.";

    static Grim patched;
    static Grim original;
    private static List<ByteBuf> registries;

    /** The classes of GrimAC in a loader of their own, with as much of PacketEvents as is needed to read. */
    static final class Grim extends URLClassLoader {

        private final Map<String, byte[]> changed;
        private final Object play;
        private final Object configuration;
        private final Object version;
        private final Constructor<?> user;
        private final Constructor<?> profile;
        private final Method handle;
        private final Method event;

        Grim(final File jar, final Map<String, byte[]> changed) throws Exception {
            super(new URL[]{jar.toURI().toURL()}, Grim.class.getClassLoader());
            this.changed = changed;
            final Class<?> type = this.of("PacketEventsAPI");
            final Class<?> servers = this.of("manager.server.ServerManager");
            final Class<?> api = this.api(type, servers);
            api.getField("netty").set(null, Class.forName("ac.grim.grimac.shaded.io.github.retrooper.packetevents.netty.NettyManagerImpl", true, this).getConstructor().newInstance());
            final Object server = this.constant("manager.server.ServerVersion", "V_1_21_4");
            api.getField("servers").set(null, Proxy.newProxyInstance(this, new Class<?>[]{servers}, (proxy, method, args) -> switch (method.getName()) {
                case "getVersion" -> server;
                case "getRegistryCacheKey" -> args[1];
                default -> null;
            }));
            final Object instance = api.getConstructor().newInstance();
            this.of("PacketEvents").getMethod("setAPI", type).invoke(null, instance);
            type.getMethod("load").invoke(instance);
            this.version = this.constant("protocol.player.ClientVersion", "V_1_21_4");
            this.play = this.constant("protocol.ConnectionState", "PLAY");
            this.configuration = this.constant("protocol.ConnectionState", "CONFIGURATION");
            this.profile = this.of("protocol.player.UserProfile").getConstructor(UUID.class, String.class);
            this.user = this.of("protocol.player.User").getConstructor(Object.class, this.of("protocol.ConnectionState"), this.of("protocol.player.ClientVersion"), this.of("protocol.player.UserProfile"));
            this.handle = this.of("util.PacketEventsImplHelper").getMethod("handleClientBoundPacket", Object.class, this.of("protocol.player.User"), Object.class, Object.class, boolean.class);
            this.event = this.of("util.EventCreationUtil").getMethod("createSendEvent", Object.class, this.of("protocol.player.User"), Object.class, Object.class, boolean.class);
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            final byte[] bytes = this.changed.get(name.replace('.', '/') + ".class");
            return bytes == null ? super.findClass(name) : this.defineClass(name, bytes, 0, bytes.length);
        }

        private Class<?> of(final String name) throws ClassNotFoundException {
            return Class.forName(EVENTS + name, true, this);
        }

        private Object constant(final String type, final String name) throws ReflectiveOperationException {
            return this.of(type).getField(name).get(null);
        }

        /** What is abstract in PacketEventsAPI gives nothing, but for the version of the server and the way to its buffers. */
        private Class<?> api(final Class<?> above, final Class<?> servers) {
            final ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            final String name = "weft/test/Api";
            final String parent = Type.getInternalName(above);
            out.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, parent, null);
            out.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "servers", "Ljava/lang/Object;", null, null).visitEnd();
            out.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "netty", "Ljava/lang/Object;", null, null).visitEnd();
            final MethodVisitor start = out.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            start.visitVarInsn(Opcodes.ALOAD, 0);
            start.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, "<init>", "()V", false);
            start.visitInsn(Opcodes.RETURN);
            start.visitMaxs(0, 0);
            for (final Method method : above.getMethods()) {
                if (!Modifier.isAbstract(method.getModifiers())) {
                    continue;
                }
                final MethodVisitor code = out.visitMethod(Opcodes.ACC_PUBLIC, method.getName(), Type.getMethodDescriptor(method), null, null);
                if (method.getReturnType() == servers || method.getName().equals("getNettyManager")) {
                    code.visitFieldInsn(Opcodes.GETSTATIC, name, method.getReturnType() == servers ? "servers" : "netty", "Ljava/lang/Object;");
                    code.visitTypeInsn(Opcodes.CHECKCAST, Type.getInternalName(method.getReturnType()));
                    code.visitInsn(Opcodes.ARETURN);
                } else if (method.getReturnType() == void.class) {
                    code.visitInsn(Opcodes.RETURN);
                } else if (method.getReturnType() == boolean.class) {
                    code.visitInsn(Opcodes.ICONST_1);
                    code.visitInsn(Opcodes.IRETURN);
                } else {
                    code.visitInsn(Opcodes.ACONST_NULL);
                    code.visitInsn(Opcodes.ARETURN);
                }
                code.visitMaxs(0, 0);
            }
            final byte[] bytes = out.toByteArray();
            return this.defineClass("weft.test.Api", bytes, 0, bytes.length);
        }

        /** A connection in the state PLAY that has got the registries as a real one does. */
        Object user(final EmbeddedChannel channel, final int id, final boolean known) throws Exception {
            final Object user = this.user.newInstance(channel, this.configuration, this.version, this.profile.newInstance(new UUID(0L, id), "Player" + id));
            if (known) {
                for (final ByteBuf packet : registries) {
                    this.handle.invoke(null, channel, user, null, packet.copy(), true);
                }
            }
            user.getClass().getMethod("setConnectionState", this.of("protocol.ConnectionState")).invoke(user, this.play);
            user.getClass().getMethod("setEntityId", int.class).invoke(user, id);
            return user;
        }

        private static Object channel(final Object user) throws Exception {
            return user.getClass().getMethod("getChannel").invoke(user);
        }

        /** As a listener of GrimAC does it. */
        Object read(final String wrapper, final Object user, final ByteBuf packet) throws Throwable {
            final Object event = this.event.invoke(null, channel(user), user, null, packet.duplicate(), true);
            try {
                return this.of("wrapper.play.server." + wrapper).getConstructor(this.of("event.PacketSendEvent")).newInstance(event);
            } catch (final InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private byte[] written(final Object wrapper) throws Exception {
            final ByteBuf out = Unpooled.buffer();
            wrapper.getClass().getField("buffer").set(wrapper, out);
            wrapper.getClass().getMethod("write").invoke(wrapper);
            return ByteBufUtil.getBytes(out);
        }
    }

    @BeforeAll
    static void start() throws Exception {
        final String jar = System.getProperty("weft.grim.jar");
        assumeTrue(jar != null && Reads.SWITCH.enabled());
        final var access = RandomItems.registries();
        registries = new ArrayList<>();
        final var protocol = ConfigurationProtocols.CLIENTBOUND;
        RegistrySynchronization.packRegistries(access.createSerializationContext(NbtOps.INSTANCE), access, Set.of(), (key, entries) -> {
            final ByteBuf buffer = Unpooled.buffer();
            protocol.codec().encode(buffer, new ClientboundRegistryDataPacket(key, entries));
            registries.add(buffer);
        });
        final ReadPart part = new ReadPart();
        final Map<String, byte[]> classes = new HashMap<>();
        try (final JarFile file = new JarFile(jar)) {
            for (final Map.Entry<String, String> entry : part.table(ReadPart.VERSION).entrySet()) {
                try (final InputStream in = file.getInputStream(file.getJarEntry(entry.getKey() + ".class"))) {
                    final byte[] bytes = in.readAllBytes();
                    assertEquals(entry.getValue(), ClassSum.of(bytes), entry.getKey());
                    classes.put(entry.getKey() + ".class", bytes);
                }
            }
        }
        original = new Grim(new File(jar), Map.of());
        patched = new Grim(new File(jar), part.patch(ReadPart.VERSION, classes));
    }

    static ByteBuf bytes(final Packet<ClientGamePacketListener> packet) {
        final ByteBuf out = Unpooled.buffer();
        GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access())).codec().encode(out, packet);
        return out;
    }

    private static net.minecraft.core.RegistryAccess access() {
        try {
            return RandomItems.registries();
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ByteBuf equipment(final SplittableRandom random, final int id, final int number) {
        final List<Pair<EquipmentSlot, ItemStack>> slots = new ArrayList<>();
        for (final EquipmentSlot slot : EquipmentSlot.values()) {
            if (slots.isEmpty() || random.nextInt(3) == 0) {
                slots.add(Pair.of(slot, RandomItems.item(random, slots.isEmpty() ? number : random.nextInt(BuiltInRegistries.ITEM.size()), 2)));
            }
        }
        return bytes(new ClientboundSetEquipmentPacket(id, slots));
    }

    private static ByteBuf metadata(final SplittableRandom random, final int id, final int number) {
        final List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
        values.add(new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BYTE, (byte) random.nextInt()));
        for (int at = 1 + random.nextInt(3); at < 25; at += 1 + random.nextInt(6)) {
            values.add(switch (random.nextInt(13)) {
                case 0 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.INT, random.nextInt());
                case 1 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.FLOAT, random.nextInt(9) == 0 ? Float.NaN : (float) random.nextDouble());
                case 2 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.STRING, RandomItems.word(random));
                case 3 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.OPTIONAL_COMPONENT, random.nextBoolean() ? Optional.empty() : Optional.of(RandomItems.text(random)));
                case 4 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.BLOCK_STATE, Block.stateById(random.nextInt(20_000)));
                case 5 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.BOOLEAN, random.nextBoolean());
                case 6 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.OPTIONAL_BLOCK_POS, Optional.of(new net.minecraft.core.BlockPos(random.nextInt(1000), 64, -random.nextInt(1000))));
                case 7 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.OPTIONAL_UUID, Optional.of(new UUID(random.nextLong(), random.nextLong())));
                case 8 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.POSE, Pose.values()[random.nextInt(Pose.values().length)]);
                case 9 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.WOLF_VARIANT, access().lookupOrThrow(Registries.WOLF_VARIANT).get(random.nextInt(9)).orElseThrow());
                case 10 -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.OPTIONAL_UNSIGNED_INT, java.util.OptionalInt.of(random.nextInt(1000)));
                default -> new SynchedEntityData.DataValue<>(at, EntityDataSerializers.ITEM_STACK, RandomItems.item(random, number, 1));
            });
        }
        return bytes(new ClientboundSetEntityDataPacket(id, values));
    }

    private static ByteBuf attributes(final SplittableRandom random, final int id) {
        final List<AttributeInstance> instances = new ArrayList<>();
        for (int i = random.nextInt(8); i >= 0; --i) {
            final AttributeInstance instance = new AttributeInstance(BuiltInRegistries.ATTRIBUTE.get(random.nextInt(BuiltInRegistries.ATTRIBUTE.size())).orElseThrow(), any -> {
            });
            instance.setBaseValue(random.nextDouble() * 20);
            for (int m = random.nextInt(4); m > 0; --m) {
                instance.addOrReplacePermanentModifier(RandomItems.modifier(random));
            }
            instances.add(instance);
        }
        return bytes(new ClientboundUpdateAttributesPacket(id, instances));
    }

    private static final String[] KINDS = {"WrapperPlayServerEntityEquipment", "WrapperPlayServerEntityMetadata", "WrapperPlayServerUpdateAttributes"};
    private static final String[] LISTS = {"getEquipment", "getEntityMetadata", "getProperties"};

    private static Object list(final int kind, final Object wrapper) throws Exception {
        return wrapper.getClass().getMethod(LISTS[kind]).invoke(wrapper);
    }

    private static int entity(final Object wrapper) throws Exception {
        return (int) wrapper.getClass().getMethod("getEntityId").invoke(wrapper);
    }

    private static EmbeddedChannel channel() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.freezeTime();
        return channel;
    }

    /** What the wrappers have when they read without the memory: the player himself is always read. */
    private static Object fresh(final int kind, final ByteBuf packet, final int entity) throws Throwable {
        return patched.read(KINDS[kind], patched.user(channel(), entity, true), packet);
    }

    @Test
    void everythingIsAsIfItHadBeenRead() throws Throwable {
        final SplittableRandom random = new SplittableRandom(1);
        final EmbeddedChannel channel = channel();
        final Object[] users = {patched.user(channel, 1, true), patched.user(channel, 2, true), patched.user(channel(), 3, true)};
        final Object plain = original.user(channel(), 1, true);
        int read = 0;
        int broken = 0;
        for (int number = 0; number < BuiltInRegistries.ITEM.size(); ++number) {
            for (int kind = 0; kind < 3; ++kind) {
                final int id = 100 + random.nextInt(1 << random.nextInt(7, 31));
                final ByteBuf packet = kind == 0 ? equipment(random, id, number) : kind == 1 ? metadata(random, id, number) : attributes(random, id);
                Object expected;
                try {
                    expected = original.read(KINDS[kind], plain, packet);
                } catch (final Throwable e) {
                    ++broken; // GrimAC itself cannot read it, then nor can we, each time
                    for (final Object user : users) {
                        assertEquals(text(e), message(kind, user, packet));
                    }
                    continue;
                }
                ++read;
                final Object same = fresh(kind, packet, id);
                final byte[] back = patched.written(same); // the order of an item's components is another one in each loader
                assertEquals(original.written(expected).length, back.length);
                final List<Object> late = new ArrayList<>();
                for (final Object user : users) {
                    late.add(patched.read(KINDS[kind], user, packet));
                }
                packet.setZero(0, packet.writerIndex()); // the buffer belongs to somebody else by now
                for (final Object wrapper : late) {
                    assertEquals(id, entity(wrapper));
                    final int which = number;
                    final String difference = ReadCheck.differs(list(kind, wrapper), list(kind, same), new IdentityHashMap<>());
                    assertNull(difference, () -> which + " " + difference);
                    org.junit.jupiter.api.Assertions.assertArrayEquals(back, patched.written(wrapper));
                }
                if (kind == 0 && packet.writerIndex() < Reads.MAX_BYTES) {
                    assertTrue(list(kind, late.get(1)) instanceof LateList, "put off");
                }
                if (kind == 1 && packet.writerIndex() < Reads.MAX_BYTES) {
                    assertSame(list(kind, late.get(0)), list(kind, late.get(1)), "read once");
                }
            }
        }
        assertTrue(read > 3000, read + " read, " + broken + " not");
        System.out.println(read + " packets read, " + broken + " that GrimAC cannot read");
        ReadsTest.sweep(channel, 80);
    }

    /** Without the names that the JVM gives anew in each loader. */
    private static String text(final Throwable error) {
        if (error instanceof RuntimeException && error.getClass().getName().startsWith("java.lang.") && !(error instanceof IllegalStateException)) {
            return error.getClass().getName(); // what the JVM throws by itself loses its message when it happens often
        }
        return error.toString().replaceAll("(\\$\\$Lambda|@)[0-9a-fx/]*", "");
    }

    private static @Nullable String message(final int kind, final Object user, final ByteBuf packet) {
        try {
            patched.read(KINDS[kind], user, packet);
            return null;
        } catch (final Throwable e) {
            return text(e);
        }
    }

    @Test
    void brokenPacketsGiveTheSameErrorEachTime() throws Throwable {
        final SplittableRandom random = new SplittableRandom(2);
        final EmbeddedChannel channel = channel();
        final Object[] users = {patched.user(channel, 1, true), patched.user(channel, 2, true)};
        final Object plain = original.user(channel(), 1, true);
        int errors = 0;
        for (int i = 0; i < 6000; ++i) {
            final int kind = random.nextInt(3);
            final ByteBuf packet = kind == 0 ? equipment(random, 50, random.nextInt(1000)) : kind == 1 ? metadata(random, 50, random.nextInt(1000)) : attributes(random, 50);
            if (random.nextBoolean()) {
                packet.writerIndex(3 + random.nextInt(packet.writerIndex() - 3)); // cut off
            } else {
                packet.setByte(3 + random.nextInt(packet.writerIndex() - 3), random.nextInt());
            }
            String expected = null;
            byte[] back = null;
            try {
                original.read(KINDS[kind], plain, packet);
                back = patched.written(fresh(kind, packet, 50));
            } catch (final InvocationTargetException e) {
                continue; // read, but cannot be written; GrimAC never writes these back
            } catch (final Throwable e) {
                expected = text(e);
                ++errors;
            }
            for (int again = 0; again < 2; ++again) {
                for (final Object user : users) {
                    if (expected != null) {
                        assertEquals(expected, message(kind, user, packet));
                    } else {
                        org.junit.jupiter.api.Assertions.assertArrayEquals(back, patched.written(patched.read(KINDS[kind], user, packet)));
                    }
                }
            }
        }
        assertTrue(errors > 500, errors + " errors");
        ReadsTest.sweep(channel, 80);
    }

    @Test
    @SuppressWarnings("unchecked")
    void whatGrimChangesIsHisOwn() throws Throwable {
        final SplittableRandom random = new SplittableRandom(3);
        final EmbeddedChannel channel = channel();
        final Object first = patched.user(channel, 1, true);
        final Object second = patched.user(channel, 2, true);
        final ByteBuf attributes = attributes(random, 77);
        final String all = names(patched.read(KINDS[2], first, attributes));
        for (final Object property : (List<Object>) list(2, patched.read(KINDS[2], second, attributes))) {
            ((List<Object>) property.getClass().getMethod("getModifiers").invoke(property)).clear();
            property.getClass().getMethod("setValue", double.class).invoke(property, -1.0);
        }
        assertEquals(all, names(patched.read(KINDS[2], first, attributes)));
        assertEquals(all, names(fresh(2, attributes, 77)));

        final ByteBuf own = metadata(random, 1, 5); // what the server says about the first player
        final List<Object> his = (List<Object>) list(1, patched.read(KINDS[1], first, own));
        final int size = his.size();
        his.clear();
        final Object others = list(1, patched.read(KINDS[1], second, own));
        assertEquals(size, ((List<Object>) others).size());
        assertNotSame(others, list(1, patched.read(KINDS[1], first, own)));
        assertSame(others, list(1, patched.read(KINDS[1], second, own)));
        ReadsTest.sweep(channel, 80);
    }

    private static String names(final Object attributes) throws Exception {
        final StringBuilder out = new StringBuilder();
        for (final Object property : (List<?>) list(2, attributes)) {
            out.append(property.getClass().getMethod("getValue").invoke(property)).append(property.getClass().getMethod("calcValue").invoke(property)).append(':');
            for (final Object modifier : (List<?>) property.getClass().getMethod("getModifiers").invoke(property)) {
                out.append(modifier.getClass().getMethod("getName").invoke(modifier)).append(modifier.getClass().getMethod("getAmount").invoke(modifier)).append(',');
            }
        }
        return out.toString();
    }

    /** What all items of a kind have in common is one map, and no item can change it for the others. */
    @Test
    void copiesOfItems() throws Throwable {
        final SplittableRandom random = new SplittableRandom(10);
        final Object user = patched.user(channel(), 90, true);
        int copies = 0;
        for (int i = 0; i < 400; ++i) {
            for (final Object worn : (List<?>) list(0, patched.read(KINDS[0], user, equipment(random, 90, random.nextInt(BuiltInRegistries.ITEM.size()))))) {
                final Object item = worn.getClass().getMethod("getItem").invoke(worn);
                final Object copy = item.getClass().getMethod("copy").invoke(item);
                if (item == copy) {
                    continue; // empty
                }
                ++copies;
                final Object own = item.getClass().getMethod("getComponents").invoke(item), other = copy.getClass().getMethod("getComponents").invoke(copy);
                assertEquals(own, other);
                final Map<?, ?> base = part(own, "getBase"), before = Map.copyOf(part(own, "getPatches"));
                assertSame(base, part(other, "getBase"));
                org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, base::clear);
                part(other, "getPatches").clear();
                assertEquals(before, part(own, "getPatches"));
            }
        }
        assertTrue(copies > 400, copies + " copies");
    }

    private static Map<?, ?> part(final Object components, final String name) throws ReflectiveOperationException {
        return (Map<?, ?>) components.getClass().getMethod(name).invoke(components);
    }

    @Test
    void notSharedWithSomebodyWithoutRegistries() throws Throwable {
        final EmbeddedChannel channel = channel();
        final Object known = patched.user(channel, 1, true);
        final Object unknown = patched.user(channel, 2, false); // was there before GrimAC was loaded
        final ByteBuf packet = metadata(new SplittableRandom(4), 90, 7);
        final Object kept = list(1, patched.read(KINDS[1], known, packet));
        assertSame(kept, list(1, patched.read(KINDS[1], known, packet)));
        assertNotSame(kept, list(1, patched.read(KINDS[1], unknown, packet)));
        final ByteBuf worn = equipment(new SplittableRandom(5), 90, 7);
        patched.read(KINDS[0], known, worn);
        assertFalse(list(0, patched.read(KINDS[0], unknown, worn)) instanceof LateList);
        ReadsTest.sweep(channel, 80);
    }

    @Test
    void whoLeavesIsForgotten() throws Throwable {
        final EmbeddedChannel stays = channel();
        final Object user = patched.user(stays, 1, true);
        final ByteBuf shared = metadata(new SplittableRandom(6), 91, 7);
        final WeakReference<Object> left = leave(stays, shared);
        assertNotNull(patched.read(KINDS[1], user, shared));
        ReadsTest.sweep(stays, 1);
        assertNotNull(patched.read(KINDS[1], user, shared)); // still in use
        for (int i = 0; i < 20 && left.get() != null; ++i) {
            System.gc();
            Thread.sleep(20L);
        }
        assertNull(left.get());
        ReadsTest.sweep(stays, 80);
    }

    private static WeakReference<Object> leave(final EmbeddedChannel stays, final ByteBuf shared) throws Throwable {
        patched.read(KINDS[0], patched.user(stays, 9, true), equipment(new SplittableRandom(7), 92, 8)); // the loop that sweeps goes on
        patched.read(KINDS[1], patched.user(stays, 9, true), metadata(new SplittableRandom(8), 93, 8));
        final EmbeddedChannel leaves = channel();
        final Object user = patched.user(leaves, 2, true);
        for (int i = 0; i < 2; ++i) {
            patched.read(KINDS[0], user, equipment(new SplittableRandom(7), 92, 8));
            patched.read(KINDS[1], user, shared);
            patched.read(KINDS[1], user, metadata(new SplittableRandom(9), 94, 8));
        }
        leaves.close();
        return new WeakReference<>(user);
    }
}

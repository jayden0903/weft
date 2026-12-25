package weft.compat.grim;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import weft.Switch;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;

/** Puts {@link Reads} into GrimAC: where a wrapper of PacketEvents reads the packet of an event. */
public final class ReadPart implements PatchedPlugin {

    static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    static final String CODE = "weft/compat/grim/readcode/";
    private static final String GRIM = "ac/grim/grimac/";
    private static final String EVENTS = GRIM + "shaded/com/github/retrooper/packetevents/";

    static final List<String> CHANGED = List.of(EVENTS + "wrapper/PacketWrapper", EVENTS + "wrapper/play/server/WrapperPlayServerEntityEquipment");

    /**
     * Every class that is changed or relied on, see {@link weft.compat.ClassSum}: how an event is read and written back, what
     * the three wrappers consist of, and all of GrimAC that uses them. A name with a slash in front is one of PacketEvents.
     */
    private static final String SUMS = """
        b028eecf7a4eef28 /wrapper/PacketWrapper
        459ab2d9e5c1e911 /wrapper/PacketWrapper$Reader
        8d4593608305ddf3 /wrapper/play/server/WrapperPlayServerEntityEquipment
        9c5637f84183ea00 /wrapper/play/server/WrapperPlayServerEntityMetadata
        d8c91927926a9e7b /wrapper/play/server/WrapperPlayServerUpdateAttributes
        31ea58b845493361 /wrapper/play/server/WrapperPlayServerUpdateAttributes$Property
        4e96622c9c93213e /wrapper/play/server/WrapperPlayServerUpdateAttributes$PropertyModifier
        78a6da8324f11642 /wrapper/play/server/WrapperPlayServerUpdateAttributes$PropertyModifier$Operation
        b0be3f0e38f241c5 /PacketEvents
        6d064e42a7afa546 /PacketEventsAPI
        57ee1d11540721ea /event/EventManager
        279c20e84da5b477 /event/PacketListenerCommon
        19c374fb7622d174 /event/PacketSendEvent
        178a305358c92712 /event/ProtocolPacketEvent
        71867fff57f534ac /manager/server/ServerVersion
        59e2ff842797a82e /protocol/component/PatchableComponentMap
        733c598fd08e35b7 /protocol/component/StaticComponentMap
        fd76549c2af29fed /protocol/entity/data/EntityData
        179ed36c66518c68 /protocol/entity/data/EntityDataType
        d8b1d4d7eaddc784 /protocol/entity/data/EntityDataTypes
        744050cfa42e33fa /protocol/item/ItemStack
        e99377fcc0055fd1 /protocol/item/ItemStackSerialization
        0458ae9aa71a7bf6 /protocol/player/ClientVersion
        815ee5f5d959a8b1 /protocol/player/Equipment
        81905921768d7098 /protocol/player/EquipmentSlot
        3969207285d39ce9 /protocol/player/User
        a17025519a25a535 /protocol/world/dimension/DimensionTypes
        3193a3bed005ca84 /resources/ResourceLocation
        1493e5d41d7ddbc5 /manager/InternalPacketListener
        b36fe35a0bcfc890 /util/adventure/AdventureNBTSerializer
        d1189d6de743fba2 /util/adventure/AdventureNBTSerializer$NBTReader
        96886161a30f47b2 /util/adventure/AdventureSerializer
        0d82df0fa3efa8b6 /protocol/nbt/codec/NBTCodec
        91524a2337739943 /protocol/nbt/serializer/DefaultNBTSerializer
        6d0c77555adcbba9 /protocol/nbt/serializer/NBTSerializer
        0149903127231947 /protocol/nbt/NBTLimiter
        b497dce6c212163f /protocol/nbt/NBTLimiter$2
        ee6c493ce17b39ba /protocol/attribute/Attribute
        b68c33bc8b2ccbe8 /util/PacketEventsImplHelper
        0cbce3434b6fd8ec /util/PacketTransformationUtil
        afe63dd820823158 /util/mappings/GlobalRegistryHolder
        775a9b215aa47ff8 /util/mappings/IRegistryHolder
        8cf117b03255178e /util/mappings/IRegistry
        60b67cc8be4bdb64 /util/mappings/VersionedRegistry
        c613cf82dd69768c /util/mappings/SimpleRegistry
        d6e5320551b09be9 /util/mappings/SynchronizedRegistriesHandler
        99a8a9c321337183 /util/mappings/SynchronizedRegistriesHandler$RegistryEntry
        407b943ef6118204 events/packets/PacketEntityReplication
        db2fd3c2d5b22d68 events/packets/PacketSelfMetadataListener
        c68c0e8bed01942e predictionengine/PlayerBaseTick
        9e24fe7b14245490 predictionengine/movementtick/MovementTickerStrider
        3ecb77c2616ef6e8 utils/data/attribute/ValuedAttribute
        a37c061e6a5a26be utils/data/attribute/ValuedAttribute$1
        4735718c0dee7f5c utils/data/packetentity/PacketEntity
        f962c6a6fe72b51a utils/data/packetentity/PacketEntitySelf
        0566fa2d1e0b50cb utils/data/packetentity/PacketEntitySelf$1
        88c05a7aad88b6cd utils/latency/CompensatedEntities
        a8a3315d478b566a utils/nmsutil/WatchableIndexUtil
        """;

    @Override
    public String plugin() {
        return "GrimAC";
    }

    @Override
    public boolean on() {
        return Reads.SWITCH.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final String name = line.substring(line.indexOf(' ') + 1);
            out.put(name.startsWith("/") ? EVENTS + name.substring(1) : GRIM + name, line.substring(0, line.indexOf(' ')));
        }
        return out;
    }

    private static final String COMPONENTS = EVENTS + "protocol/component/PatchableComponentMap";
    private static final Switch SHARED = Grim.part("components");

    /**
     * The components of a kind of item, which every item of this kind has, lie in a map that nobody can change. An item that is read or copied makes a copy of it all the
     * same, and GrimAC copies what a player holds with every movement. A map that this class or the one for the kinds has made is used as it is.
     */
    private static byte[] shareComponents(final byte[] original) {
        final ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, 0);
        final String registries = 'L' + EVENTS + "util/mappings/IRegistryHolder;", usual = "(Ljava/util/Map;Ljava/util/Map;" + registries + ")V";
        final String shares = usual.replace(")V", "Ljava/lang/Void;)V");
        int changed = 0;
        for (final MethodNode method : node.methods) {
            final boolean ofKind = method.name.equals("<init>") && method.desc.startsWith("(L" + EVENTS + "protocol/component/StaticComponentMap;");
            if (!ofKind && !method.name.equals("copy") && !method.name.equals("withRegistries")) {
                continue;
            }
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof final MethodInsnNode call && call.owner.equals(node.name) && call.name.equals("<init>")) {
                    if (!call.desc.equals(usual)) {
                        throw new IllegalStateException("not the code that is known: " + node.name + '.' + method.name + method.desc);
                    }
                    method.instructions.insertBefore(call, new InsnNode(Opcodes.ACONST_NULL));
                    call.desc = shares;
                    ++method.maxStack;
                    ++changed;
                }
            }
        }
        if (changed != 6) {
            throw new IllegalStateException("not the code that is known: " + node.name);
        }
        final MethodNode constructor = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, "<init>", shares, null, null);
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        final String[] fields = {"base", "patches", "registries"};
        for (int i = 0; i < fields.length; ++i) {
            constructor.visitVarInsn(Opcodes.ALOAD, 0);
            constructor.visitVarInsn(Opcodes.ALOAD, i + 1);
            constructor.visitFieldInsn(Opcodes.PUTFIELD, node.name, fields[i], i == 2 ? registries : "Ljava/util/Map;");
        }
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(2, 5);
        node.methods.add(constructor);
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        Reads.forget();
        Texts.forget();
        final Map<String, byte[]> out = new HashMap<>();
        for (final String name : CHANGED) {
            try (final InputStream in = ReadPart.class.getResourceAsStream('/' + CODE + name + ".class")) {
                out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), in.readAllBytes(), CODE, Map.of()));
            }
        }
        if (SHARED.enabled()) {
            out.put(COMPONENTS + ".class", shareComponents(classes.get(COMPONENTS + ".class")));
        }
        return out;
    }

    @Override
    public String items(final String version) {
        return "reads. Off: -Dweft.grim.reads=false";
    }
}

package weft.compat.grim;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.LoggerFactory;
import weft.Switch;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;
import weft.net.PacketWatcher;

/**
 * Packets that no listener in GrimAC acts on, see {@link Listeners}, are not given to it, and the others only to those who act. Its handler
 * says beforehand which packets it would hand on as they are ({@link PacketWatcher}), so that they can go past the whole pipeline
 * ({@link weft.net.Pass}). GrimAC's own methods stay as they are, except that two loops go over a shorter list.
 */
public final class PassPart implements PatchedPlugin {

    public static final Switch SWITCH = Grim.part("pass");

    static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    static final String CODE = "weft/compat/grim/passcode/";

    private static final String GRIM = "ac/grim/grimac/";
    private static final String EVENTS = GRIM + "shaded/com/github/retrooper/packetevents/";
    static final String ENCODER = GRIM + "shaded/io/github/retrooper/packetevents/injector/handlers/PacketEventsEncoder";
    static final String MANAGER = EVENTS + "event/EventManager";
    static final String CHECKS = GRIM + "manager/CheckManager";
    static final List<String> CHANGED = List.of(ENCODER, MANAGER, CHECKS);

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}. Made by {@code weft.compat.grim.PassSums}, checked by {@code PassPartTest}. */
    private static final String SUMS = """
        5e0047da9f96daf5 GrimAPI
        28e61278e7a3b2ed checks/Check
        702bac9a4be6af52 checks/GrimProcessor
        c096a0534c62a17f checks/impl/badpackets/BadPacketsM
        9bd2bb37320f15da checks/impl/badpackets/BadPacketsO
        54b15cf6822e0fa4 checks/impl/badpackets/BadPacketsP
        cb3599eefca9c466 checks/impl/crash/CrashD
        6d310bcb3b9b3897 checks/impl/misc/Post
        d427a73645b6a81f checks/impl/velocity/ExplosionHandler
        c010847a8b735aaa checks/impl/velocity/KnockbackHandler
        b39c09aeab385c02 checks/type/PacketSendListener
        fab2d03bb0d2a0e9 checks/type/PreViaPacketSendListener
        c05da85be7062385 events/packets/BedStateTracker
        1143f199444b7f9a events/packets/CheckManagerListener
        ad104ee19f4d71b0 events/packets/PacketBlockAction
        10f83a2def0e0d6b events/packets/PacketChangeGameState
        f6bc4308094b19f2 events/packets/PacketEntityAction
        407b943ef6118204 events/packets/PacketEntityReplication
        9c6aeaf78a384d96 events/packets/PacketHidePlayerInfo
        5547674c3461ef17 events/packets/PacketPingListener
        fcf9b7c5dfdcb12a events/packets/PacketPlayerAbilities
        84dee3ce060af267 events/packets/PacketPlayerAttack
        2f859562ad47b7b7 events/packets/PacketPlayerCooldown
        ffa1bdadf9c4778f events/packets/PacketPlayerDigging
        9ba6e433568df6d0 events/packets/PacketPlayerJoinQuit
        345e0891e00a93be events/packets/PacketPlayerRespawn
        333cb257cd128fcc events/packets/PacketPlayerSteer
        86bd78ee7d397d78 events/packets/PacketPlayerTick
        7e83047a041f489d events/packets/PacketPluginMessage
        db2fd3c2d5b22d68 events/packets/PacketSelfMetadataListener
        796c3bc767b3f68b events/packets/PacketServerPlayerRotation
        9b93134c18110543 events/packets/PacketServerTags
        0360e4a05c118fd0 events/packets/PacketServerTeleport
        65426a99974763e7 events/packets/PacketWorldBorder
        b47015651211426c events/packets/PreViaCheckManagerListener
        5f6122515a4d2fc7 events/packets/ProxyAlertMessenger
        7e1f6dcda13e6e26 events/packets/worldreader/BasePacketWorldReader
        312688c61844e9db events/packets/worldreader/PacketWorldReaderEighteen
        180617ae62c659a8 manager/CheckManager
        d091dae74b7ac4a6 manager/init/start/PacketManager
        024931a2700ec404 player/GrimPlayer
        b0be3f0e38f241c5 shaded/com/github/retrooper/packetevents/PacketEvents
        6d064e42a7afa546 shaded/com/github/retrooper/packetevents/PacketEventsAPI
        57ee1d11540721ea shaded/com/github/retrooper/packetevents/event/EventManager
        0fc38521075ca1d3 shaded/com/github/retrooper/packetevents/event/PacketEvent
        29c80065c86a01b7 shaded/com/github/retrooper/packetevents/event/PacketListenerAbstract
        279c20e84da5b477 shaded/com/github/retrooper/packetevents/event/PacketListenerCommon
        19c374fb7622d174 shaded/com/github/retrooper/packetevents/event/PacketSendEvent
        178a305358c92712 shaded/com/github/retrooper/packetevents/event/ProtocolPacketEvent
        a82dd261049f215a shaded/com/github/retrooper/packetevents/event/simple/PacketPlaySendEvent
        1493e5d41d7ddbc5 shaded/com/github/retrooper/packetevents/manager/InternalPacketListener
        71867fff57f534ac shaded/com/github/retrooper/packetevents/manager/server/ServerVersion
        69ab7163c9ecba1f shaded/com/github/retrooper/packetevents/protocol/ConnectionState
        039b1fcce21ffe27 shaded/com/github/retrooper/packetevents/protocol/PacketSide
        85186fd7ecd4eb46 shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType
        c2f58f7cb38275bb shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType$Play
        e54fab05a2f9985e shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType$Play$Server
        0458ae9aa71a7bf6 shaded/com/github/retrooper/packetevents/protocol/player/ClientVersion
        3969207285d39ce9 shaded/com/github/retrooper/packetevents/protocol/player/User
        06a4a67028e6e4ab shaded/com/github/retrooper/packetevents/settings/PacketEventsSettings
        95526f8ba854e077 shaded/com/github/retrooper/packetevents/util/EventCreationUtil
        b68c33bc8b2ccbe8 shaded/com/github/retrooper/packetevents/util/PacketEventsImplHelper
        b028eecf7a4eef28 shaded/com/github/retrooper/packetevents/wrapper/PacketWrapper
        fbf7bd41f77dc979 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityAnimation
        9c5637f84183ea00 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityMetadata
        785e7e7e8495264e shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityVelocity
        306503a1f828e769 shaded/io/github/retrooper/packetevents/injector/connection/ServerConnectionInitializer
        ac3bded5ce489fb1 shaded/io/github/retrooper/packetevents/injector/handlers/PacketEventsEncoder
        4f6b7094b9d105ab shaded/io/github/retrooper/packetevents/manager/InternalBukkitPacketListener
        8330776171d88242 shaded/io/github/retrooper/packetevents/util/viaversion/ViaVersionUtil
        493eb00e9301e7f9 utils/anticheat/PlayerDataManager
        87fd85cdd7c09f30 utils/latency/CompensatedCameraEntity
        88c05a7aad88b6cd utils/latency/CompensatedEntities
        2d3a2daee6c6bd77 utils/latency/CompensatedInventory
        16b9bfb9a5f7644d utils/team/TeamHandler
        """;

    @Override
    public String plugin() {
        return "GrimAC";
    }

    @Override
    public boolean on() {
        return SWITCH.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final int space = line.indexOf(' ');
            out.put(GRIM + line.substring(space + 1), line.substring(0, space));
        }
        return out;
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        final Map<String, byte[]> out = new HashMap<>();
        for (final String name : CHANGED) {
            try (final InputStream in = PassPart.class.getResourceAsStream('/' + CODE + name + ".class")) {
                out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), in.readAllBytes(), CODE, Map.of()));
            }
        }
        change(out, ENCODER, node -> node.interfaces.add(Type.getInternalName(PacketWatcher.class)));
        change(out, MANAGER, node -> shorten(node, "callEvent", "listeners", "event/PacketListenerCommon", "event/PacketEvent", true));
        change(out, CHECKS, node -> shorten(node, "onPacketSend", "packetSendListeners", null, "event/PacketSendEvent", false));
        return out;
    }

    @Override
    public String items(final String version) {
        return "packets that nobody acts on go past it. Off: -Dweft.grim.pass=false";
    }

    private static void change(final Map<String, byte[]> classes, final String name, final java.util.function.Consumer<ClassNode> how) {
        final ClassNode node = new ClassNode();
        new ClassReader(classes.get(name + ".class")).accept(node, 0);
        how.accept(node);
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        classes.put(name + ".class", writer.toByteArray());
    }

    /** {@code for (listener : this.list)} becomes {@code for (listener : this.weft$acting(this.list, event, early))} */
    private static void shorten(final ClassNode node, final String method, final String list, final String type, final String event, final boolean withPass) {
        final String of = "[L" + (type == null ? GRIM + "checks/type/PacketSendListener" : EVENTS + type) + ';';
        final String sent = 'L' + EVENTS + event + ';';
        final AbstractInsnNode read = only(node, method, i -> i.getOpcode() == Opcodes.GETFIELD && i instanceof final FieldInsnNode f && f.name.equals(list) && f.desc.equals(of));
        final MethodNode in = methodOf(node, read);
        final AbstractInsnNode self = read.getPrevious();
        if (!(self instanceof final VarInsnNode v) || v.getOpcode() != Opcodes.ALOAD || v.var != 0 || !in.desc.startsWith('(' + sent)) {
            throw new IllegalStateException("not the code that is known: " + node.name + '.' + method);
        }
        final InsnList call = new InsnList();
        call.add(new VarInsnNode(Opcodes.ALOAD, 1));
        if (withPass) {
            call.add(new VarInsnNode(Opcodes.ILOAD, 3));
        }
        call.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, node.name, "weft$acting", '(' + of + sent + (withPass ? "Z)" : ")") + of, false));
        in.instructions.insertBefore(self, new VarInsnNode(Opcodes.ALOAD, 0)); // whose method it is
        in.instructions.insert(read, call);
        in.maxStack = Math.max(in.maxStack, withPass ? 4 : 3);
    }

    private static AbstractInsnNode only(final ClassNode node, final String method, final Predicate<AbstractInsnNode> what) {
        AbstractInsnNode found = null;
        for (final MethodNode in : node.methods) {
            if (!in.name.equals(method)) {
                continue;
            }
            for (final AbstractInsnNode instruction : in.instructions) {
                if (what.test(instruction)) {
                    if (found != null) {
                        throw new IllegalStateException("not the code that is known: " + node.name + '.' + method);
                    }
                    found = instruction;
                }
            }
        }
        if (found == null) {
            throw new IllegalStateException("not the code that is known: " + node.name + '.' + method);
        }
        return found;
    }

    private static MethodNode methodOf(final ClassNode node, final AbstractInsnNode instruction) {
        for (final MethodNode in : node.methods) {
            if (in.instructions.contains(instruction)) {
                return in;
            }
        }
        throw new IllegalStateException();
    }

    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** Says once for each class why everything goes through GrimAC again. */
    static void report(final String listener) {
        if (REPORTED.add(listener)) {
            LoggerFactory.getLogger(PassPart.class).info("[Weft] {} listens to packets through GrimAC and is not known, so GrimAC is given every packet", listener);
        }
    }
}

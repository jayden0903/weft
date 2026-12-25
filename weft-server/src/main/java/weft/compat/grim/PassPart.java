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
 * ({@link weft.net.Pass}). GrimAC's own methods stay as they are, except that some loops go over a shorter list. The most frequent packets that somebody acts
 * on go the same way, see {@link Moves}.
 */
public final class PassPart implements PatchedPlugin {

    public static final Switch SWITCH = Grim.part("pass");
    /** What somebody acts on is given to GrimAC without a promise and without the way through the pipeline. */
    static final Switch DIRECT = Grim.part("direct");

    static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    static final String CODE = "weft/compat/grim/passcode/";

    private static final String GRIM = "ac/grim/grimac/";
    private static final String EVENTS = GRIM + "shaded/com/github/retrooper/packetevents/";
    static final String ENCODER = GRIM + "shaded/io/github/retrooper/packetevents/injector/handlers/PacketEventsEncoder";
    static final String MANAGER = EVENTS + "event/EventManager";
    static final String CHECKS = GRIM + "manager/CheckManager";
    static final String ENTITIES = GRIM + "events/packets/PacketEntityReplication";
    static final List<String> CHANGED = List.of(ENCODER, MANAGER, CHECKS, ENTITIES);

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}. Made by {@code weft.compat.grim.PassSums}, checked by {@code PassPartTest}. */
    private static final String SUMS = """
        5e0047da9f96daf5 GrimAPI
        28e61278e7a3b2ed checks/Check
        702bac9a4be6af52 checks/GrimProcessor
        fc132873a5f4b5fe checks/impl/badpackets/BadPacketsA
        e846dba895eae9b7 checks/impl/badpackets/BadPacketsC
        f3a8d08c692d4988 checks/impl/badpackets/BadPacketsD
        6edc3a224704d54d checks/impl/badpackets/BadPacketsE
        f8a56c2b3344c21f checks/impl/badpackets/BadPacketsF
        fc55fd7eb90387fe checks/impl/badpackets/BadPacketsG
        703437070ba17418 checks/impl/badpackets/BadPacketsH
        6cc9fefaf97e19bd checks/impl/badpackets/BadPacketsI
        61c3b52e759f070a checks/impl/badpackets/BadPacketsJ
        1b781cced945b628 checks/impl/badpackets/BadPacketsK
        a45e3cd8104512c0 checks/impl/badpackets/BadPacketsL
        c096a0534c62a17f checks/impl/badpackets/BadPacketsM
        9bd2bb37320f15da checks/impl/badpackets/BadPacketsO
        54b15cf6822e0fa4 checks/impl/badpackets/BadPacketsP
        7237508eda1baf70 checks/impl/badpackets/BadPacketsQ
        219bffd3a48869d6 checks/impl/badpackets/BadPacketsR
        87af2a8403dc35ec checks/impl/badpackets/BadPacketsS
        ff2504f5b828fbe0 checks/impl/badpackets/BadPacketsU
        042ea15b9afe9e4f checks/impl/badpackets/BadPacketsV
        d33cc94a35b65df8 checks/impl/badpackets/BadPacketsX
        fcc4d4ce526dda4a checks/impl/badpackets/BadPacketsY
        a62444bb8c3f20ff checks/impl/badpackets/BadPacketsZ
        40ba34051e52e2ab checks/impl/breaking/FastBreak
        dd5d3e119d0a4220 checks/impl/breaking/MultiBreak
        e14abba20817eebc checks/impl/breaking/NoSwingBreak
        d0a42546777efffb checks/impl/chat/ChatA
        39fc5bf1a9b9447c checks/impl/chat/ChatB
        2be5d9c90e3aab1c checks/impl/chat/ChatC
        0a1e2e78cbf4e05c checks/impl/chat/ChatD
        f0cbb95ef838c3c5 checks/impl/combat/InvalidInteractCursor
        403052d5fea6120d checks/impl/combat/MultiInteractA
        ed084db0a8d2591a checks/impl/combat/MultiInteractB
        9b877a48b4480bae checks/impl/combat/Reach
        e41c09ba2a271591 checks/impl/combat/SelfInteract
        072388e1a2c70733 checks/impl/crash/CrashB
        cb3599eefca9c466 checks/impl/crash/CrashD
        931facdda0f60adc checks/impl/crash/CrashE
        94d494a93fe5fd4a checks/impl/crash/CrashF
        2523a44d880f67b3 checks/impl/crash/CrashG
        ff17ade48ec94c56 checks/impl/crash/CrashH
        05ce5aa8fbd66710 checks/impl/crash/CrashI
        31c1a55b25cd9887 checks/impl/elytra/ElytraB
        63ee5cce131eeb6d checks/impl/elytra/ElytraC
        57ebd6f84567a5af checks/impl/elytra/ElytraD
        d22848f8a6cde42b checks/impl/elytra/ElytraE
        cc8f698cc951833e checks/impl/elytra/ElytraF
        f1b6b158b65dbc31 checks/impl/elytra/ElytraG
        f8878f65691c79a2 checks/impl/elytra/ElytraH
        6b0092794024cb9e checks/impl/elytra/ElytraI
        847df052af558726 checks/impl/exploit/ExploitA
        69bb33cb3a2ca124 checks/impl/exploit/ExploitB
        0c53cb02685b6057 checks/impl/groundspoof/NoFall
        084aed933aff88b7 checks/impl/misc/ClientBrand
        6d310bcb3b9b3897 checks/impl/misc/Post
        c96e1be9b4f348cf checks/impl/movement/SetbackBlocker
        e9ad5375b5b7eda5 checks/impl/multiactions/MultiActionsA
        3e63ad10c89899de checks/impl/multiactions/MultiActionsC
        bff5c3917a17e45c checks/impl/multiactions/MultiActionsD
        bb5f8a66ddbd88a6 checks/impl/multiactions/MultiActionsE
        eb02bb7c2db4ed86 checks/impl/multiactions/MultiActionsF
        b56424d7d2161d2f checks/impl/multiactions/MultiActionsG
        b482fb957704ea2b checks/impl/packetorder/PacketOrderA
        7d70205a8f046ba8 checks/impl/packetorder/PacketOrderB
        3df4f1f44ad36be3 checks/impl/packetorder/PacketOrderC
        ca1d85221b3d24c6 checks/impl/packetorder/PacketOrderD
        0e21d97a99cd641d checks/impl/packetorder/PacketOrderE
        f7844c570d445f6f checks/impl/packetorder/PacketOrderF
        7066dfa5a22b2ba1 checks/impl/packetorder/PacketOrderG
        050f66dde7cdda0f checks/impl/packetorder/PacketOrderH
        0b47d5c94860d808 checks/impl/packetorder/PacketOrderI
        dd19f1fafe8e2a21 checks/impl/packetorder/PacketOrderJ
        fc040d195666ca52 checks/impl/packetorder/PacketOrderK
        068e3e846d026714 checks/impl/packetorder/PacketOrderL
        fa68b582b19c0300 checks/impl/packetorder/PacketOrderM
        5aa10a150b7fe3d5 checks/impl/packetorder/PacketOrderN
        c90b5b1aaf8a1d94 checks/impl/packetorder/PacketOrderO
        6beb9d3bb878009b checks/impl/packetorder/PacketOrderProcessor
        3bc694db41c0357a checks/impl/scaffolding/MultiPlace
        fcf80d80426953c1 checks/impl/sprint/SprintD
        8de7714285775564 checks/impl/sprint/SprintE
        090c4e07765bd781 checks/impl/timer/NegativeTimer
        bc6124e8f7856326 checks/impl/timer/Timer
        803b50b763f94fdf checks/impl/vehicle/VehicleA
        c5064054337a3449 checks/impl/vehicle/VehicleB
        d8b55341b7f293ae checks/impl/vehicle/VehicleD
        d48b5cb72f515ec4 checks/impl/vehicle/VehicleE
        436e695e327ac5ce checks/impl/vehicle/VehicleF
        d427a73645b6a81f checks/impl/velocity/ExplosionHandler
        c010847a8b735aaa checks/impl/velocity/KnockbackHandler
        2a4720abc72d9a5e checks/type/BlockPlaceCheck
        acb4729a7b665ef1 checks/type/PacketReceiveListener
        b39c09aeab385c02 checks/type/PacketSendListener
        b3899353c79434e8 checks/type/PreViaPacketReceiveListener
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
        d38e5c6e6503fd15 events/packets/worldreader/PacketWorldReaderEight
        312688c61844e9db events/packets/worldreader/PacketWorldReaderEighteen
        24f7011fda783589 manager/AttackCooldownHandler
        180617ae62c659a8 manager/CheckManager
        d091dae74b7ac4a6 manager/init/start/PacketManager
        024931a2700ec404 player/GrimPlayer
        b0be3f0e38f241c5 shaded/com/github/retrooper/packetevents/PacketEvents
        6d064e42a7afa546 shaded/com/github/retrooper/packetevents/PacketEventsAPI
        57ee1d11540721ea shaded/com/github/retrooper/packetevents/event/EventManager
        0fc38521075ca1d3 shaded/com/github/retrooper/packetevents/event/PacketEvent
        c06d053513cd0eca shaded/com/github/retrooper/packetevents/event/PacketListener$1
        29c80065c86a01b7 shaded/com/github/retrooper/packetevents/event/PacketListenerAbstract
        279c20e84da5b477 shaded/com/github/retrooper/packetevents/event/PacketListenerCommon
        2dd55ba137b975b7 shaded/com/github/retrooper/packetevents/event/PacketReceiveEvent
        19c374fb7622d174 shaded/com/github/retrooper/packetevents/event/PacketSendEvent
        178a305358c92712 shaded/com/github/retrooper/packetevents/event/ProtocolPacketEvent
        c4f8a25bba5d9510 shaded/com/github/retrooper/packetevents/event/simple/PacketPlayReceiveEvent
        a82dd261049f215a shaded/com/github/retrooper/packetevents/event/simple/PacketPlaySendEvent
        1493e5d41d7ddbc5 shaded/com/github/retrooper/packetevents/manager/InternalPacketListener
        71867fff57f534ac shaded/com/github/retrooper/packetevents/manager/server/ServerVersion
        69ab7163c9ecba1f shaded/com/github/retrooper/packetevents/protocol/ConnectionState
        039b1fcce21ffe27 shaded/com/github/retrooper/packetevents/protocol/PacketSide
        03127c3ca2769fb6 shaded/com/github/retrooper/packetevents/protocol/entity/EntityPositionData
        85186fd7ecd4eb46 shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType
        c2f58f7cb38275bb shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType$Play
        e4865978a60cb022 shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType$Play$Client
        e54fab05a2f9985e shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType$Play$Server
        0458ae9aa71a7bf6 shaded/com/github/retrooper/packetevents/protocol/player/ClientVersion
        3969207285d39ce9 shaded/com/github/retrooper/packetevents/protocol/player/User
        06a4a67028e6e4ab shaded/com/github/retrooper/packetevents/settings/PacketEventsSettings
        95526f8ba854e077 shaded/com/github/retrooper/packetevents/util/EventCreationUtil
        f1dcbbbb9342cacd shaded/com/github/retrooper/packetevents/util/LogManager
        b68c33bc8b2ccbe8 shaded/com/github/retrooper/packetevents/util/PacketEventsImplHelper
        b028eecf7a4eef28 shaded/com/github/retrooper/packetevents/wrapper/PacketWrapper
        99bb956db54e4b29 shaded/com/github/retrooper/packetevents/wrapper/play/client/WrapperPlayClientPlayerFlying
        fbf7bd41f77dc979 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityAnimation
        9c5637f84183ea00 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityMetadata
        e65f4edac2088b17 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityPositionSync
        29451ff2f631b3f8 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityRelativeMove
        a18b94623bb1304e shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityRelativeMoveAndRotation
        a8c9a221f7a50233 shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityRotation
        785e7e7e8495264e shaded/com/github/retrooper/packetevents/wrapper/play/server/WrapperPlayServerEntityVelocity
        306503a1f828e769 shaded/io/github/retrooper/packetevents/injector/connection/ServerConnectionInitializer
        ac3bded5ce489fb1 shaded/io/github/retrooper/packetevents/injector/handlers/PacketEventsEncoder
        4f6b7094b9d105ab shaded/io/github/retrooper/packetevents/manager/InternalBukkitPacketListener
        8330776171d88242 shaded/io/github/retrooper/packetevents/util/viaversion/ViaVersionUtil
        493eb00e9301e7f9 utils/anticheat/PlayerDataManager
        7dedb2bf766274b8 utils/data/TrackerData
        3ebd74acb216fbf8 utils/data/interpolation/EntityMovementTransaction
        87fd85cdd7c09f30 utils/latency/CompensatedCameraEntity
        88c05a7aad88b6cd utils/latency/CompensatedEntities
        2d3a2daee6c6bd77 utils/latency/CompensatedInventory
        04adfa7c87e29a2c utils/latency/LatencyUtils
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
        change(out, MANAGER, node -> shorten(node, "callEvent", "listeners", EVENTS + "event/PacketListenerCommon", "event/PacketEvent", true));
        change(out, CHECKS, node -> {
            shorten(node, "onPacketSend", "packetSendListeners", GRIM + "checks/type/PacketSendListener", "event/PacketSendEvent", false);
            shorten(node, "onPacketReceive", "packetReceiveListeners", GRIM + "checks/type/PacketReceiveListener", "event/PacketReceiveEvent", false);
            shorten(node, "onPreViaPacketReceive", "preViaPacketReceiveListeners", GRIM + "checks/type/PreViaPacketReceiveListener", "event/PacketReceiveEvent", false);
        });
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
        final String of = "[L" + type + ';';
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

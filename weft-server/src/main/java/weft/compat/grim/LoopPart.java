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
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import weft.Switch;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;

/**
 * Puts {@link Loops} into GrimAC. Its own methods stay as they are except for single calls: where it asks an entity for its box, and where it
 * puts tasks into its list and takes them out. What it decides, logs and runs is still its own code.
 */
public final class LoopPart implements PatchedPlugin {

    private static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    private static final String CODE = "weft/compat/grim/loops/";
    private static final String TASKS = Type.getInternalName(Loops.Tasks.class);

    private static final String TICKER = "ac/grim/grimac/predictionengine/movementtick/MovementTicker";
    private static final String LATENCY = "ac/grim/grimac/utils/latency/LatencyUtils";
    private static final String ENTITY = "ac/grim/grimac/utils/data/packetentity/PacketEntity";
    private static final String BOX = "ac/grim/grimac/utils/collisions/datatypes/SimpleCollisionBox";
    private static final String MOVE = "ac/grim/grimac/utils/data/interpolation/EntityMovementTransaction";
    private static final String ENTITIES = "ac/grim/grimac/utils/latency/CompensatedEntities";
    private static final String MAP = "ac/grim/grimac/shaded/fastutil/ints/Int2ObjectOpenHashMap";
    private static final String REPLICATION = "ac/grim/grimac/events/packets/PacketEntityReplication";
    private static final List<String> TEMPLATES = List.of(ENTITY, "ac/grim/grimac/utils/data/interpolation/LegacyEntityInterpolation", "ac/grim/grimac/utils/data/ReachInterpolationData");

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}. */
    private static final String SUMS = """
        bb2a391f9ad34306 predictionengine/movementtick/MovementTicker
        04adfa7c87e29a2c utils/latency/LatencyUtils
        4735718c0dee7f5c utils/data/packetentity/PacketEntity
        598a56b4e61edf60 utils/data/interpolation/LegacyEntityInterpolation
        d21cd4fb25fbff20 utils/data/ReachInterpolationData
        242b64670a127880 utils/data/interpolation/EntityInterpolation
        1f729af6bcf99717 utils/data/interpolation/EntityInterpolations
        3ebd74acb216fbf8 utils/data/interpolation/EntityMovementTransaction
        b4db36e5327ab9bd utils/data/TrackedPosition
        c85c03203524d722 utils/data/IntToObjectPair
        3ecb77c2616ef6e8 utils/data/attribute/ValuedAttribute
        bb7ab937b6265698 utils/collisions/datatypes/SimpleCollisionBox
        1762ae40ddd79431 utils/nmsutil/GetBoundingBox
        6de5a9ea894e907d utils/nmsutil/BoundingBoxSize
        27cce11c563e1dc9 utils/enums/Pose
        88c05a7aad88b6cd utils/latency/CompensatedEntities
        407b943ef6118204 events/packets/PacketEntityReplication
        e6d83557bf23b9cd shaded/com/github/retrooper/packetevents/protocol/entity/type/EntityTypes
        9d887eae66c39254 utils/data/packetentity/DashableEntity
        7592cde29292cef4 utils/data/packetentity/JumpableEntity
        7cd7ac5e86b16fcc utils/data/packetentity/PacketEntityArmorStand
        98b828620b2fbbdc utils/data/packetentity/PacketEntityCamel
        d6470f4c991c0559 utils/data/packetentity/PacketEntityGuardian
        f4483739754d5797 utils/data/packetentity/PacketEntityHappyGhast
        3738e045af1e199f utils/data/packetentity/PacketEntityHook
        239dde70c5836d45 utils/data/packetentity/PacketEntityHorse
        a9ba4f14c94352b1 utils/data/packetentity/PacketEntityNautilus
        a9714c137954ddef utils/data/packetentity/PacketEntityPainting
        3e1e1ff7ff008196 utils/data/packetentity/PacketEntityRideable
        f962c6a6fe72b51a utils/data/packetentity/PacketEntitySelf
        ea78ab7856ad2cfd utils/data/packetentity/PacketEntityShulker
        0adc7a7c3f9364ea utils/data/packetentity/PacketEntitySizeable
        e8583e682327a9e1 utils/data/packetentity/PacketEntitySkeleton
        b4a4a8cd68a8499e utils/data/packetentity/PacketEntityStrider
        33a67754ee42bfa3 utils/data/packetentity/PacketEntityTrackXRot
        96588117ec001d33 utils/data/packetentity/PacketEntityUnHittable
        effb06914433f332 utils/data/packetentity/TypedPacketEntity
        bb251c185dbc5170 utils/data/packetentity/dragon/DragonPart
        f417a3ac30a59a69 utils/data/packetentity/dragon/PacketEntityEnderDragon
        1dffdb70a7714b9e utils/data/packetentity/dragon/PacketEntityEnderDragonPart
        7c5b003caf81fbcc predictionengine/UncertaintyHandler
        83b7c5842afc9924 utils/latency/CompensatedWorld
        345e0891e00a93be events/packets/PacketPlayerRespawn
        84dee3ce060af267 events/packets/PacketPlayerAttack
        333cb257cd128fcc events/packets/PacketPlayerSteer
        2c7ae3ffc0d8c5cd predictionengine/MovementCheckRunner
        0924c8aa852ac0d5 predictionengine/GhostBlockDetector
        36bddda772570055 utils/anticheat/update/BlockPlace
        9b877a48b4480bae checks/impl/combat/Reach
        8f4d0ba90faad372 utils/data/ShulkerData
        2ef3ca2ea2861bb4 utils/data/VehicleData
        """;

    @Override
    public String plugin() {
        return "GrimAC";
    }

    @Override
    public boolean on() {
        return Loops.BOXES.enabled() || Loops.TASKS.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final int space = line.indexOf(' ');
            out.put("ac/grim/grimac/" + line.substring(space + 1), line.substring(0, space));
        }
        return out;
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        final Map<String, byte[]> out = new HashMap<>();
        if (Loops.BOXES.enabled()) {
            fill(TEMPLATES, classes, out);
            if (Loops.AHEAD.enabled()) {
                fill(List.of(MOVE), classes, out);
            }
            if (Loops.AHEAD.enabled() || Loops.STEPS.enabled()) {
                fill(List.of(ENTITIES), classes, out);
            }
            out.put(TICKER + ".class", askWithThePlayer(classes.get(TICKER + ".class")));
            if (Loops.STEPS.enabled()) {
                goOver(out, classes, ENTITIES, "weft$tick", "weft$carrying");
                goOver(out, classes, TICKER, "handleEntityCollisions", "weft$near");
                goOver(out, classes, REPLICATION, "onPacketReceive", "weft$moving");
                goOver(out, classes, "ac/grim/grimac/predictionengine/UncertaintyHandler", "regularHardCollision", "weft$hard");
                goOver(out, classes, "ac/grim/grimac/utils/latency/CompensatedWorld", "isNearHardEntity", "weft$hard");
            }
        }
        if (DEPTH.enabled()) {
            out.put(SELF + ".class", askLater(classes.get(SELF + ".class")));
        }
        if (Loops.TASKS.enabled()) {
            out.put(LATENCY + ".class", keepTasks(classes.get(LATENCY + ".class")));
        }
        return out;
    }

    private static final Switch DEPTH = Grim.part("depth");
    private static final String SELF = "ac/grim/grimac/utils/data/packetentity/PacketEntitySelf";
    private static final String EVENTS = "ac/grim/grimac/shaded/com/github/retrooper/packetevents/";

    /**
     * How well a player moves through water is asked several times for each of his movements. GrimAC looks through all of his armor for Depth Strider first, and then
     * takes the attribute alone if both client and server are 1.21 or newer. Here it asks for the versions first, with its own instructions.
     */
    private static byte[] askLater(final byte[] original) {
        final ClassNode node = read(original);
        final MethodNode method = method(node, "lambda$initAttributes$3");
        final InsnList code = method.instructions;
        check(method.desc.equals("(Lac/grim/grimac/player/GrimPlayer;D)D"));
        final LabelNode usual = new LabelNode();
        final InsnList first = new InsnList();
        int asked = 0;
        for (final String owner : List.of(EVENTS + "protocol/player/ClientVersion", EVENTS + "manager/server/ServerVersion")) {
            final AbstractInsnNode version = only(code, i -> i instanceof final FieldInsnNode f && f.owner.equals(owner) && f.name.equals("V_1_21"));
            AbstractInsnNode from = before(version);
            while (!(from instanceof VarInsnNode) && !(from instanceof final MethodInsnNode m && m.getOpcode() == Opcodes.INVOKESTATIC)) { // the player, or PacketEvents.getAPI()
                from = before(from);
            }
            for (AbstractInsnNode i = from; ; i = i.getNext()) {
                if (i.getOpcode() < 0) {
                    continue;
                }
                if (i.getOpcode() == Opcodes.IFEQ) {
                    first.add(new JumpInsnNode(Opcodes.IFNE, usual));
                    break;
                }
                check(i instanceof MethodInsnNode || i instanceof FieldInsnNode || i instanceof VarInsnNode);
                first.add(i.clone(Map.of()));
                ++asked;
            }
        }
        check(asked == 4 + 5);
        first.add(new VarInsnNode(Opcodes.DLOAD, 1));
        first.add(new InsnNode(Opcodes.DRETURN));
        first.add(usual);
        first.add(new FrameNode(Opcodes.F_NEW, 2, new Object[] {"ac/grim/grimac/player/GrimPlayer", Opcodes.DOUBLE}, 0, new Object[0]));
        code.insert(first);
        return write(node);
    }

    private static void fill(final List<String> names, final Map<String, byte[]> classes, final Map<String, byte[]> out) throws IOException {
        for (final String name : names) {
            try (final InputStream in = LoopPart.class.getResourceAsStream('/' + CODE + name + ".class")) {
                out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), in.readAllBytes(), CODE, Map.of()));
            }
        }
    }

    @Override
    public String items(final String version) {
        return (Loops.BOXES.enabled() ? Loops.STEPS.enabled() ? "boxes, steps" : "boxes" : "") + (Loops.BOXES.enabled() && Loops.TASKS.enabled() ? ", " : "") + (Loops.TASKS.enabled() ? "tasks" : "")
            + ". Off: -Dweft.grim.loops=false";
    }

    /** {@code playerBox.isCollided(entity.getPossibleCollisionBoxes())}: the entity is told which box it is compared with. */
    private static byte[] askWithThePlayer(final byte[] original) {
        final ClassNode node = read(original);
        final InsnList code = method(node, "handleEntityCollisions").instructions;
        final MethodInsnNode call = (MethodInsnNode) only(code, i -> i instanceof final MethodInsnNode m && m.owner.equals(ENTITY) && m.name.equals("getPossibleCollisionBoxes"));
        // the box goes into a variable, and the next thing is the comparison: player's box, this box
        final AbstractInsnNode store = expect(following(call), Opcodes.ASTORE);
        final AbstractInsnNode player = expect(following(store), Opcodes.ALOAD);
        final AbstractInsnNode entity = expect(following(player), Opcodes.ALOAD);
        final AbstractInsnNode compare = expect(following(entity), Opcodes.INVOKEVIRTUAL);
        final int box = ((VarInsnNode) store).var;
        check(((VarInsnNode) entity).var == box && compare instanceof final MethodInsnNode m && m.owner.equals(BOX) && m.name.equals("isCollided"));
        // and nothing else looks at it
        only(code, i -> i instanceof final VarInsnNode v && v.getOpcode() == Opcodes.ALOAD && v.var == box);
        code.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, ((VarInsnNode) player).var));
        code.set(call, new MethodInsnNode(Opcodes.INVOKEVIRTUAL, ENTITY, "weft$boxNear", "(L" + BOX + ";)L" + BOX + ';', false));
        return write(node);
    }

    /** {@code entities.entityMap.values()}, which a loop goes over, becomes one of the methods that the {@link Crowd} answers. */
    private static void goOver(final Map<String, byte[]> out, final Map<String, byte[]> classes, final String name, final String loop, final String instead) {
        final String path = name + ".class";
        final ClassNode node = read(out.getOrDefault(path, classes.get(path)));
        final MethodNode method = method(node, loop);
        final InsnList code = method.instructions;
        final MethodInsnNode values = (MethodInsnNode) only(code, i -> i instanceof final MethodInsnNode m && m.owner.equals(MAP) && m.name.equals("values"));
        final AbstractInsnNode map = before(values);
        check(map instanceof final FieldInsnNode f && f.owner.equals(ENTITIES) && f.name.equals("entityMap"));
        String argument = "";
        if (instead.equals("weft$near")) {
            // what the boxes are compared with
            final MethodInsnNode box = (MethodInsnNode) only(code, i -> i instanceof final MethodInsnNode m && m.owner.equals(ENTITY) && m.name.equals("weft$boxNear"));
            code.insertBefore(map, new VarInsnNode(Opcodes.ALOAD, ((VarInsnNode) expect(before(box), Opcodes.ALOAD)).var));
            argument = 'L' + BOX + ';';
        } else if (instead.equals("weft$moving")) {
            // what every entity is told
            final MethodInsnNode told = (MethodInsnNode) only(code, i -> i instanceof final MethodInsnNode m && m.owner.equals(ENTITY) && m.name.equals("onMovement"));
            code.insertBefore(map, new VarInsnNode(Opcodes.ILOAD, ((VarInsnNode) expect(before(told), Opcodes.ILOAD)).var));
            argument = "Z";
        }
        code.remove(map);
        code.set(values, new MethodInsnNode(Opcodes.INVOKEVIRTUAL, ENTITIES, instead, '(' + argument + values.desc.substring(1), false));
        ++method.maxStack;
        out.put(path, write(node));
    }

    /** The list of pairs becomes {@link Loops.Tasks}; GrimAC's list stays there and stays empty. */
    private static byte[] keepTasks(final byte[] original) {
        final ClassNode node = read(original);
        node.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, "weft$tasks", 'L' + TASKS + ';', null, null));

        final MethodNode constructor = method(node, "<init>");
        final InsnList create = new InsnList();
        create.add(new VarInsnNode(Opcodes.ALOAD, 0));
        create.add(new TypeInsnNode(Opcodes.NEW, TASKS));
        create.add(new InsnNode(Opcodes.DUP));
        create.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, TASKS, "<init>", "()V", false));
        create.add(new FieldInsnNode(Opcodes.PUTFIELD, node.name, "weft$tasks", 'L' + TASKS + ';'));
        constructor.instructions.insertBefore(only(constructor.instructions, i -> i.getOpcode() == Opcodes.RETURN), create);
        constructor.maxStack = Math.max(constructor.maxStack, 3);

        // transactionMap.add(new IntToObjectPair(number, task))
        final InsnList add = method(node, "addRealTimeTask").instructions;
        final AbstractInsnNode list = list(add);
        final AbstractInsnNode added = expect(only(add, i -> i instanceof final MethodInsnNode m && m.owner.equals("java/util/LinkedList")), Opcodes.INVOKEVIRTUAL);
        final AbstractInsnNode dropped = expect(following(added), Opcodes.POP);
        final InsnList put = new InsnList();
        put.add(tasks(node));
        put.add(new VarInsnNode(Opcodes.ILOAD, 1));
        put.add(new VarInsnNode(Opcodes.ALOAD, 2));
        put.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, TASKS, "add", "(ILjava/lang/Runnable;)V", false));
        replace(add, list, dropped, put);

        // for (iterator = transactionMap.listIterator(); iterator.hasNext(); ) { ... }
        final InsnList run = method(node, "handleNettySyncTransaction").instructions;
        final AbstractInsnNode start = list(run);
        final AbstractInsnNode iterator = expect(following(following(start)), Opcodes.INVOKEVIRTUAL);
        final VarInsnNode variable = (VarInsnNode) expect(following(iterator), Opcodes.ASTORE);
        final JumpInsnNode leave = (JumpInsnNode) expect(following(only(run, i -> i instanceof final MethodInsnNode m && m.owner.equals("java/util/ListIterator") && m.name.equals("hasNext"))), Opcodes.IFEQ);
        final LabelNode after = leave.label;
        final AbstractInsnNode last = expect(before(after), Opcodes.GOTO);
        final InsnList take = new InsnList();
        take.add(tasks(node));
        take.add(new VarInsnNode(Opcodes.ILOAD, 1));
        take.add(new VarInsnNode(Opcodes.ALOAD, 0));
        take.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, "tasksToRun", "Ljava/util/ArrayList;"));
        take.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, TASKS, "take", "(ILjava/util/ArrayList;)V", false));
        if (Loops.BOXES.enabled() && Loops.AHEAD.enabled()) {
            take.add(new VarInsnNode(Opcodes.ALOAD, 0));
            take.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, "tasksToRun", "Ljava/util/ArrayList;"));
            take.add(new MethodInsnNode(Opcodes.INVOKESTATIC, MOVE, "weft$ahead", "(Ljava/util/ArrayList;)V", false));
        }
        // the frames after the loop still know the iterator
        take.add(new InsnNode(Opcodes.ACONST_NULL));
        take.add(new VarInsnNode(Opcodes.ASTORE, variable.var));
        replace(run, start, last, take);
        return write(node);
    }

    private static InsnList tasks(final ClassNode node) {
        final InsnList out = new InsnList();
        out.add(new VarInsnNode(Opcodes.ALOAD, 0));
        out.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, "weft$tasks", 'L' + TASKS + ';'));
        return out;
    }

    /** The "this" of {@code this.transactionMap}, which is used once. */
    private static AbstractInsnNode list(final InsnList code) {
        final AbstractInsnNode field = only(code, i -> i instanceof final FieldInsnNode f && f.name.equals("transactionMap"));
        return expect(before(field), Opcodes.ALOAD);
    }

    private static void replace(final InsnList code, final AbstractInsnNode from, final AbstractInsnNode to, final InsnList with) {
        code.insertBefore(from, with);
        for (AbstractInsnNode next, i = from; ; i = next) {
            next = i.getNext();
            if (!(i instanceof LabelNode)) { // tables of exceptions may name them
                code.remove(i);
            }
            if (i == to) {
                return;
            }
        }
    }

    private static ClassNode read(final byte[] original) {
        final ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, ClassReader.EXPAND_FRAMES);
        return node;
    }

    private static byte[] write(final ClassNode node) {
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static MethodNode method(final ClassNode node, final String name) {
        MethodNode found = null;
        for (final MethodNode method : node.methods) {
            if (method.name.equals(name)) {
                check(found == null);
                found = method;
            }
        }
        check(found != null);
        return found;
    }

    private static AbstractInsnNode only(final InsnList code, final java.util.function.Predicate<AbstractInsnNode> what) {
        AbstractInsnNode found = null;
        for (final AbstractInsnNode instruction : code) {
            if (what.test(instruction)) {
                check(found == null);
                found = instruction;
            }
        }
        check(found != null);
        return found;
    }

    private static AbstractInsnNode expect(final AbstractInsnNode instruction, final int opcode) {
        check(instruction != null && instruction.getOpcode() == opcode);
        return instruction;
    }

    private static AbstractInsnNode following(final AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next instanceof LabelNode || next instanceof LineNumberNode || next instanceof FrameNode) {
            next = next.getNext();
        }
        return next;
    }

    private static AbstractInsnNode before(final AbstractInsnNode instruction) {
        AbstractInsnNode previous = instruction.getPrevious();
        while (previous instanceof LabelNode || previous instanceof LineNumberNode || previous instanceof FrameNode) {
            previous = previous.getPrevious();
        }
        return previous;
    }

    private static void check(final boolean expected) {
        if (!expected) {
            throw new IllegalStateException("not the code that is known");
        }
    }
}

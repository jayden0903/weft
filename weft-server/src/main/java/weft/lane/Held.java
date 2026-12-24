package weft.lane;

import java.util.Set;
import weft.Switch;

/**
 * What listeners may do beside the turns of a {@link weft.team.Team} although it is not an entity of their own turn. While they run, the others go on ({@code weft.lane.box}). As soon as they ask for
 * more than their turn may touch, everybody rests. Two things come up in every fight and need less than that:
 *
 * <ul>
 * <li><b>A look at a block</b>, for example at what an arrow has hit. Every turn needs the write right before it changes a block, and it keeps that right until it is over. So the turn of the
 * listeners takes the right first, and no block changes until they are done.</li>
 * <li><b>Something new in the world</b>, like the number that a script shows above whoever is hurt. Nobody else knows an entity that has never been in a world, so it belongs to the turn that makes
 * it. It comes into the lists in the same way as the arrow of a skeleton or the drops of a cow in any other turn: with the write right, and held until the turn is over.</li>
 * </ul>
 *
 * <p>The gates of the API do not say what they are for, only where. So for these two it is looked up who asks, by the name of the method in CraftBukkit. Everything that is not in these lists is
 * unknown, and then everybody rests.</p>
 */
public final class Held {

    public static final Switch SWITCH = Switch.of("lane.box.places", true);

    /** They read blocks or light of one place, and write nothing. */
    static final Set<String> LOOKS = names("org.bukkit.craftbukkit.block.CraftBlock", "getNMS", "getNMSFluid", "getData", "getType", "getLightLevel", "getLightFromSky", "getLightFromBlocks",
        "getTemperature", "isPassable", "getBoundingBox", "getCollisionShape", "weft.skript.compile.Note", "near");
    /** They make an entity or bring one into the world that has not been in it. The last one is asked whenever the server thread moves an entity into another chunk, after the gate for that entity. */
    static final Set<String> MAKES = names("org.bukkit.craftbukkit.CraftWorld", "dropItem", "dropItemNaturally", "addEntityToWorld", "addEntityWithPassengers",
        "org.bukkit.craftbukkit.CraftRegionAccessor", "addEntity", "weft.area.Gate", "comesTo");

    private static final StackWalker WALKER = StackWalker.getInstance();

    private Held() {
    }

    /** Name of a class, its methods, the next class and so on. */
    private static Set<String> names(final String... names) {
        final Set<String> all = new java.util.HashSet<>();
        String owner = null;
        for (final String name : names) {
            if (name.indexOf('.') >= 0) {
                owner = name;
            } else {
                all.add(owner + '.' + name);
            }
        }
        return Set.copyOf(all);
    }

    /** Whether the method of CraftBukkit in which the gate stands only looks at a block. */
    static boolean isLook() {
        return LOOKS.contains(who());
    }

    static boolean isNew() {
        return MAKES.contains(who());
    }

    private static String who() {
        return WALKER.walk(frames -> frames.filter(frame -> !frame.getClassName().startsWith("weft.lane.")).findFirst().map(frame -> frame.getClassName() + '.' + frame.getMethodName()).orElse(""));
    }
}

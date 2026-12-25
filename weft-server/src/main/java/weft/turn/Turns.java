package weft.turn;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import weft.Switch;
import weft.area.Areas;
import weft.area.Here;
import weft.lane.Lane;
import weft.lane.PluginTurns;

/**
 * The entity loop, and random numbers for each turn. With {@code -Dweft.entityRandom=true} every turn has numbers of its own, so they do not depend on what
 * ticked before, or on which thread. They are as random as before, but others than on Paper. Without it all draw from the level's
 * generator in the order of the list, as on Paper.
 */
public final class Turns {

    public static final Switch ENTITY_RANDOM = Switch.of("entityRandom", false);
    /** Whether a turn can have numbers of its own at all. */
    static final boolean ANY = ENTITY_RANDOM.enabled() || Areas.ENABLED;
    /** Whether turns have them in this tick. Written by the main thread while no area runs. */
    private static boolean own;

    private Turns() {
    }

    /** Before the levels tick: whether turns have random numbers of their own until the next call. Main thread. */
    public static void useOwnRandom(final boolean own) {
        if (ANY) {
            Turns.own = own;
        }
    }

    public static boolean haveOwnRandom() {
        return ANY && own;
    }

    /**
     * {@code list.forEach(turn)}, for whoever runs the area of the list, or for a level without areas.
     *
     * @param turn Paper's code for one entity
     */
    public static void forEach(final ServerLevel level, final EntityTickList list, final Consumer<Entity> turn) {
        final Here here = Here.now();
        final boolean ownRandom = haveOwnRandom();
        if (here.area == null && !ownRandom) {
            list.forEach(turn);
            return;
        }
        final long seed = !ownRandom ? 0L : here.area != null && here.area.ownsLists() ? here.area.entitySeed() : level.random.nextLong();
        final boolean ownList = here.area != null && here.area.ownsLists();
        final int tick = net.minecraft.server.MinecraftServer.currentTick;
        final boolean recorded = weft.team.Record.ON && here.area != null && weft.team.Record.beginSerial();
        final Supplier<Consumer<Entity>> turns = () -> turns(turn, ownRandom, seed, ownList, tick, recorded);
        list.weft$forEach(turns.get(), here.area == null || !here.ofAreaThread ? null : turns);
        if (recorded) {
            weft.team.Record.endSerial();
        }
    }

    /** What the calling thread does for each entity of the list. */
    private static Consumer<Entity> turns(final Consumer<Entity> turn, final boolean ownRandom, final long seed, final boolean ownList, final int tick, final boolean recorded) {
        final Here here = Here.now();
        return entity -> {
            if (here.area != null) {
                Lane.between(here);
            }
            if (ownList) {
                if (entity.weft$lastTurn == tick) {
                    return; // it has come from another area, see AreaRun.arrived
                }
                entity.weft$lastTurn = tick;
            }
            final Turn current = here.turn;
            final long start = weft.Picture.start();
            final long record = recorded ? weft.team.Record.serialTurn() : 0L;
            if (ownRandom) {
                current.begin(entity, seed);
            } else {
                current.begin(entity);
            }
            try {
                PluginTurns.run(here, entity, turn);
            } finally {
                current.end();
            }
            if (start != 0L) {
                weft.Picture.end(weft.Picture.Piece.TURN, weft.Picture.turn(0, entity), start);
            }
            if (record != 0L) {
                weft.team.Record.endSerialTurn(entity, record);
            }
        };
    }

    /** The numbers of the turn, or the given ones if it has none of its own. */
    public static RandomSource random(final RandomSource shared) {
        final ThreadUnsafeRandom own = haveOwnRandom() ? Turn.currentRandom() : null;
        return own == null ? shared : own;
    }

    /** The seed of a sound. Only players notice it, but every run has to send the same. */
    public static long soundSeed(final RandomSource shared) {
        return random(shared).nextLong();
    }

    /** {@code Math.random()} */
    public static double random() {
        final ThreadUnsafeRandom own = haveOwnRandom() ? Turn.currentRandom() : null;
        return own == null ? Math.random() : own.nextDouble();
    }

    /** {@code Collections.shuffle(list)} */
    public static void shuffle(final List<?> list) {
        final ThreadUnsafeRandom own = haveOwnRandom() ? Turn.currentRandom() : null;
        if (own == null) {
            Collections.shuffle(list);
        } else {
            Collections.shuffle(list, new Random(own.nextLong()));
        }
    }
}

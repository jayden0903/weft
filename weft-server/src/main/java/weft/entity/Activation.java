package weft.entity;

import io.papermc.paper.entity.activation.ActivationType;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.boss.EnderDragonPart;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.spigotmc.SpigotWorldConfig;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Which entities are in the activation range of a player. Paper finds them before the entity loop: it walks through all chunks around
 * each player and visits all entities there. Here only the boxes of the players are kept at that moment. Each entity asks for
 * itself when its turn comes and its memory is needed anyway, or right before its box changes in the turn of somebody else.
 * So the answer is the one Paper has found. Usually the first look is enough, at the player in whose range the entity was last. An
 * entity out of range keeps how much is missing. As long as the players and its own box have not changed by that much in sum,
 * nobody can have come close enough.
 *
 * <p>Entities without a turn do not ask. Paper would remember when they were last in range, which only matters for one that gets
 * out of range before its next turn.</p>
 */
public final class Activation {

    public static final Switch SWITCH = Switch.of("lazyactivation", true);

    private static final int ALWAYS = ActivationType.values().length; // entities that are active anyway, Paper notes all in the widest range
    private static final int TYPES = ALWAYS + 1;
    private static final int BOX = 4;
    private static final int CHUNKS = 4;

    /** Closer than that nobody waits for the players to come, see {@link DistanceClock#SLACK}. */
    private static final double LEAST_GAP = 0.5;

    /** The tick whose answers can still be asked for, or -1. */
    private int tick = -1;
    private int players;
    private boolean markers;
    @Nullable
    private DistanceClock clock; // of the players, null if somebody could move without telling it
    // what the clock says about the boxes: it can be reset by a teleport while they are in use
    private double start;
    private double now; // verify only
    private double resets; // what the clock does not count: other ranges, wider players
    private int settings; // a hash of these
    private int length; // players for whom there is room
    private double[] boxes = {}; // minX, minZ, maxX, maxZ per player
    private final double[] ranges = new double[TYPES]; // around these boxes, for each type
    private double[] heights = {}; // minY, maxY per player
    private int[] chunks = {}; // minX, minZ, maxX, maxZ per player, where Paper looks for entities

    // verify only
    private final Map<Entity, Long> expected = new IdentityHashMap<>();

    /** False if Paper has to look for the entities itself. */
    public boolean start(final ServerLevel level, final int maxRange) {
        this.tick = -1;
        if (!SWITCH.on() || !level.tickRateManager().runsNormally()) { // frozen entities have no turn
            return false;
        }
        final List<? extends Player> players = level.players();
        final SpigotWorldConfig config = level.spigotConfig;
        if (this.length < players.size()) {
            this.length = players.size() + 8;
            this.boxes = new double[BOX * this.length];
            this.heights = new double[2 * this.length];
            this.chunks = new int[CHUNKS * this.length];
        }
        final int height = level.getHeight();
        this.markers = level.paperConfig().entities.markers.tick;
        this.players = 0;
        int settings = maxRange;
        for (final Player player : players) {
            if (config.ignoreSpectatorActivation && player.isSpectator()) {
                continue;
            }
            final AABB box = player.getBoundingBox();
            final int index = this.players++;
            settings = (settings * 31 + player.getId()) * 31 + Float.floatToIntBits((float)(box.maxX - box.minX));
            this.boxes[BOX * index] = box.minX;
            this.boxes[BOX * index + 1] = box.minZ;
            this.boxes[BOX * index + 2] = box.maxX;
            this.boxes[BOX * index + 3] = box.maxZ;
            this.heights[2 * index] = box.minY - height;
            this.heights[2 * index + 1] = box.maxY + height;
            if (Mth.floor(box.minY - height - 2.0) >> 4 > level.getMinSectionY() || Mth.floor(box.maxY + height + 2.0) >> 4 < level.getMaxSectionY()) {
                return false; // Paper does not look at all entities of a chunk
            }
            this.chunks[CHUNKS * index] = Mth.floor(box.minX - maxRange) - 2 >> 4;
            this.chunks[CHUNKS * index + 1] = Mth.floor(box.minZ - maxRange) - 2 >> 4;
            this.chunks[CHUNKS * index + 2] = Mth.floor(box.maxX + maxRange) + 2 >> 4;
            this.chunks[CHUNKS * index + 3] = Mth.floor(box.maxZ + maxRange) + 2 >> 4;
        }
        for (int type = 0; type < TYPES; ++type) {
            final int range = type == ALWAYS ? maxRange : Math.min(maxRange, switch (ActivationType.values()[type]) {
                case WATER -> config.waterActivationRange;
                case FLYING_MONSTER -> config.flyingMonsterActivationRange;
                case VILLAGER -> config.villagerActivationRange;
                case MONSTER -> config.monsterActivationRange;
                case ANIMAL -> config.animalActivationRange;
                case RAIDER -> config.raiderActivationRange;
                case MISC -> config.miscActivationRange;
            });
            settings = settings * 31 + range;
            this.ranges[type] = range;
        }
        for (final Player player : players) {
            player.activatedTick = MinecraftServer.currentTick;
        }
        final PlayerIndex.Slots slots = level.weft$playerSlots(null);
        this.clock = slots == null ? null : slots.clock();
        this.start = slots == null ? Double.NaN : slots.clock().start();
        this.now = slots == null ? Double.NaN : slots.clock().now();
        if (settings != this.settings) {
            this.settings = settings;
            this.resets += DistanceClock.RESET;
        }
        this.tick = MinecraftServer.currentTick;
        return true;
    }

    /** The entity is new in this level. Paper's look at the entities of this tick has not seen it if that was before. */
    public void added(final Entity entity) {
        entity.weft$activationTick = this.tick == MinecraftServer.currentTick ? this.tick : -1;
        entity.weft$farUntil = 0.0; // the clock of another level says nothing here
    }

    /** Before the first look at {@code entity.activatedTick} in its turn, and before its box changes. */
    public void decide(final Entity entity) {
        if (entity.weft$activationTick == this.tick || this.tick != MinecraftServer.currentTick) {
            return;
        }
        entity.weft$activationTick = this.tick;
        final boolean near = this.isNear(entity);
        if (Weft.VERIFY && !(entity instanceof Player) && !(entity instanceof EnderDragonPart)) { // the level does not list the parts
            final Long paper = this.expected.get(entity);
            Verify.check("lazyactivation", paper != null && Math.max(entity.activatedTick, near ? this.tick : Integer.MIN_VALUE) == Math.max(paper, entity.activatedTick),
                () -> entity + " in range: " + near + ", activated at " + entity.activatedTick + ", Paper: " + paper);
        }
        if (near && this.tick > entity.activatedTick) {
            entity.activatedTick = this.tick;
        }
    }

    private boolean isNear(final Entity entity) {
        if (entity instanceof Marker && !this.markers) {
            return false;
        }
        if (this.clock != null) {
            if (Weft.VERIFY) {
                this.verifyDistance(entity);
            }
            if (this.clock.now() + this.resets < entity.weft$farUntil) {
                return false;
            }
        }
        final AABB box = entity.getBoundingBox();
        final int last = entity.weft$activator;
        if (last < this.players && this.isNear(entity, box, last)) {
            return true;
        }
        double gap = DistanceClock.RESET;
        final double range = this.range(entity);
        if (range >= 0.0) {
            // Everybody in one pass over an array, whether near or not. After a join or a leave all entities of the level come here in one tick, with 100 players that was 5 to 20 ms
            final double[] boxes = this.boxes;
            final double minX = box.minX, minZ = box.minZ, maxX = box.maxX, maxZ = box.maxZ;
            for (int player = 0, i = 0; player < this.players; ++player, i += BOX) {
                // as in gap(): negative if the entity is within the range in both directions, which is the first part of isNear()
                final double away = Math.max(Math.max(boxes[i] - range - maxX, minX - (boxes[i + 2] + range)), Math.max(boxes[i + 1] - range - maxZ, minZ - (boxes[i + 3] + range)));
                if (away < 0.0 && this.isNear(entity, box, player)) {
                    entity.weft$activator = player;
                    return true;
                }
                gap = Math.min(gap, away);
            }
        } else {
            for (int player = 0; player < this.players; ++player) {
                if (this.isNear(entity, box, player)) {
                    entity.weft$activator = player;
                    return true;
                }
                gap = Math.min(gap, this.gap(entity, box, player));
            }
        }
        if (gap > LEAST_GAP) {
            entity.weft$farUntil = this.start + this.resets + gap - DistanceClock.SLACK; // NaN without a clock
        }
        return false;
    }

    /** No player was closer at the start of the loop than the entity remembers. */
    private void verifyDistance(final Entity entity) {
        double gap = DistanceClock.RESET;
        for (int player = 0; player < this.players; ++player) {
            gap = Math.min(gap, this.gap(entity, entity.getBoundingBox(), player));
        }
        final double closest = gap;
        final double left = entity.weft$farUntil - this.now - this.resets; // nothing is claimed if there is nothing left
        Verify.check("lazyactivation.far", left <= 0.0 || !(closest < left), () -> entity + " is " + closest + " out of range, not " + left);
    }

    /** How far around the box of a player it counts for this kind of entity. */
    private double range(final Entity entity) {
        return this.ranges[entity.defaultActivationState ? ALWAYS : entity.activationType.ordinal()];
    }

    private boolean isNear(final Entity entity, final AABB box, final int player) {
        final int chunkX = Mth.floor((box.minX + box.maxX) * 0.5) >> 4;
        final int chunkZ = Mth.floor((box.minZ + box.maxZ) * 0.5) >> 4;
        final double range = this.range(entity);
        return box.minX < this.end(player, 0, range) && box.maxX > this.begin(player, 0, range) && box.minZ < this.end(player, 1, range) && box.maxZ > this.begin(player, 1, range)
            && box.minY < this.heights[2 * player + 1] && box.maxY > this.heights[2 * player]
            // a big box can reach farther than the chunks where Paper looks for its entity
            && chunkX >= this.chunks[CHUNKS * player] && chunkX <= this.chunks[CHUNKS * player + 2]
            && chunkZ >= this.chunks[CHUNKS * player + 1] && chunkZ <= this.chunks[CHUNKS * player + 3];
    }

    /** Where the range of a player begins, in x or z (0 or 1). A negative range turns the box around, as in {@link AABB#inflate}. */
    private double begin(final int player, final int axis, final double range) {
        final int i = BOX * player + axis;
        return range >= 0.0 ? this.boxes[i] - range : Math.min(this.boxes[i] - range, this.boxes[i + 2] + range);
    }

    private double end(final int player, final int axis, final double range) {
        final int i = BOX * player + axis;
        return range >= 0.0 ? this.boxes[i + 2] + range : Math.max(this.boxes[i] - range, this.boxes[i + 2] + range);
    }

    /** How far the box is away from the range of the player in x or z. Not positive if it is not outside in any of them. */
    private double gap(final Entity entity, final AABB box, final int player) {
        final double range = this.range(entity);
        return Math.max(Math.max(this.begin(player, 0, range) - box.maxX, box.minX - this.end(player, 0, range)), Math.max(this.begin(player, 1, range) - box.maxZ, box.minZ - this.end(player, 1, range)));
    }

    /** What Paper's search does to the entities, which are left as they are. */
    public void expect(final ServerLevel level, final Runnable search) {
        this.expected.clear();
        final Entity[] entities = level.moonrise$getEntityLookup().getAllCopy();
        final long[] before = new long[entities.length];
        for (int i = 0; i < entities.length; ++i) {
            before[i] = entities[i].activatedTick;
        }
        search.run();
        for (int i = 0; i < entities.length; ++i) {
            this.expected.put(entities[i], entities[i].activatedTick);
            entities[i].activatedTick = before[i];
        }
    }
}

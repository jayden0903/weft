package weft.spawn;

import ca.spottedleaf.moonrise.common.list.EntityList;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.PotentialCalculator;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.event.entity.CreatureSpawnEvent;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The mob counts of {@link NaturalSpawner#createState} for a level with counts per player, kept up to date instead of counted in every
 * tick. A mob is entered in the chunk it stands in, and each player holds the sum of the chunks around him. Both change only
 * when a mob appears, leaves, walks into another chunk, or starts or stops to count, and when a player's area moves.
 *
 * <p>Whether a mob counts depends on fields that only the server's own methods write; those methods call {@link #changed}. A
 * plugin that writes them by reflection is noticed by a slow round over all mobs. Entities of plugin classes are asked in
 * every tick, as Paper does. Any tick thread: the mobs of all areas are counted here, for players of any area, so a change takes the
 * lock of the level's tables, as {@link NearbyPlayers} does when it moves a player's area.</p>
 */
public final class MobLedger {

    public static final Switch SWITCH = Switch.of("mobledger", true);

    private static final MobCategory[] CATEGORIES = MobCategory.values();
    private static final int CHECKS_PER_TICK = 16;

    // Mob.weft$ledger: what the ledger knows about the mob
    private static final byte UNKNOWN = 0; // it is not visible in a level, or never counts
    private static final byte VISIBLE = 1;
    private static final byte COUNTED = 2;

    private final ServerLevel level;
    /** Mobs per category for each chunk that has some. The number for MISC, which never counts, is the sum of the others. */
    private final Long2ReferenceOpenHashMap<int[]> chunks = new Long2ReferenceOpenHashMap<>();
    private final int[] inLevel = new int[CATEGORIES.length];
    private final ReferenceList<Entity> foreign = new ReferenceList<>(new Entity[0]);
    /** Counted mobs that may have a spawn cost where they are. Only two biomes of the nether have such costs. */
    private final ReferenceList<Entity> charged = new ReferenceList<>(new Entity[0]);
    private SpawnTables tables; // null before the first tick
    private SpawnReach reach;
    private boolean countAll;
    private boolean chargesChanged;
    /** Of this tick: the areas count for their players. Server thread at the front. */
    private boolean countsInAreas;
    private int tablesVersion;
    private int nextCheck;
    /** Another number whenever {@code ServerPlayer.weft$mobsAround} of somebody has changed. With the lock. */
    private int changes;

    public MobLedger(final ServerLevel level) {
        this.level = level;
    }

    private Object lock() {
        return this.level.moonrise$getEntityLookup();
    }

    /** The entity got into the list of visible entities. */
    public void added(final Entity entity) {
        final boolean foreign = isForeign(entity);
        if (foreign || entity instanceof Mob && entity.getType().getCategory() != MobCategory.MISC && this.counts(entity)) {
            weft.area.Gate.outside(weft.area.Cause.LEDGER); // before the lock: whoever waits here must not hold it
        }
        synchronized (this.lock()) {
            if (foreign) {
                this.foreign.add(entity);
            } else if (entity instanceof Mob mob && entity.getType().getCategory() != MobCategory.MISC) {
                mob.weft$ledger = VISIBLE;
                if (this.counts(mob)) {
                    this.enter(mob);
                }
            }
        }
    }

    /** The entity is no longer in the list of visible entities. */
    public void removed(final Entity entity) {
        synchronized (this.lock()) {
            if (isForeign(entity)) {
                this.foreign.remove(entity);
            } else if (entity instanceof Mob mob && mob.weft$ledger != UNKNOWN) {
                if (mob.weft$ledger == COUNTED) {
                    this.leave(mob);
                }
                mob.weft$ledger = UNKNOWN;
            }
        }
    }

    /** Nothing reports when such an entity starts or stops to count. */
    private static boolean isForeign(final Entity entity) {
        return !entity.weft$classInfo.serverClass() || !(entity instanceof Mob) && entity.getType().getCategory() != MobCategory.MISC;
    }

    /** The entity is in another section now. */
    public void moved(final Entity entity) {
        if (entity instanceof Mob mob && mob.weft$ledger == COUNTED) {
            final BlockPos pos = mob.blockPosition();
            if (pos.getX() >> 4 != mob.weft$ledgerX || pos.getZ() >> 4 != mob.weft$ledgerZ) {
                synchronized (this.lock()) {
                    this.leave(mob);
                    this.enter(mob);
                }
            }
        }
    }

    /** Call this after writing anything that decides whether a mob counts, see {@link #counts}. Any mob, also one that is in no level yet. */
    public static void changed(final Mob mob) {
        if (mob.weft$ledger != UNKNOWN && mob.level() instanceof ServerLevel level) {
            if (level.weft$mobLedger.counts(mob) != (mob.weft$ledger == COUNTED)) {
                weft.area.Gate.outside(weft.area.Cause.LEDGER); // here, because the others have the lock already
            }
            level.weft$mobLedger.update(mob);
        }
    }

    private void update(final Mob mob) {
        if (this.counts(mob) == (mob.weft$ledger == COUNTED)) {
            return;
        }
        synchronized (this.lock()) {
            if (mob.weft$ledger == COUNTED) {
                this.leave(mob);
            } else {
                this.enter(mob);
            }
        }
    }

    /** The conditions of NaturalSpawner.createState, except the category. */
    private boolean counts(final Entity entity) {
        return !(entity instanceof Mob mob && (mob.isPersistenceRequired() || mob.requiresCustomPersistence()))
            && (this.countAll || entity.spawnReason == CreatureSpawnEvent.SpawnReason.NATURAL || entity.spawnReason == CreatureSpawnEvent.SpawnReason.CHUNK_GEN);
    }

    private void enter(final Mob mob) {
        final BlockPos pos = mob.blockPosition();
        mob.weft$ledger = COUNTED;
        mob.weft$ledgerX = pos.getX() >> 4;
        mob.weft$ledgerZ = pos.getZ() >> 4;
        this.count(mob, 1);
        if (this.mayBeCharged(mob)) {
            this.charged.add(mob);
        }
    }

    private void leave(final Mob mob) {
        mob.weft$ledger = VISIBLE;
        this.count(mob, -1);
        if (this.charged.size() != 0) {
            this.charged.remove(mob);
        }
    }

    private void count(final Mob mob, final int by) {
        final int category = mob.getType().getCategory().ordinal();
        final long key = CoordinateUtils.getChunkKey(mob.weft$ledgerX, mob.weft$ledgerZ);
        int[] counts = this.chunks.get(key);
        if (counts == null) {
            this.chunks.put(key, counts = new int[CATEGORIES.length]);
        }
        counts[category] += by;
        counts[MobCategory.MISC.ordinal()] += by;
        if (counts[MobCategory.MISC.ordinal()] == 0) {
            this.chunks.remove(key);
        }
        this.inLevel[category] += by;

        final ReferenceList<ServerPlayer> players = this.level.moonrise$getNearbyPlayers().getPlayersByChunk(mob.weft$ledgerX, mob.weft$ledgerZ, NearbyPlayers.NearbyMapType.TICK_VIEW_DISTANCE);
        if (players != null) {
            ++this.changes;
            final ServerPlayer[] raw = players.getRawDataUnchecked();
            for (int i = 0, size = players.size(); i < size; ++i) {
                raw[i].weft$mobsAround[category] += by;
            }
        }
    }

    /** The chunk got into the area in which the player counts mobs (by = 1) or is no longer in it (by = -1). */
    public void playerArea(final ServerPlayer player, final int chunkX, final int chunkZ, final int by) {
        synchronized (this.lock()) {
            final int[] counts = this.chunks.get(CoordinateUtils.getChunkKey(chunkX, chunkZ));
            if (counts != null) {
                ++this.changes;
                for (int category = 0; category < MobCategory.MISC.ordinal(); ++category) {
                    player.weft$mobsAround[category] += by * counts[category];
                }
            }
        }
    }

    /** What Paper does with the counts of a player before it counts. */
    private static void forget(final ServerPlayer player) {
        for (int i = 0; i < ServerPlayer.MOBCATEGORY_TOTAL_ENUMS; ++i) {
            player.mobCounts[i] = 0;
            player.mobBackoffCounts[i] = Math.max(player.mobBackoffCounts[i] - 1, 0);
        }
    }

    private static void take(final ServerPlayer player) {
        for (int category = 0; category < MobCategory.MISC.ordinal(); ++category) {
            player.mobCounts[category] += player.weft$mobsAround[category];
        }
    }

    /**
     * What {@link #createState} has left for the players of an area, by whoever runs it. The mobs that count for a player are in his own area, but for land between two areas that is just being loaded.
     */
    public void countInArea(final weft.area.Area area) {
        if (!this.countsInAreas || !SWITCH.on()) {
            return;
        }
        final java.util.List<ServerPlayer> players = area.players();
        for (int i = 0; i < players.size(); ++i) {
            forget(players.get(i));
            take(players.get(i));
        }
        this.checkInArea(area);
    }

    /** The same for one player, once in a tick. By any thread, while nobody writes the ledger. */
    public void countInArea(final ServerPlayer player) {
        if (this.countsInAreas && SWITCH.on()) {
            forget(player);
            take(player);
        }
    }

    /** If the ledger has changed since then. */
    public void countAgain(final ServerPlayer player) {
        if (this.countsInAreas && SWITCH.on()) {
            Arrays.fill(player.mobCounts, 0);
            take(player);
        }
    }

    /** If this is the same number as before, all players still have the counts from then. For a time in which only one thread ticks. */
    public int changes() {
        return this.changes;
    }

    /** One look per tick for changes that nobody has reported. Whoever runs the area. */
    public void checkInArea(final weft.area.Area area) {
        if (!this.countsInAreas || !SWITCH.on()) {
            return;
        }
        final ReferenceList<Entity> tracked = area.tracked();
        if (tracked.size() != 0) {
            area.nextLedgerCheck = area.nextLedgerCheck + 1 < tracked.size() ? area.nextLedgerCheck + 1 : 0;
            this.check(tracked.getUnchecked(area.nextLedgerCheck), false);
        }
    }

    /**
     * NaturalSpawner.createState with counts per player.
     *
     * @param inAreas whether {@link #countInArea} is called afterwards for each area, so that the server thread does not have to go to all players. Else their counts must be 0 before
     */
    NaturalSpawner.SpawnState createState(final int spawnableChunks, final SpawnTables tables, final SpawnReach reach, final boolean inAreas) {
        synchronized (this.lock()) {
            this.tables = tables;
            this.reach = reach;
            final EntityList visible = this.level.moonrise$getEntityLookup().weft$accessibleEntities();
            this.countsInAreas = inAreas && this.foreign.size() == 0 && !Weft.VERIFY;
            this.check(visible);
            if (!this.countsInAreas) {
                if (inAreas) {
                    for (final ServerPlayer player : this.level.players()) {
                        forget(player);
                    }
                }
                for (final ServerPlayer player : this.level.moonrise$getNearbyPlayers().weft$players()) {
                    take(player);
                }
            }
            final int[] counts = this.inLevel.clone();
            final PotentialCalculator potential = new PotentialCalculator();
            if (this.charged.size() + this.foreign.size() != 0) {
                this.askEach(visible, potential, counts);
            }
            final Object2IntOpenHashMap<MobCategory> map = new Object2IntOpenHashMap<>();
            for (final MobCategory category : CATEGORIES) {
                if (counts[category.ordinal()] != 0) {
                    map.put(category, counts[category.ordinal()]);
                }
            }
            return new NaturalSpawner.SpawnState(spawnableChunks, map, potential, null);
        }
    }

    /** Looks for changes that nobody reported. */
    private void check(final EntityList visible) {
        final Entity[] raw = visible.getRawData();
        final int size = visible.size();
        final boolean countAll = this.level.paperConfig().entities.spawning.countAllMobsForSpawning;
        final boolean checkAll = countAll != this.countAll; // the configuration was loaded again
        this.countAll = countAll;
        for (int left = checkAll ? size : this.countsInAreas ? 0 : Math.min(CHECKS_PER_TICK, size); left > 0; --left) {
            this.nextCheck = this.nextCheck + 1 < size ? this.nextCheck + 1 : 0;
            this.check(raw[this.nextCheck], checkAll);
        }
        if (this.chargesChanged || this.tablesVersion != this.tables.version()) {
            this.chargesChanged = false;
            this.tablesVersion = this.tables.version();
            this.charged.clear();
            for (int i = 0; i < size; ++i) {
                if (raw[i] instanceof Mob mob && mob.weft$ledger == COUNTED && this.mayBeCharged(mob)) {
                    this.charged.add(mob);
                }
            }
        }
    }

    private void check(final Entity entity, final boolean mayDiffer) {
        if (entity instanceof final Mob mob && mob.weft$ledger != UNKNOWN) {
            final byte known = mob.weft$ledger;
            this.update(mob);
            if (Weft.VERIFY) {
                Verify.check("mobledger.mob", known == mob.weft$ledger || mayDiffer, () -> "missed a change of " + mob);
            }
        }
    }

    /** The biomes of a loaded chunk changed. */
    void biomesChanged() {
        this.chargesChanged = true;
    }

    private boolean mayBeCharged(final Mob mob) {
        if (this.tables == null || !this.tables.mayHaveSpawnCost(mob.getType())) {
            return false;
        }
        final LevelChunk chunk = this.level.weft$chunk(mob.weft$ledgerX, mob.weft$ledgerZ);
        return chunk == null || !SpawnReach.SWITCH.enabled() || (this.reach.here(chunk) & SpawnTables.COSTS) != 0;
    }

    /** The charged entities, then the foreign ones. */
    private Entity asked(final int index) {
        return index < this.charged.size() ? this.charged.getUnchecked(index) : this.foreign.getUnchecked(index - this.charged.size());
    }

    /** What Paper does for every entity, in the order of its list, because the sum of the charges depends on the order. */
    private void askEach(final EntityList visible, final PotentialCalculator potential, final int[] counts) {
        final long[] order = new long[this.charged.size() + this.foreign.size()];
        for (int i = 0; i < order.length; ++i) {
            order[i] = (long)visible.weft$indexOf(this.asked(i)) << 32 | i; // a plugin can change the id of an entity, then there is no index
        }
        Arrays.sort(order);
        for (final long next : order) {
            final Entity entity = this.asked((int)next);
            final boolean foreign = (int)next >= this.charged.size();
            if (foreign && (entity.getType().getCategory() == MobCategory.MISC || !this.counts(entity))) { // the others are in the ledger
                continue;
            }
            final BlockPos pos = entity.blockPosition();
            final LevelChunk chunk = this.level.weft$chunk(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) {
                continue;
            }
            final MobSpawnSettings.MobSpawnCost cost = NaturalSpawner.getRoughBiome(pos, chunk).getMobSettings().getMobSpawnCost(entity.getType());
            if (cost != null) {
                potential.addCharge(pos, cost.charge());
            }
            if (foreign) {
                ++counts[entity.getType().getCategory().ordinal()];
                this.level.getChunkSource().chunkMap.updatePlayerMobTypeMap(entity);
            }
        }
    }
}

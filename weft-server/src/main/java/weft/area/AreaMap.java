package weft.area;

import ca.spottedleaf.concurrentutil.map.SWMRLong2ObjectHashTable;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.entity.ChunkSystemEntity;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.server.ServerEntityLookup;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.ticks.LevelTicks;
import weft.Verify;
import weft.Weft;
import weft.lane.Lane;
import weft.state.AreaState;
import weft.world.SleepingBlockEntities;
import weft.world.TickTable;

/**
 * Which land of a level belongs to which {@link Area}. Every level has one, in {@code ServerLevel.weft$areas}. Changed only by the main thread: land is added while a chunk
 * becomes FULL, areas join and part only at the front of a tick. Any thread may ask.
 *
 * <p><b>Cells.</b> The land is divided into cells of 4 x 4 chunks. A cell exists while one of its chunks is FULL. Cells that touch, also at a corner, are one area. So between
 * two areas there are always 64 blocks of land that is not loaded, and nothing that a turn reaches around itself, a block update, a push, a search, an explosion, is in another
 * area.</p>
 *
 * <p><b>Players</b> reach farther than that: chunks tick, and mobs appear and vanish, up to 8 chunks away from them and more. When all land of a player is there, no other area is that close, but
 * while it is still loading one can be. So areas around one player are one area, although their land does not touch yet, see {@link #joinAroundPlayers}.</p>
 *
 * <p><b>Undivided</b> the whole level is one area with the level's own lists: with {@code weft.areas.divide} off, and before the first tick. <b>Divided</b> each area has its own
 * lists, which stay with it from tick to tick. The lists of the level that others read, its entities, players and block entities, are there in both cases.</p>
 *
 * <p><b>Nowhere</b> is the last one of {@link #all}: for players in land that is not loaded yet, and what belongs to no place. The main thread runs it after the others.</p>
 */
public final class AreaMap {

    /** How often areas that have lost land are looked at, and how long the parts have to be apart until they are areas of their own: a player at the edge must not move lists all the time. */
    private static final int LOOK_EVERY = 20;
    private static final int PART_AFTER = 100;

    static final class Cell {
        final int x;
        final int z;
        /** Loaded chunks. */
        int chunks;
        Area area;
        /** Which part of its area it is, see {@link AreaMap#parts}. */
        int part;

        Cell(final int x, final int z, final Area area) {
            this.x = x;
            this.z = z;
            this.area = area;
        }
    }

    private final ServerLevel level;
    private final SWMRLong2ObjectHashTable<Cell> cells = new SWMRLong2ObjectHashTable<>();
    /** The whole level as one area. */
    private final Area whole;
    private List<Area> all;
    /** Those with land, and {@link #nowhere}. Empty while undivided. */
    private final ArrayList<Area> areas = new ArrayList<>();
    @Nullable
    private Area nowhere;
    private boolean divided;
    /** Of this tick, for the random numbers of all areas. */
    long seed;
    /** Chunks in the tables of all areas, at the last front. */
    int rows;
    /** Of this tick: where the numbers of scheduled ticks and block events go on. */
    long subTicks;
    /** What the front and the end of a tick need of each area. */
    final Slate slate = new Slate();
    /** Of this tick, or null. */
    @Nullable
    public TimePackets time;
    /** Some area has got entities out of order, or other land, since the last front. */
    boolean disordered;
    /** Some area has block events of chunks that do not tick yet. Any thread may set it while areas run. */
    boolean eventsWait;
    /** A chunk has come to the table of an area, or has left it, that another thread ran: it waits until the areas are done. Any thread may set it meanwhile. */
    public volatile boolean tablesWait;
    /** Of this tick: it is not frozen. */
    boolean runsNormally;
    /** The tick of the last {@link #front}. */
    int lastFront;
    /** Of this tick: entities tick, because somebody is there or has been not long ago. */
    boolean isAwake;
    private int lastId;
    private long lastNumber; // of the block entities of an undivided level

    // for the next front
    /** Cells that touch more than one area. */
    private final ArrayList<Cell> contacts = new ArrayList<>();
    private final ArrayList<Cell> emptied = new ArrayList<>();
    /** Areas that have lost land at this front. */
    private final ArrayList<Area> poorer = new ArrayList<>();
    /** Those that have joined another one since the last front. Until the next one their lists may still be read. */
    private final List<Area> ended = new ArrayList<>(0);
    /** Whether there is a new cell since the last front. */
    private boolean landCame;
    /** Land that came since the last front where no cell was. */
    private final ArrayList<Cell> newCells = new ArrayList<>();
    /** Entities that came into land of another area in the turn of their own one. */
    private final ArrayList<Entity> strays = new ArrayList<>();
    private boolean listChanged;
    private boolean playersChanged;
    /** From where {@link #joinAroundPlayers} has looked around for each player last, in the order of the level's list. */
    private long[] lookedFrom = new long[16];
    private final Reach reach = new Reach();

    public AreaMap(final ServerLevel level) {
        this.level = level;
        this.whole = new Area(level, 0, false);
        this.all = List.of(this.whole);
    }

    // ---- questions, any thread

    /** The area that a chunk belongs to, or null if nothing near it is loaded: then only {@link #nowhere} can be there. */
    @Nullable
    public Area at(final int chunkX, final int chunkZ) {
        if (!this.divided) {
            return this.whole;
        }
        final Cell cell = this.cells.get(key(chunkX >> 2, chunkZ >> 2));
        return cell == null ? null : cell.area;
    }

    @Nullable
    public Area at(final BlockPos pos) {
        return this.at(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** The one whose lists get something that happens at this place. */
    public Area owner(final int chunkX, final int chunkZ) {
        final Area area = this.at(chunkX, chunkZ);
        if (area != null) {
            return area;
        }
        final Here here = Here.orNull();
        return here != null && here.area != null && here.area.level == this.level ? here.area.current() : this.nowhere;
    }

    public Area owner(final BlockPos pos) {
        return this.owner(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** How many chunks tick in all areas together. Does not change while they run. */
    public int rows() {
        return this.rows;
    }

    /** All areas of the level. The list does not change; at each front there can be another one. */
    public List<Area> all() {
        return this.all;
    }

    /** Whether the level is one area, so that nothing in it can be foreign to anything else in it. */
    public boolean isWhole() {
        return !this.divided;
    }

    /** Whether areas have lists of their own. */
    public boolean isDivided() {
        return this.divided;
    }

    /** Whether the entities of the level tick in this tick. Main thread, after its front. */
    public boolean isAwake() {
        return this.isAwake;
    }

    /** That of the players in land that is not loaded. Null while undivided. */
    @Nullable
    public Area nowhere() {
        return this.nowhere;
    }

    boolean contains(final Area area, final AABB box) {
        final int minX = Mth.floor(box.minX) >> 6;
        final int minZ = Mth.floor(box.minZ) >> 6;
        final int maxX = Mth.floor(box.maxX) >> 6;
        final int maxZ = Mth.floor(box.maxZ) >> 6;
        if (maxX - minX <= 2 && maxZ - minZ <= 2) {
            final Cell middle = this.cells.get(key(minX + maxX >> 1, minZ + maxZ >> 1));
            if (middle != null && middle.area == area) {
                return true; // whatever touches it belongs to it
            }
        }
        if ((maxX - minX + 1L) * (maxZ - minZ + 1L) > 256L) {
            return false;
        }
        for (int z = minZ; z <= maxZ; ++z) {
            for (int x = minX; x <= maxX; ++x) {
                final Cell cell = this.cells.get(key(x, z));
                if (cell != null && cell.area != area) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The block entities that sleep where this one is. */
    public SleepingBlockEntities sleeping(final BlockPos pos) {
        return this.divided ? this.owner(pos).tickers.sleeping : this.level.weft$sleepingBlockEntities;
    }

    private static long key(final int x, final int z) {
        return CoordinateUtils.getChunkKey(x, z);
    }

    // ---- where land and entities change

    /**
     * A chunk is about to come, to go or to change what ticks in it, in the middle of a tick, by a lane turn. Its scheduled ticks, block entities and rows are in the lists of the area
     * it lies in, or of one beside it if it is the first of its cell: they rest until the lane turn is over. Main thread, without a lock.
     */
    public void reachAround(final int chunkX, final int chunkZ) {
        if (!this.divided || !Areas.isAsking()) {
            return;
        }
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final Cell cell = this.cells.get(key((chunkX >> 2) + dx, (chunkZ >> 2) + dz));
                if (cell != null) {
                    Lane.reach(cell.area);
                }
            }
        }
    }

    /** A chunk became FULL: before anybody else can find it. Main thread. */
    public void added(final LevelChunk chunk) {
        if (!Areas.ENABLED) {
            chunk.weft$area = this.whole;
            return;
        }
        final int x = chunk.locX >> 2;
        final int z = chunk.locZ >> 2;
        Cell cell = this.cells.get(key(x, z));
        if (cell == null) {
            cell = new Cell(x, z, this.whole);
            if (this.divided) {
                cell.area = this.areaFor(cell);
                cell.area.cells.add(cell);
                cell.area.landChanged = true;
                this.disordered = true;
                this.landCame = true;
                this.newCells.add(cell);
            }
            this.cells.put(key(x, z), cell);
        }
        ++cell.chunks;
        chunk.weft$area = cell.area;
        if (this.divided) {
            this.moveTicks(chunk.locX, chunk.locZ, this.whole, cell.area);
        }
    }

    /** A chunk is not FULL any more: after nobody can find it. Main thread. */
    public void removed(final int chunkX, final int chunkZ) {
        final Cell cell = Areas.ENABLED ? this.cells.get(key(chunkX >> 2, chunkZ >> 2)) : null;
        if (cell == null) {
            return;
        }
        if (this.divided) {
            this.moveTicks(chunkX, chunkZ, cell.area, this.whole);
        }
        if (--cell.chunks == 0) {
            this.emptied.add(cell);
        }
    }

    /** The scheduled ticks of a chunk. */
    private void moveTicks(final int chunkX, final int chunkZ, final Area from, final Area to) {
        if (Areas.VERIFY) {
            Witness.lists(from, "scheduled ticks of a chunk");
            Witness.lists(to, "scheduled ticks of a chunk");
        }
        final long key = CoordinateUtils.getChunkKey(chunkX, chunkZ);
        to.blockTicks().weft$take(from.blockTicks(), key);
        to.fluidTicks().weft$take(from.fluidTicks(), key);
    }

    /** For a new cell. */
    private Area areaFor(final Cell cell) {
        Area found = null;
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final Cell other = this.cells.get(key(cell.x + dx, cell.z + dz));
                if (other == null || other.area == found) {
                    continue;
                }
                if (found != null) { // they join at the next front
                    this.contacts.add(cell);
                    found = greater(found, other.area);
                } else {
                    found = other.area;
                }
            }
        }
        return found == null ? this.create() : found;
    }

    private static Area greater(final Area a, final Area b) {
        return a.cells.size() > b.cells.size() || a.cells.size() == b.cells.size() && a.id < b.id ? a : b;
    }

    private Area create() {
        final Area area = new Area(this.level, ++this.lastId, true);
        this.areas.add(area);
        this.listChanged = true;
        return area;
    }

    /** An entity is in the lookup of the level, in this chunk, or came into this chunk. By the thread that runs its turn, or the main thread. */
    public void placed(final Entity entity, final int chunkX, final int chunkZ) {
        final Area old = entity.weft$area;
        if (!this.divided) {
            if (old != this.whole) {
                entity.weft$area = this.whole;
            }
            return;
        }
        Area area = this.at(chunkX, chunkZ);
        if (area == old && area != null) {
            return;
        }
        final Area own = old != null && old.level == this.level ? old.current() : null;
        final Here here = Here.now();
        if (old != null && old.level != this.level && AreaRun.isBeside() && !here.ofAreaThread) {
            AreaRun.leaves(entity, old.level);
        }
        if (here.ofAreaThread || here.area != null && here.area.team != null && !here.area.team.isStopped()) {
            final Area home = own != null && own.ownsLists() ? own : here.area.current(); // of a new one: that of its maker
            entity.weft$area = home;
            if (area != home && (area != null || !this.isNear(home, chunkX, chunkZ))) {
                synchronized (this.strays) {
                    this.strays.add(entity); // the rest of this tick it is a guest
                }
            }
            return;
        }
        if (area == null) {
            area = own != null && own != this.nowhere && own.ownsLists() && this.isNear(own, chunkX, chunkZ) ? own : this.nowhere;
        }
        entity.weft$area = area;
        if (own != null && own != area && own.ownsLists()) {
            area.take(entity, own);
            if (entity instanceof final ServerPlayer player) {
                this.leaves(player, own);
            }
            if (AreaRun.isBeside()) {
                AreaRun.arrived(entity, false);
            }
        } else if (own == null && AreaRun.isBeside() && (here.area == null || here.area.current() != area)) {
            entity.weft$lastTurn = MinecraftServer.currentTick; // a new one, and nobody can say whether this area has had its tick: its first turn is in the next one
        }
    }

    /** Whether a place without land is right beside this area. */
    private boolean isNear(final Area area, final int chunkX, final int chunkZ) {
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final Cell cell = this.cells.get(key((chunkX >> 2) + dx, (chunkZ >> 2) + dz));
                if (cell != null && cell.area == area) {
                    return true;
                }
            }
        }
        return false;
    }

    /** In the verify mode: whether somebody who stands in land is so near that a chunk ticks. */
    public boolean isNearSomebodyOnLand(final int chunkX, final int chunkZ) {
        for (final ServerPlayer player : this.level.players()) {
            final Area area = player.weft$area;
            if (area != null && area.current() != this.nowhere && !player.isSpectator()) {
                final double x = (chunkX << 4) + 8 - player.getX();
                final double z = (chunkZ << 4) + 8 - player.getZ();
                if (x * x + z * z < 16384.0) { // ChunkMap.playerIsCloseEnoughForSpawning
                    return true;
                }
            }
        }
        return false;
    }

    /** The chunks for which a player counts, with one more on each side, because he may move before they are asked. */
    private final class Reach implements TickTable.AroundVisitor {
        int chunkX;
        int chunkZ;
        int radius;

        /** @return false if he is not among the players of the level */
        boolean of(final ServerPlayer player) {
            this.radius = -1;
            AreaMap.this.level.moonrise$getNearbyPlayers().weft$visitAround(player, this);
            return this.radius >= 0;
        }

        @Override
        public void accept(final ServerPlayer player, final TickTable.Around around, final int nearX, final int nearZ, final int nearRadius, final int countX, final int countZ, final int countRadius) {
            this.chunkX = nearX;
            this.chunkZ = nearZ;
            this.radius = Math.max(nearRadius, countRadius) + 1;
        }

        /** Another one for each place and radius. */
        long key() {
            return (this.chunkX & 0xFFFFFFFL) << 36 | (this.chunkZ & 0xFFFFFFFL) << 8 | this.radius & 0xFFL;
        }
    }

    /** The list of the level at the last front: plugins write to it without a word. */
    private final ArrayList<ServerPlayer> playersSeen = new ArrayList<>();

    /** Only compares the references: the players themselves are not looked at. */
    private boolean areSeen(final List<ServerPlayer> players) {
        final int size = players.size();
        if (size != this.playersSeen.size()) {
            return false;
        }
        for (int i = 0; i < size; ++i) {
            if (players.get(i) != this.playersSeen.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** Somebody has come into the level, or has left it. */
    public void playerCame() {
        this.playersChanged = true;
    }

    public void playerLeft(final ServerPlayer player) {
        this.playersChanged = true;
        final Area area = player.weft$area;
        if (area != null && area.ownsLists()) {
            this.leaves(player, area.current());
        }
    }

    /** The area does no more for him in this tick, the other one begins with him in the next. Whoever goes through its list has to look at each one himself. */
    private void leaves(final ServerPlayer player, final Area area) {
        this.playersChanged = true;
        if (area.players.contains(player)) {
            final List<ServerPlayer> left = new ArrayList<>(area.players);
            left.remove(player);
            area.players = left;
        }
    }

    /** A block entity begins to tick. */
    public void startTicking(final TickingBlockEntity ticker) {
        Area area = this.at(ticker.getPos());
        if (area == null) { // the main thread makes a chunk FULL, and does not know yet whose land it will be
            area = Here.onAreaThread() ? this.owner(ticker.getPos()) : this.nowhere;
        }
        ticker.weft$setNumber(area.nextNumber());
        area.tickers.add(ticker);
    }

    /** One that ticks already does it for another block entity, or can reach farther than before. Whoever may write its block. */
    public void reachesElse(final BlockPos pos, final TickingBlockEntity ticker) {
        final Area area = this.at(pos);
        if (area != null && area.tickers != null) {
            area.tickers.reachesElse(ticker);
        }
    }

    /** The same if only the block entity is known. */
    public void reachesElse(final BlockPos pos) {
        final Area area = this.at(pos);
        if (area != null && area.tickers != null) {
            area.tickers.forgetNear();
        }
    }

    /** The number of a block entity of an undivided level. */
    public long nextTickerNumber() {
        return this.lastNumber = Math.max(this.lastNumber + 1L, (long)MinecraftServer.currentTick << 24);
    }

    // ---- the front

    /** The server is paused because nobody is online, so there is no front. A plugin can load and unload land all the same, and what is left of it must not pile up. Main thread. */
    public void paused() {
        if (this.emptied.size() >= 256) {
            this.front();
        }
    }

    /** At the front of a tick, before any area runs: join and part what has changed since the last one. Main thread, after the work of the chunk system. */
    public void front() {
        if (!Areas.ENABLED) {
            return;
        }
        this.lastFront = MinecraftServer.currentTick;
        if (!this.ended.isEmpty()) {
            this.ended.forEach(Area::forget);
            this.ended.clear();
        }
        boolean looksAtPlayers = this.landCame || !this.emptied.isEmpty() || !this.contacts.isEmpty();
        final boolean landCame = this.landCame;
        for (final Cell cell : this.emptied) {
            if (cell.chunks == 0 && this.cells.get(key(cell.x, cell.z)) == cell) {
                this.cells.remove(key(cell.x, cell.z));
                if (this.divided) {
                    cell.area.cells.remove(cell);
                    cell.area.landChanged = true;
                    this.disordered = true;
                    cell.area.mayHaveParts = true;
                    if (!this.poorer.contains(cell.area)) {
                        this.poorer.add(cell.area);
                    }
                }
            }
        }
        this.emptied.clear();
        if (this.divided != Areas.divides(this.level)) {
            if (this.divided) {
                this.unite();
            } else {
                this.divide();
            }
        }
        if (!this.divided) {
            return;
        }
        for (final Cell cell : this.contacts) {
            this.joinAround(cell);
        }
        this.contacts.clear();
        for (final Area area : this.poorer) {
            if (area.cells.isEmpty() && area.current() == area && area != this.nowhere && area.ownsLists()) {
                this.drop(area); // at once: its land can come back in this tick, as another area
            }
        }
        if (MinecraftServer.currentTick % LOOK_EVERY == 0) {
            this.lookForParts();
        }
        looksAtPlayers |= this.listChanged || this.playersChanged || !this.strays.isEmpty() || !this.areSeen(this.level.players());
        this.bringBack(looksAtPlayers);
        this.joinAroundPlayers(landCame || this.listChanged);
        if (this.disordered) {
            this.disordered = false;
            for (final Area area : this.areas) {
                area.sort();
                this.listChanged |= area.landChanged && area.findPlace();
            }
        }
        this.updatePlayers();
        if (this.listChanged) {
            this.listChanged = false;
            this.areas.remove(this.nowhere);
            this.areas.sort((a, b) -> Long.compare(a.place, b.place)); // not in the order in which the chunks were loaded
            this.areas.add(this.nowhere); // the last one
            this.all = List.copyOf(this.areas);
            this.level.weft$areaStates.clear();
            for (final Area area : this.areas) {
                this.level.weft$areaStates.add(area.caches);
            }
            this.slate.begin(this.all);
        }
        if (Areas.VERIFY) {
            this.verify();
        }
    }

    /**
     * Entities that have left their area, and players who may have got land under their feet.
     *
     * @param looksAtPlayers whether land has come, gone or changed hands, or a player has. Else each of them is where he was: whoever moves is {@link #placed} again
     */
    private void bringBack(final boolean looksAtPlayers) {
        if (this.strays.size() > 1) {
            this.strays.sort((a, b) -> Integer.compare(a.getId(), b.getId())); // not in the order in which the areas ran
        }
        for (final Entity entity : this.strays) {
            if (!entity.isRemoved() && entity.level() == this.level) {
                this.place(entity);
            }
        }
        this.strays.clear();
        this.nowhere.waitForLand(this::place);
        for (final Area area : this.poorer) { // chunks that are not FULL any more keep their block entities, and may come back with other land
            if (area.current().ownsLists()) {
                this.sortOutTickers(area.current()); // it may have joined another one just now
            }
        }
        this.poorer.clear();
        if (this.landCame) {
            this.landCame = false;
            this.nowhere.tickers.sweep();
            this.sortOut(this.nowhere, true); // a chunk registers its block entities before it is FULL
            this.newCells.forEach(this::settle);
            this.newCells.clear();
        }
        if (looksAtPlayers || Areas.VERIFY) {
            int count = 0;
            for (final ServerPlayer player : this.level.players()) {
                final Area area = this.at(player.moonrise$getSectionX(), player.moonrise$getSectionZ());
                if (area != player.weft$area || area == null) {
                    final Area before = player.weft$area;
                    this.place(player);
                    if (!looksAtPlayers && before != player.weft$area) {
                        Areas.report("nobody has told that " + player + " is in another area");
                    }
                }
                if (count == this.playersSeen.size()) {
                    this.playersSeen.add(player);
                    this.playersChanged = true;
                } else if (this.playersSeen.get(count) != player) {
                    this.playersSeen.set(count, player);
                    this.playersChanged = true;
                }
                ++count;
            }
            if (count < this.playersSeen.size()) { // Citizens takes its NPCs out of the list itself
                this.playersSeen.subList(count, this.playersSeen.size()).clear();
                this.playersChanged = true;
            }
        }
        if (this.eventsWait) {
            this.eventsWait = false;
            for (final Area area : this.areas) {
                if (!area.waitingEvents.isEmpty()) { // the land may have come, and with it another area
                    area.waitingEvents.clear();
                    this.sortOut(area, false);
                }
            }
        }
    }

    private void place(final Entity entity) {
        this.placed(entity, entity.moonrise$getSectionX(), entity.moonrise$getSectionZ());
    }

    private void updatePlayers() {
        if (!this.playersChanged) {
            return;
        }
        this.playersChanged = false;
        for (final Area area : this.areas) {
            if (!area.players.isEmpty()) {
                area.players = new ArrayList<>();
            }
        }
        for (final ServerPlayer player : this.level.players()) {
            final Area area = player.weft$area.current();
            if (area.players.isEmpty()) {
                area.players = new ArrayList<>();
            }
            area.players.add(player);
            this.level.moonrise$getNearbyPlayers().weft$visitAround(player, (same, around, a, b, c, d, e, f) -> {
                if (around.table() != area.table()) {
                    around.leave();
                }
            });
        }
        final ca.spottedleaf.moonrise.common.misc.NearbyPlayers nearby = this.level.moonrise$getNearbyPlayers();
        if (nearby.weft$trackedPlayers() != this.level.players().size()) { // Citizens takes its NPCs out of the list of the level. What they have marked would stay as it was in their last tick
            final java.util.Set<ServerPlayer> listed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            listed.addAll(this.level.players());
            for (final ServerPlayer player : nearby.weft$players()) {
                if (!listed.contains(player)) {
                    nearby.weft$visitAround(player, (same, around, a, b, c, d, e, f) -> around.leave());
                }
            }
        }
    }

    // ---- joining

    private void joinAround(final Cell cell) {
        if (this.cells.get(key(cell.x, cell.z)) != cell) {
            return;
        }
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final Cell other = this.cells.get(key(cell.x + dx, cell.z + dz));
                if (other != null && other.area != cell.area) {
                    final Area greater = greater(cell.area, other.area);
                    this.join(greater == cell.area ? other.area : cell.area, greater);
                }
            }
        }
    }

    /**
     * Joins areas that one player reaches. Whoever is in {@link #nowhere} counts for no chunk until there is land under his feet, other than on Paper: the main thread may change a player there at
     * any time, so no area can have him.
     *
     * @param everybody whether there is new land, or another area. Else only those are looked at who have moved into another chunk
     */
    private void joinAroundPlayers(final boolean everybody) {
        final List<ServerPlayer> players = this.level.players();
        if (this.lookedFrom.length < players.size()) {
            this.lookedFrom = java.util.Arrays.copyOf(this.lookedFrom, Math.max(players.size(), 2 * this.lookedFrom.length));
        }
        for (int i = 0; i < players.size(); ++i) {
            final ServerPlayer player = players.get(i);
            if (!this.reach.of(player)) {
                continue;
            }
            final long from = this.reach.key();
            if (!everybody && this.lookedFrom[i] == from) {
                continue;
            }
            this.lookedFrom[i] = from;
            final int radius = this.reach.radius;
            final int chunkX = this.reach.chunkX;
            final int chunkZ = this.reach.chunkZ;
            Area found = null;
            for (int z = chunkZ - radius >> 2; z <= chunkZ + radius >> 2; ++z) {
                for (int x = chunkX - radius >> 2; x <= chunkX + radius >> 2; ++x) {
                    final Cell cell = this.cells.get(key(x, z));
                    if (cell == null || cell.area == found) {
                        continue;
                    }
                    if (found == null) {
                        found = cell.area;
                        continue;
                    }
                    final Area greater = greater(found, cell.area);
                    this.join(greater == found ? cell.area : found, greater);
                    greater.mayHaveParts = true; // when he has gone
                    found = greater;
                    if (Weft.VERIFY) {
                        Verify.check("areas.joined", cell.area == greater, () -> "around " + player);
                    }
                }
            }
        }
    }

    private void join(final Area small, final Area big) {
        for (final Cell cell : small.cells) {
            this.give(cell, small, big);
        }
        small.cells.clear();
        for (final Entity entity : entitiesOf(small)) {
            entity.weft$area = big;
            big.take(entity, small);
        }
        big.tickers.addAll(small.tickers.takeAll());
        big.blockEvents().addAll(small.blockEvents());
        big.changedChunks().addAll(small.changedChunks());
        big.waitingEvents.addAll(small.waitingEvents);
        big.saves.addAll(small.saves);
        small.saves.clear();
        this.end(small, big);
        big.mayHaveParts |= small.mayHaveParts;
    }

    /** The area is empty. */
    private void end(final Area area, final Area successor) {
        AreaRun.save(area);
        area.join(successor);
        successor.countFrom(area);
        this.areas.remove(area);
        this.ended.add(area);
        this.listChanged = true;
        this.playersChanged = true;
    }

    /** A cell with its chunks and all entities in it. Who was in {@code from} is in {@code to} afterwards. */
    private void give(final Cell cell, final Area from, final Area to) {
        cell.area = to;
        to.cells.add(cell);
        to.landChanged = true;
        this.disordered = true;
        final EntityLookup lookup = this.level.moonrise$getEntityLookup();
        for (int z = cell.z << 2, i = 0; i < 4; ++i, ++z) {
            for (int x = cell.x << 2, j = 0; j < 4; ++j, ++x) {
                final LevelChunk chunk = this.level.getChunkSource().moonrise$getFullChunkIfLoaded(x, z);
                if (chunk != null) {
                    chunk.weft$area = to;
                    this.moveTicks(x, z, from, to);
                    if (to.table() != null) {
                        TickTable.move(chunk, to.table());
                    }
                }
                final ChunkEntitySlices slices = lookup.getChunk(x, z);
                if (slices != null) {
                    for (final Entity entity : slices.getAllEntities()) {
                        final Area area = entity.weft$area == null ? null : entity.weft$area.current();
                        entity.weft$area = to;
                        if (area != null && area != to && area.ownsLists() && to.ownsLists()) {
                            to.take(entity, area);
                        }
                    }
                }
            }
        }
    }

    private static List<Entity> entitiesOf(final Area area) {
        final List<Entity> all = new ArrayList<>(area.tracked.size());
        for (int i = 0; i < area.tracked.size(); ++i) {
            all.add(area.tracked.getUnchecked(i));
        }
        area.eachTicking(entity -> { // of those only what is not visible
            if (!area.tracked.contains(entity)) {
                all.add(entity);
            }
        });
        return all;
    }

    // ---- parting

    private void lookForParts() {
        for (final Area area : List.copyOf(this.areas)) {
            if (area == this.nowhere) {
                continue;
            }
            if (area.cells.isEmpty()) {
                this.drop(area);
                continue;
            }
            if (!area.mayHaveParts) {
                continue;
            }
            final List<List<Cell>> touching = this.parts(area.cells);
            final List<List<Cell>> parts = touching.size() == 1 ? touching : this.linked(area, touching);
            if (parts.size() == 1) {
                area.mayHaveParts = touching.size() != 1;
                area.partsSince = -1;
            } else if (area.partsSince < 0) {
                area.partsSince = MinecraftServer.currentTick;
            } else if (MinecraftServer.currentTick - area.partsSince >= PART_AFTER) {
                area.mayHaveParts = touching.size() != parts.size();
                area.partsSince = -1;
                this.part(area, parts);
            }
        }
    }

    /** An area that has lost all its land. */
    private void drop(final Area area) {
        this.sortOut(area, true); // some of the land may be there again
        this.end(area, this.nowhere);
        for (final Entity entity : entitiesOf(area)) { // on their way through land that is not loaded
            entity.weft$area = this.nowhere;
            this.nowhere.take(entity, area);
        }
        this.nowhere.tickers.addAll(area.tickers.takeAll());
        this.nowhere.blockEvents().addAll(area.blockEvents());
        this.nowhere.waitingEvents.addAll(area.waitingEvents);
        this.nowhere.changedChunks().addAll(area.changedChunks()); // a chunk says only once that it has changes
    }

    /** Who stands in land that went and came back has the area that it belonged to before, and is not asked for his place until he moves. */
    private void settle(final Cell cell) {
        if (this.cells.get(key(cell.x, cell.z)) != cell) {
            return;
        }
        final EntityLookup lookup = this.level.moonrise$getEntityLookup();
        for (int i = 0; i < 16; ++i) {
            final ChunkEntitySlices slices = lookup.getChunk((cell.x << 2) + (i & 3), (cell.z << 2) + (i >> 2));
            if (slices != null) {
                for (final Entity entity : slices.getAllEntities()) {
                    if (entity.weft$area != cell.area) {
                        this.place(entity);
                    }
                }
            }
        }
    }

    /** Which of these cells touch, the most first. */
    private List<List<Cell>> parts(final Iterable<Cell> cells) {
        for (final Cell cell : cells) {
            cell.part = 0;
        }
        final List<List<Cell>> parts = new ArrayList<>();
        final ArrayDeque<Cell> next = new ArrayDeque<>();
        for (final Cell first : cells) {
            if (first.part != 0) {
                continue;
            }
            final List<Cell> part = new ArrayList<>();
            parts.add(part);
            first.part = parts.size();
            next.add(first);
            for (Cell cell; (cell = next.poll()) != null; ) {
                part.add(cell);
                for (int dz = -1; dz <= 1; ++dz) {
                    for (int dx = -1; dx <= 1; ++dx) {
                        final Cell other = this.cells.get(key(cell.x + dx, cell.z + dz));
                        if (other != null && other.area == cell.area && other.part == 0) {
                            other.part = parts.size();
                            next.add(other);
                        }
                    }
                }
            }
        }
        parts.sort((a, b) -> Integer.compare(b.size(), a.size())); // stable
        return parts;
    }

    /** Those parts together that one player reaches, see {@link #joinAroundPlayers}. */
    private List<List<Cell>> linked(final Area area, final List<List<Cell>> parts) {
        final int[] first = new int[parts.size()]; // by part, one that it is linked to. Itself if it is the first one
        for (int i = 0; i < first.length; ++i) {
            first[i] = i;
            for (final Cell cell : parts.get(i)) {
                cell.part = i;
            }
        }
        for (final ServerPlayer player : this.level.players()) {
            if (!this.reach.of(player)) {
                continue;
            }
            final int radius = this.reach.radius;
            int found = -1;
            for (int z = this.reach.chunkZ - radius >> 2; z <= this.reach.chunkZ + radius >> 2; ++z) {
                for (int x = this.reach.chunkX - radius >> 2; x <= this.reach.chunkX + radius >> 2; ++x) {
                    final Cell cell = this.cells.get(key(x, z));
                    if (cell == null || cell.area != area) {
                        continue;
                    }
                    final int part = firstOf(first, cell.part);
                    if (found < 0) {
                        found = part;
                    } else if (found != part) {
                        first[Math.max(found, part)] = Math.min(found, part);
                        found = Math.min(found, part);
                    }
                }
            }
        }
        final List<List<Cell>> all = new ArrayList<>();
        final int[] place = new int[first.length];
        for (int i = 0; i < first.length; ++i) {
            final int of = firstOf(first, i);
            if (of == i) {
                place[i] = all.size();
                all.add(parts.get(i));
            } else {
                all.get(place[of]).addAll(parts.get(i));
            }
        }
        all.sort((a, b) -> Integer.compare(b.size(), a.size())); // stable
        return all;
    }

    private static int firstOf(final int[] first, final int part) {
        int of = part;
        while (first[of] != of) {
            of = first[of];
        }
        return of;
    }

    /** The greatest part keeps the object. */
    private void part(final Area area, final List<List<Cell>> parts) {
        AreaRun.save(area);
        area.cells.clear();
        area.cells.addAll(parts.get(0));
        area.landChanged = true;
        this.disordered = true;
        for (final List<Cell> part : parts.subList(1, parts.size())) {
            final Area other = this.create();
            other.mayHaveParts = area.mayHaveParts;
            other.countFrom(area);
            for (final Cell cell : part) {
                this.give(cell, area, other);
            }
        }
        this.sortOut(area, true);
        this.playersChanged = true;
    }

    /** What the area has in its lists by place, and is not in its land. */
    private void sortOut(final Area area, final boolean everything) {
        this.sortOut(area.blockEvents().iterator(), event -> this.at(event.pos()), area, (other, event) -> other.blockEvents().add(event));
        if (!everything) {
            return;
        }
        this.sortOut(area.changedChunks().iterator(), holder -> this.at(holder.getPos().x, holder.getPos().z), area, (other, holder) -> other.changedChunks().add(holder));
        this.sortOutTickers(area);
    }

    private void sortOutTickers(final Area area) {
        final List<TickingBlockEntity> tickers = area.tickers.take(ticker -> this.owner(ticker.getPos()) != area);
        if (tickers.isEmpty()) {
            return;
        }
        final java.util.IdentityHashMap<Area, List<TickingBlockEntity>> sorted = new java.util.IdentityHashMap<>();
        for (final TickingBlockEntity ticker : tickers) {
            sorted.computeIfAbsent(this.owner(ticker.getPos()), key -> new ArrayList<>()).add(ticker);
        }
        sorted.forEach((other, list) -> other.tickers.addAll(list));
    }

    @FunctionalInterface
    private interface Adder<T> {
        void add(Area area, T thing);
    }

    private <T> void sortOut(final Iterator<T> things, final Function<T, Area> place, final Area area, final Adder<T> adder) {
        while (things.hasNext()) {
            final T thing = things.next();
            final Area other = place.apply(thing);
            if (other != null && other != area) {
                things.remove();
                adder.add(other, thing);
            }
        }
    }

    // ---- the whole level

    private void divide() {
        this.nowhere = new Area(this.level, 0, true);
        this.areas.add(this.nowhere);
        this.divided = true;
        final List<Cell> all = new ArrayList<>();
        this.cells.forEachValue(all::add);
        all.sort((a, b) -> a.z != b.z ? Integer.compare(a.z, b.z) : Integer.compare(a.x, b.x)); // not as they lie in the table
        for (final List<Cell> part : this.parts(all)) {
            final Area area = this.create();
            for (final Cell cell : part) {
                this.give(cell, this.whole, area);
            }
        }
        this.level.weft$areaAt = (chunkX, chunkZ) -> {
            final Area area = this.at(chunkX, chunkZ);
            return area == null ? null : area.caches;
        };
        this.level.moonrise$getEntityLookup().weft$forAll(this::areaOf); // those in chunks that are not FULL wait without land: they can begin to tick before they move
        final long[] number = {0L};
        this.whole.eachTicking(entity -> {
            entity.weft$tickNumber = ++number[0]; // smaller than all that come from now on
            this.areaOf(entity).entities.add(entity);
        });
        final var tracked = ((ServerEntityLookup)this.level.moonrise$getEntityLookup()).trackerEntities;
        for (int i = 0; i < tracked.size(); ++i) {
            this.areaOf(tracked.getUnchecked(i)).tracked.add(tracked.getUnchecked(i));
        }
        for (final Mob mob : this.level.weft$mobs()) {
            final Area area = this.areaOf(mob);
            if (area.caches.navigations != null) {
                area.caches.navigations.take(mob);
            }
        }
        for (final TickingBlockEntity ticker : ((TickerList)this.level.blockEntityTickers).takeOwn()) {
            ticker.weft$setNumber(this.nextTickerNumber());
            this.owner(ticker.getPos()).tickers.addAll(List.of(ticker));
        }
        this.level.weft$sleepingBlockEntities.forget();
        for (final BlockEventData event : this.level.weft$blockEvents()) {
            this.owner(event.pos()).blockEvents().add(event);
        }
        this.level.weft$blockEvents().clear();
        for (final ChunkHolder holder : this.level.getChunkSource().weft$changedChunks()) {
            this.owner(holder.getPos().x, holder.getPos().z).changedChunks().add(holder);
        }
        this.level.getChunkSource().weft$changedChunks().clear();
        ((LevelTicks<net.minecraft.world.level.block.Block>)this.level.getBlockTicks()).weft$divide(this.viewOf(Area::blockTicks));
        ((LevelTicks<net.minecraft.world.level.material.Fluid>)this.level.getFluidTicks()).weft$divide(this.viewOf(Area::fluidTicks));
        this.listChanged = true;
        this.playersChanged = true;
    }

    private Area areaOf(final Entity entity) {
        final Area area = entity.weft$area;
        if (area == null || !area.ownsLists()) {
            entity.weft$area = this.nowhere;
            return this.nowhere;
        }
        return area;
    }

    private void unite() {
        final List<TickingBlockEntity> tickers = new ArrayList<>();
        this.divided = false;
        ((LevelTicks<net.minecraft.world.level.block.Block>)this.level.getBlockTicks()).weft$divide(null);
        ((LevelTicks<net.minecraft.world.level.material.Fluid>)this.level.getFluidTicks()).weft$divide(null);
        for (final Area area : List.copyOf(this.areas)) {
            for (final Cell cell : area.cells) {
                this.give(cell, area, this.whole);
            }
            for (final Entity entity : entitiesOf(area)) {
                entity.weft$area = this.whole;
            }
            if (area.caches.navigations != null) {
                this.level.weft$takeBackNavigations(area.caches);
            }
            tickers.addAll(area.tickers.takeAll());
            this.level.weft$blockEvents().addAll(area.blockEvents());
            this.level.getChunkSource().weft$changedChunks().addAll(area.changedChunks());
            this.end(area, this.whole);
        }
        this.level.moonrise$getEntityLookup().weft$forAll(entity -> entity.weft$area = this.whole); // also those that are in no list, or the next division takes an area of this one for alive
        ((TickerList)this.level.blockEntityTickers).addOwn(tickers);
        this.level.weft$sleepingBlockEntities.forget();
        this.poorer.clear();
        this.newCells.clear();
        this.landCame = false;
        this.lastNumber = Math.max(this.lastNumber, (long)MinecraftServer.currentTick << 24);
        this.whole.cells.clear();
        this.contacts.clear();
        this.strays.clear();
        this.playersSeen.clear();
        this.nowhere = null;
        this.listChanged = false;
        this.all = List.of(this.whole);
        this.level.weft$areaAt = null;
        this.level.weft$areaStates.clear();
    }

    private <T> Divided<T> viewOf(final Function<Area, T> part) {
        return new Divided<>() {
            @Override
            public T at(final int chunkX, final int chunkZ) {
                return part.apply(AreaMap.this.owner(chunkX, chunkZ));
            }

            @Override
            public List<T> all() {
                return AreaMap.this.all.stream().map(part).toList();
            }
        };
    }

    // ---- verify mode

    /** Everything in the lists of the level is in those of exactly one area, and in the right one. */
    private void verify() {
        final int[] ticking = new int[2];
        this.whole.eachTicking(entity -> {
            ++ticking[0];
            final Area area = entity.weft$area == null ? null : entity.weft$area.current();
            if (area == null || !area.ownsLists() || !area.entities.contains(entity)) {
                Areas.report("ticks in no area: " + entity.getType() + " in " + area);
            }
        });
        int tracked = 0;
        int players = 0;
        for (final Area area : this.areas) {
            for (final TickingBlockEntity ticker : area.tickers.list()) {
                final Area at = ticker.isRemoved() ? null : this.at(ticker.getPos());
                if (at != null && at != area) {
                    Areas.report(ticker.getType() + " of " + area + " is in " + at);
                }
            }
            final long[] last = {Long.MIN_VALUE};
            area.eachTicking(entity -> {
                ++ticking[1];
                if (entity.weft$tickNumber < last[0]) {
                    Areas.report("the entities of " + area + " are not in order");
                }
                last[0] = entity.weft$tickNumber;
                final Area at = this.at(entity.moonrise$getSectionX(), entity.moonrise$getSectionZ());
                if (at != area && (at != null || entity.weft$area.current() != area)) {
                    Areas.report(entity.getType() + " of " + area + " is in " + at);
                }
            });
            tracked += area.tracked.size();
            players += area.players.size();
            for (final Cell cell : area.cells) {
                if (cell.area != area || this.cells.get(key(cell.x, cell.z)) != cell) {
                    Areas.report("a cell of " + area + " belongs to " + cell.area);
                }
                for (int dz = -1; dz <= 1; ++dz) {
                    for (int dx = -1; dx <= 1; ++dx) {
                        final Cell other = this.cells.get(key(cell.x + dx, cell.z + dz));
                        if (other != null && other.area != area) {
                            Areas.report(area + " touches " + other.area);
                        }
                    }
                }
            }
        }
        final int inLevel = ((ServerEntityLookup)this.level.moonrise$getEntityLookup()).trackerEntities.size();
        if (ticking[0] != ticking[1] || tracked != inLevel || players != this.level.players().size()) {
            Areas.report("the areas have " + ticking[1] + " of " + ticking[0] + " entities, " + tracked + " of " + inLevel + " visible ones, " + players + " of "
                + this.level.players().size() + " players");
        }
    }
}

package weft.world;

import ca.spottedleaf.moonrise.common.list.ShortList;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Arrays;
import java.util.random.RandomGenerator;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.lighting.LightEngine;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.StateFacts;
import weft.area.Here;

/**
 * Finds the random ticks that can do anything at all. Three quarters of the blocks that Paper ticks at random are grass in the middle
 * of grass and lava with nothing around that burns: such a tick reads a dozen blocks and the light, and changes nothing, whatever
 * numbers it draws. The other blocks are the live ones of a section, {@code LevelChunkSection.weft$live}. Only these are rolled for:
 * each has the same chance as with Paper's dice.
 *
 * <p>Not live, as long as the blocks around stay as they are:</p>
 * <ul>
 * <li>grass and mycelium that keep their light, with no dirt in reach on which they could spread</li>
 * <li>lava with no block in reach that it can set on fire</li>
 * <li>bamboo with a block above, and pointed dripstone that does not hang from another block</li>
 * </ul>
 *
 * <p>The live blocks of a section are found between two ticks, see {@link Pause}. After that every change of a block nearby makes the blocks in its reach
 * live again, until somebody looks a second time. So the list can hold too many blocks, never too few. The sections report
 * their changes, see {@link #changed}. New state: a cache in the section, right for the blocks it was made from.</p>
 */
public final class LiveTicks {

    public static final Switch SWITCH = Switch.of("liveticks", true);

    // What a block state means for the ticking blocks around it.
    private static final int DIRT = 1;
    /** Grass below this block stays grass. */
    private static final int CLEAR = 1 << 1;
    /** Nothing can spread to the dirt below this block. Neither this nor {@link #CLEAR}: not sure. */
    private static final int COVER = 1 << 2;
    private static final int FLAMMABLE = 1 << 3;
    private static final int AIR = 1 << 4;
    private static final int DRIPSTONE = 1 << 5;
    /** The bits below the state generation, which grows in steps of this size. */
    private static final int FACTS = 2 * CellMasks.MAX_STALE_WRITES - 1;

    /** How far away a block can be that a tick depends on: lava asks for the neighbours of a block two steps away. */
    private static final int REACH = 3;
    private static final int GRASS_DOWN = 3; // grass spreads to the layers from 3 below to 1 above
    private static final int GRASS_UP = 1;
    /** Where blocks change again and again nobody looks for the live ones. */
    private static final int QUIET_TICKS = 100;

    private static final int WIDTH = 16 + 2 * REACH;
    // Buffers of the search for one section. Each table has its own: levels tick at the same time
    private final View[] views = new View[3 * 3 * 3];
    private final short[] found = new short[LevelChunkSection.SECTION_SIZE];
    private final int[] rows = new int[WIDTH * WIDTH]; // a bit per x, for y and z

    /** Counts the blocks that are written in the verify mode. */
    public static int writes;

    LiveTicks() {
        Arrays.setAll(this.views, i -> new View());
    }

    // ---- the block states

    /** {@link BlockState#weft$growth} is the state generation plus these bits. */
    private static int facts(final BlockState state) {
        final int known = state.weft$growth;
        return (known & ~FACTS) == StateFacts.stateGeneration() ? known & FACTS : learn(state);
    }

    private static int learn(final BlockState state) {
        final int generation = StateFacts.stateGeneration();
        final boolean covers = covers(Blocks.GRASS_BLOCK.defaultBlockState(), state);
        final boolean same = covers == covers(Blocks.MYCELIUM.defaultBlockState(), state);
        final int facts = (state.is(Blocks.DIRT) ? DIRT : 0) | (same ? covers ? COVER : CLEAR : 0) | (state.ignitedByLava() ? FLAMMABLE : 0)
            | (state.isAir() ? AIR : 0) | (state.is(Blocks.POINTED_DRIPSTONE) ? DRIPSTONE : 0);
        state.weft$growth = generation | facts;
        return facts;
    }

    /** The opposite of SpreadingSnowyDirtBlock.canBeGrass. All states of grass and mycelium are full cubes. */
    private static boolean covers(final BlockState grass, final BlockState above) {
        if (above.is(Blocks.SNOW) && above.getValue(SnowLayerBlock.LAYERS) == 1) {
            return false;
        }
        return above.getFluidState().getAmount() == 8 || LightEngine.getLightBlockInto(grass, above, Direction.UP, above.getLightBlock()) >= 15;
    }

    /** Whether the neighbours of this block can make a difference for its own ticks, apart from its place in the list. */
    private static boolean isAnotherKind(final BlockState before, final BlockState after) {
        return before.getBlock() != after.getBlock() || before.getBlock() == Blocks.POINTED_DRIPSTONE;
    }

    // ---- changes

    /** A section has another block now. Its list of ticking blocks is up to date. */
    public static void changed(final LevelChunk chunk, final LevelChunkSection section, final int x, final int y, final int z, final BlockState before, final BlockState after) {
        if (Weft.VERIFY) {
            ++writes;
        }
        final boolean ticked = before.isRandomlyTicking();
        final boolean ticks = after.isRandomlyTicking();
        final boolean around = facts(before) != facts(after);
        if (!around && ticked == ticks && !(ticks && isAnotherKind(before, after))) {
            return;
        }
        final TickTable table = TickTable.of(chunk);
        if (table == null) {
            return;
        }
        if (!TickThread.isTickThread() || Here.onAreaThread() && !table.isOfArea()) { // the table is nobody's
            table.forgetLiveElsewhere(chunk.locX, chunk.locZ);
            return;
        }
        if (section.weft$live != null) {
            final short position = (short)(x | z << 4 | y << 8);
            if (!ticks) {
                remove(section, position);
            } else if (!contains(section.weft$live, position)) {
                add(section, position);
            }
            table.liveChanged(chunk);
        }
        if (around) {
            for (int i = 0; i < chunk.getSections().length; ++i) {
                if (chunk.getSections()[i] == section) {
                    wakeAround(table, chunk, x, (i << 4) + y, z);
                    return;
                }
            }
        }
    }

    /** All ticking blocks in reach of this one are live now. The coordinates count from the bottom corner of the chunk. */
    private static void wakeAround(final TickTable table, final LevelChunk chunk, final int x, final int y, final int z) {
        for (int chunkZ = z - REACH >> 4; chunkZ <= z + REACH >> 4; ++chunkZ) {
            for (int chunkX = x - REACH >> 4; chunkX <= x + REACH >> 4; ++chunkX) {
                final LevelChunk near = (chunkX | chunkZ) == 0 ? chunk : chunk.level.weft$chunk(chunk.locX + chunkX, chunk.locZ + chunkZ);
                if (near == null) {
                    continue;
                }
                boolean changed = false;
                final LevelChunkSection[] sections = near.getSections();
                for (int i = Math.max(y - REACH, 0) >> 4; i <= Math.min(y + REACH >> 4, sections.length - 1); ++i) {
                    changed |= wakeAround(sections[i], x - (chunkX << 4), y - (i << 4), z - (chunkZ << 4));
                }
                if (changed) {
                    table.liveChanged(near);
                }
            }
        }
    }

    /** False if the section has no ticking block in reach, or if nobody knows which of its blocks are live. */
    private static boolean wakeAround(final LevelChunkSection section, final int x, final int y, final int z) {
        final short[] live = section.weft$live;
        if (live == null) {
            return false;
        }
        final ShortList ticking = section.moonrise$getTickingBlockList();
        final int size = ticking.size();
        int inReach = 0;
        for (int i = 0; i < size; ++i) {
            inReach += isInReach(ticking.getRaw(i), x, y, z) ? 1 : 0;
        }
        if (inReach == 0) {
            return false;
        }
        int next = 0;
        for (final short position : live) {
            next += isInReach(position, x, y, z) ? 0 : 1;
        }
        if (next + inReach != live.length) { // some in reach are not live
            final short[] more = new short[next + inReach];
            next = 0;
            for (final short position : live) {
                if (!isInReach(position, x, y, z)) {
                    more[next++] = position;
                }
            }
            for (int i = 0; i < size; ++i) {
                if (isInReach(ticking.getRaw(i), x, y, z)) {
                    more[next++] = ticking.getRaw(i);
                }
            }
            section.weft$live = more;
        }
        return true;
    }

    private static boolean isInReach(final short position, final int x, final int y, final int z) {
        return Math.abs((position & 15) - x) <= REACH && Math.abs((position >> 8) - y) <= REACH && Math.abs((position >> 4 & 15) - z) <= REACH;
    }

    private static boolean contains(final short[] live, final short position) {
        for (final short other : live) {
            if (other == position) {
                return true;
            }
        }
        return false;
    }

    private static void add(final LevelChunkSection section, final short position) {
        final short[] live = Arrays.copyOf(section.weft$live, section.weft$live.length + 1);
        live[live.length - 1] = position;
        section.weft$live = live;
    }

    private static void remove(final LevelChunkSection section, final short position) {
        final short[] live = section.weft$live;
        for (int i = 0; i < live.length; ++i) {
            if (live[i] == position) {
                final short[] rest = Arrays.copyOf(live, live.length - 1);
                if (i < rest.length) {
                    rest[i] = live[rest.length];
                }
                section.weft$live = rest;
                return;
            }
        }
    }

    /** The sections of a chunk have been replaced or counted anew. Any thread. */
    public static void forgetAround(final LevelChunk chunk) {
        final TickTable table = TickTable.of(chunk);
        if (table == null) {
            return;
        }
        if (TickThread.isTickThread() && (table.isOfArea() || !Here.onAreaThread())) {
            table.forgetLiveAround(chunk.locX, chunk.locZ);
        } else {
            table.forgetLiveElsewhere(chunk.locX, chunk.locZ);
        }
    }

    static void forget(final LevelChunk chunk) {
        for (final LevelChunkSection section : chunk.getSections()) {
            section.weft$live = null;
        }
        chunk.weft$randomTicksChanged = true;
    }

    // ---- the search

    /** Whether the blocks around the chunk have been the same for some time. */
    static boolean isQuiet(final LevelChunk chunk) {
        return MinecraftServer.currentTick - chunk.weft$liveChanged >= QUIET_TICKS;
    }

    /** Finds the live blocks of all sections of a chunk that ticks. */
    void find(final ServerLevel level, final LevelChunk chunk) {
        final LevelChunk[] chunks = new LevelChunk[9];
        for (int i = 0; i < chunks.length; ++i) {
            chunks[i] = level.weft$chunk(chunk.locX - 1 + i % 3, chunk.locZ - 1 + i / 3);
            if (chunks[i] == null) {
                return;
            }
            chunks[i].weft$ownSections(); // so that they report their changes
        }
        final LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; ++i) {
            if (sections[i].moonrise$getTickingBlockList().size() != 0) {
                sections[i].weft$live = find(chunks, i);
            }
        }
        for (final View view : this.views) {
            view.clear();
        }
    }

    /** Null if a section around is a plugin's own kind. */
    @Nullable
    private short[] find(final LevelChunk[] chunks, final int index) {
        for (int i = 0; i < this.views.length; ++i) {
            final LevelChunkSection[] sections = chunks[i % 9].getSections();
            final int section = index - 1 + i / 9;
            if (!this.views[i].look(section < 0 || section >= sections.length ? null : sections[section])) {
                return null;
            }
        }
        final LevelChunkSection section = chunks[4].getSections()[index];
        final ShortList ticking = section.moonrise$getTickingBlockList();
        final int size = ticking.size();
        int lowestGrass = Integer.MAX_VALUE;
        int highestGrass = Integer.MIN_VALUE;
        boolean lava = false;
        for (int i = 0; i < size; ++i) {
            final short position = ticking.getRaw(i);
            final Block block = section.states.get(position).getBlock();
            if (isGrass(block)) {
                lowestGrass = Math.min(lowestGrass, position >> 8);
                highestGrass = Math.max(highestGrass, position >> 8);
            }
            lava |= block == Blocks.LAVA;
        }
        // one after the other in the same rows, so the grass is done before the lava
        int found = 0;
        final boolean dirt = lowestGrass <= highestGrass && readOpenDirt(lowestGrass - GRASS_DOWN, highestGrass + GRASS_UP);
        for (int i = 0; i < size; ++i) {
            final short position = ticking.getRaw(i);
            final int x = position & 15;
            final int y = position >> 8;
            final int z = position >> 4 & 15;
            final BlockState state = section.states.get(position);
            if (state.getBlock() != Blocks.LAVA && (isGrass(state.getBlock()) ? (at(x, y + 1, z) & CLEAR) == 0 || dirt && isNear(x, z, 1, y - GRASS_DOWN, y + GRASS_UP)
                : state.is(Blocks.BAMBOO) ? (at(x, y + 1, z) & AIR) != 0
                : !state.is(Blocks.POINTED_DRIPSTONE) || state.getValue(PointedDripstoneBlock.TIP_DIRECTION) == Direction.DOWN && (at(x, y + 1, z) & DRIPSTONE) == 0)) {
                this.found[found++] = position;
            }
        }
        if (lava && readFlammable()) {
            for (int i = 0; i < size; ++i) {
                final short position = ticking.getRaw(i);
                if (section.states.get(position).is(Blocks.LAVA) && isNear(position & 15, position >> 4 & 15, REACH, position >> 8, (position >> 8) + REACH)) {
                    this.found[found++] = position;
                }
            }
        }
        return Arrays.copyOf(this.found, found);
    }

    private static boolean isGrass(final Block block) {
        return block == Blocks.GRASS_BLOCK || block == Blocks.MYCELIUM;
    }

    /** Whether a bit is set in the rows between these layers, not more than {@code distance} away in x and z. */
    private boolean isNear(final int x, final int z, final int distance, final int minY, final int maxY) {
        final int columns = (1 << 2 * distance + 1) - 1 << x + REACH - distance;
        int found = 0;
        for (int y = minY; y <= maxY; ++y) {
            for (int row = z - distance; row <= z + distance; ++row) {
                found |= this.rows[(y + REACH) * WIDTH + row + REACH];
            }
        }
        return (found & columns) != 0;
    }

    /** The dirt on which grass can grow. False if there is none. */
    private boolean readOpenDirt(final int minY, final int maxY) {
        int found = 0;
        for (int y = minY; y <= maxY; ++y) {
            for (int z = -1; z <= 16; ++z) {
                int row = 0;
                for (int x = -1; x <= 16; ++x) {
                    if ((at(x, y, z) & DIRT) != 0 && (at(x, y + 1, z) & COVER) == 0) {
                        row |= 1 << x + REACH;
                    }
                }
                this.rows[(y + REACH) * WIDTH + z + REACH] = row;
                found |= row;
            }
        }
        return found != 0;
    }

    private boolean readFlammable() {
        int any = 0;
        for (int i = 9; i < this.views.length; ++i) { // lava asks for nothing below it
            any |= this.views[i].any;
        }
        if ((any & FLAMMABLE) == 0) {
            return false;
        }
        int found = 0;
        for (int y = 0; y < 16 + REACH; ++y) {
            for (int z = -REACH; z < 16 + REACH; ++z) {
                int row = 0;
                for (int x = -REACH; x < 16 + REACH; ++x) {
                    row |= (at(x, y, z) & FLAMMABLE) != 0 ? 1 << x + REACH : 0;
                }
                this.rows[(y + REACH) * WIDTH + z + REACH] = row;
                found |= row;
            }
        }
        return found != 0;
    }

    /** The facts of a block, counted from the corner of the section in the middle. */
    private int at(final int x, final int y, final int z) {
        return this.views[((y >> 4) + 1) * 9 + ((z >> 4) + 1) * 3 + (x >> 4) + 1].at((y & 15) << 8 | (z & 15) << 4 | x & 15);
    }

    /** The blocks of a section by their facts. */
    private static final class View {

        private int any; // the facts of all its blocks, and maybe some more
        private int all; // if it has only one kind of block
        private final byte[] facts = new byte[256]; // per id in the palette, larger ones are global
        @Nullable
        private Palette<BlockState> palette; // null if the facts are known for all ids
        @Nullable
        private BitStorage storage; // null if it has only one kind of block

        boolean look(@Nullable final LevelChunkSection section) {
            this.storage = null;
            this.palette = null;
            if (section == null || section.hasOnlyAir()) {
                this.any = this.all = facts(Blocks.AIR.defaultBlockState()); // the same as those of void air
                return true;
            }
            if (!section.weft$plain) {
                return false;
            }
            final PalettedContainer.Data<BlockState> data = section.states.data;
            if (data.palette() instanceof GlobalPalette) {
                this.palette = data.palette();
                this.storage = data.storage();
                this.any = FACTS;
                return true;
            }
            final int size = data.palette().getSize();
            this.any = 0;
            for (int id = 0; id < size; ++id) {
                this.any |= this.facts[id] = (byte)facts(data.palette().valueFor(id));
            }
            if (size == 1) {
                this.all = this.any;
            } else {
                this.storage = data.storage();
            }
            return true;
        }

        int at(final int index) {
            if (this.storage == null) {
                return this.all;
            }
            final int id = this.storage.get(index);
            return this.palette == null ? this.facts[id] : facts(this.palette.valueFor(id));
        }

        void clear() {
            this.palette = null;
            this.storage = null;
        }
    }

    // ---- verify

    /** Ticks a block that is not live, as Paper would, and looks whether something happened. */
    static void verify(final ServerLevel level, final LevelChunk chunk, final RandomGenerator random) {
        final int index = random.nextInt(chunk.getSections().length);
        final LevelChunkSection section = chunk.getSections()[index];
        final ShortList ticking = section.moonrise$getTickingBlockList();
        if (section.weft$live == null || ticking.size() == 0) {
            return;
        }
        for (final short position : section.weft$live) {
            Verify.check("liveticks.list", section.states.get(position).isRandomlyTicking(), () -> "not a ticking block in " + chunk.getPos());
        }
        final short position = ticking.getRaw(random.nextInt(ticking.size()));
        if (contains(section.weft$live, position)) {
            return;
        }
        final BlockPos pos = new BlockPos(chunk.locX << 4 | position & 15, (index + level.getMinSectionY() << 4) + (position >> 8), chunk.locZ << 4 | position >> 4 & 15);
        final BlockState state = level.getBlockState(pos);
        Verify.check("liveticks.inert", !mayDoSomething(level, pos, state), () -> state + " at " + pos + " is live");
        final int before = writes;
        for (int i = 0; i < 4; ++i) {
            state.randomTick(level, pos, level.random);
        }
        Verify.check("liveticks.tick", writes == before, () -> state + " at " + pos + " did something");
    }

    /** The definition, one block at a time. */
    private static boolean mayDoSomething(final ServerLevel level, final BlockPos pos, final BlockState state) {
        final BlockState above = level.getBlockState(pos.above());
        if (state.is(Blocks.BAMBOO)) {
            return above.isAir();
        }
        if (state.is(Blocks.POINTED_DRIPSTONE)) {
            return state.getValue(PointedDripstoneBlock.TIP_DIRECTION) == Direction.DOWN && !above.is(Blocks.POINTED_DRIPSTONE);
        }
        final boolean grass = isGrass(state.getBlock());
        if (!grass && !state.is(Blocks.LAVA) || grass && covers(state, above)) {
            return true;
        }
        final int distance = grass ? 1 : REACH;
        for (final BlockPos near : BlockPos.betweenClosed(pos.offset(-distance, grass ? -GRASS_DOWN : 0, -distance), pos.offset(distance, grass ? GRASS_UP : REACH, distance))) {
            final BlockState other = level.getBlockState(near);
            if (grass ? other.is(Blocks.DIRT) && !covers(state, level.getBlockState(near.above())) : other.ignitedByLava()) {
                return true;
            }
        }
        return false;
    }
}

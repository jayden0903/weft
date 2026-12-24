package weft.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightInterface;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.StateFacts;

/**
 * What an entity remembers about the 8x8x8 blocks around it: three bits per block that say whether the block is nothing
 * special, and the last few block states that it asked for.
 *
 * <p>An entity asks the world a dozen times per tick whether it is in a fluid, in a wall, on a ladder, against a block, on
 * ice, and for nearly every entity the answer is the same as in the tick before. Each question goes through the chunk table,
 * the chunk, its sections, the palette and the storage, all of them cold in the processor's cache. With this object the
 * questions are answered from the entity's own memory, for as long as it stays in the area and nobody changes a block there.</p>
 *
 * <p>Whoever writes a block into a section that was read bumps the {@link #STAMPS stamp} of the section,
 * {@link PalettedContainer} does that. An area with a changed stamp is read again. Holds no reference to a level or an entity,
 * and belongs to the thread that ticks the entity.</p>
 */
public final class Surroundings {

    public static final Switch SWITCH = Switch.of("surroundings", true);

    /** Fluids that are not still water, blocks that do something to an entity inside, shapes that leave the block, blocks that are not loaded. */
    private static final int UNKNOWN = 0;
    /** No collision for anybody, no fluid and no effect on an entity inside. Air is the most common one. */
    private static final int FREE = 1;
    /** No fluid and no effect on an entity inside, and the collision shape is the whole block. Water does not flow into it. */
    private static final int SOLID = 2;
    /** {@link #FREE}, and the state is that of plain air. */
    private static final int AIR = 3;
    /** Any other shape that stays inside the block, without a fluid and without an effect on an entity inside. */
    private static final int OTHER = 4;
    /** Like {@link #FREE}, but filled with still water. Entities that can stand on fluids collide with it. */
    private static final int WATER = 5;
    /** {@link #WATER}, and the state is that of a plain water source. */
    private static final int PLAIN_WATER = 7;
    // The code below counts on these bits: 1 stands for free, 1 and 4 for water, 2 without 1 for solid.

    private static final int SIZE = 8;
    /** The chunks this far around the area have to be loaded too, {@code Entity.touchingUnloadedChunk} asks for them. */
    private static final int MARGIN = 3;
    /**
     * How long an area is used at most, as a power of two. A plugin that puts a new section into a loaded chunk and tells nobody is
     * noticed as soon as any entity reads the new section, or after this many ticks.
     */
    private static final int MAX_AGE_SHIFT = 8;
    private static final double EPSILON = CollisionUtil.COLLISION_EPSILON;

    /** A counter for every section and every chunk, found by a hash. If two share one, some areas are read again for nothing. */
    private static final int[] STAMPS = new int[1 << 14];
    private static final VarHandle STAMP = MethodHandles.arrayElementVarHandle(int[].class);
    /**
     * Counters that grow with every stamp near a place. As long as the one of an area stands still no stamp has to be compared. One for 8x8 chunks, and places
     * 128 chunks apart share one: with a single counter each block that somebody changes anywhere would send all others to their stamps, and
     * its cache line from core to core. An area looks at the counter of its lowest chunk, so a change also counts for the chunks before it.
     */
    private static final int[] CHANGES = new int[1 << 8 + 5];
    /** Two cache lines of 64 bytes for each. */
    private static final int LINE_SHIFT = 5;
    private static int questions; // only counted to verify some of them

    // Facts that stay true as long as the entity does not leave its place and no block of the area changes, see knows().
    /** There is no fluid in the box, and no chunk around it is missing. */
    static final int DRY = 1;
    /** {@code Entity.fluidHeight} is up to date, there is no lava, and no water pushes the entity. */
    static final int FLUIDS = 1 << 1;
    /** Only with {@link #FLUIDS}: the entity is in water. */
    static final int WET = 1 << 2;
    /** Only with {@link #FLUIDS}: no water would push the entity even if it could be pushed. */
    static final int NO_FLOW = 1 << 3;
    /** {@code Entity.fluidOnEyes} is up to date. */
    static final int EYES = 1 << 4;
    /** The eyes are not in a wall. */
    static final int NOT_IN_WALL = 1 << 5;
    /** No block does anything to an entity inside the box. */
    static final int PASSIVE = 1 << 6;
    /** A full block below stops every movement straight down, see {@link Standing#stopsFall}. */
    static final int STANDS = 1 << 7;
    /** The search for a block below the feet finds {@link #support}. */
    static final int SUPPORTED = 1 << 8;
    /** The block below the feet and the one at the feet are nothing special, see {@link Rest#isOnPlainGround}. */
    static final int PLAIN_GROUND = 1 << 9;
    /** The box is the one that belongs to the position. */
    static final int CENTERED = 1 << 10;
    /** A turn of the original code has left the entity as it was, see {@link CartRest} and {@link ItemRest}. */
    static final int RESTS = 1 << 11;

    private int known; // of the constants above
    private int place; // the value of Entity.weft$place it is known for
    @Nullable
    private Optional<BlockPos> support;
    /** {@code Entity.fluidOnEyes} contains the tags that this fluid had in the {@link StateFacts#tagGeneration}. Null: not known. */
    @Nullable
    FluidState eyes;
    int eyesGeneration;

    // The light at one block, see light()
    private long lightPos;
    private int lightSlots; // the numbers of the two nibble arrays
    private int lightStamp; // the sum of their stamps
    private int light = -1; // sky light << 4 | block light, or -1

    private int x;
    private int y;
    private int z;
    private int layers; // a bit for every y that was read
    private int stamps; // the sum of the stamps below the area
    private int near; // where its counter is in CHANGES
    private int seen; // the value of that counter at which the stamps were compared
    private boolean reliable; // the chunks of the area and its margin are loaded and all their sections report changes
    /** One bit per block, {@code z << 3 | x} in the word of its y. The three words of a block are the bits of its kind. */
    private final long[] bits = new long[3 * SIZE];
    // The last block states that were asked for, by the two lowest bits of their y: an entity asks for the block below it, at its
    // feet and at its eyes. No arrays, for an entity that stands still this object is all that is read.
    @Nullable
    private BlockState state0;
    @Nullable
    private BlockState state1;
    @Nullable
    private BlockState state2;
    @Nullable
    private BlockState state3;
    private long statePositions; // 16 bits each

    private Surroundings() {
    }

    // ---- what other code reports

    /** A block was written into a section that some entity has read. Called after the write, from any thread. */
    public static void blockChanged(final int section, final Object before, final Object after) {
        if (before != after) {
            bump(section & SLOT, section >>> SLOT_BITS);
        }
    }

    /** The blocks of a section were counted anew: one that counted no blocks was read as air until now. Any thread. */
    public static void blocksCounted(final int section) {
        bump(section & SLOT, section >>> SLOT_BITS);
    }

    /** A chunk was loaded or unloaded, or a plugin may have replaced its sections. Any thread. */
    public static void chunkChanged(final int chunkX, final int chunkZ) {
        bump(chunkSlot(chunkX, chunkZ), region(chunkX, chunkZ));
    }

    /** {@link StateFacts#tagGeneration} has a new value. */
    public static void statesChanged() {
        for (int i = 0; i < CHANGES.length; i += 1 << LINE_SHIFT) {
            STAMP.getAndAdd(CHANGES, i, 1);
        }
    }

    /** Lets all areas look at their age now and then, also in a world where nothing changes. */
    public static void startTick() {
        if ((MinecraftServer.currentTick & 15) == 0) {
            statesChanged();
        }
    }

    /** @param region from {@link #region} */
    private static void bump(final int slot, final int region) {
        STAMP.getAndAdd(STAMPS, slot, 1);
        STAMP.getAndAdd(CHANGES, (region & 0xFF) << LINE_SHIFT, 1);
        if (region > 0xFF) {
            final boolean first = (region & 0x100) != 0;
            final boolean firstRow = (region & 0x200) != 0;
            final int before = region - 1 & 0xF;
            final int rowBefore = region - 0x10 & 0xF0;
            if (first) {
                STAMP.getAndAdd(CHANGES, (region & 0xF0 | before) << LINE_SHIFT, 1);
            }
            if (firstRow) {
                STAMP.getAndAdd(CHANGES, (rowBefore | region & 0xF) << LINE_SHIFT, 1);
            }
            if (first && firstRow) {
                STAMP.getAndAdd(CHANGES, (rowBefore | before) << LINE_SHIFT, 1);
            }
        }
    }

    /** The number of the 8x8 chunks, and a bit each if the chunk is the first of them in x or z: an area that begins in the chunk before looks at another counter. */
    private static int region(final int chunkX, final int chunkZ) {
        return chunkX >> 3 & 0xF | (chunkZ >> 3 & 0xF) << 4 | ((chunkX & 7) == 0 ? 0x100 : 0) | ((chunkZ & 7) == 0 ? 0x200 : 0);
    }

    private static int near(final int x, final int z) {
        return (region(x - MARGIN >> 4, z - MARGIN >> 4) & 0xFF) << LINE_SHIFT;
    }

    private static final int SLOT_BITS = 14;
    private static final int SLOT = (1 << SLOT_BITS) - 1;

    /**
     * What a section remembers in {@code PalettedContainer.weft$section} for {@link #blockChanged}: its slot and its region. Never 0, that means
     * that nobody has read the section.
     */
    private static int sectionNumber(final int sectionX, final int sectionY, final int sectionZ) {
        return sectionSlot(sectionX, sectionY, sectionZ) | region(sectionX, sectionZ) << SLOT_BITS;
    }

    /**
     * From now on the section reports its changes. Call it before its blocks are read. Everybody who writes a block into a loaded chunk holds the lock of the
     * container, also between the block and the look at this number. So there are only two cases, and no write needs a fence: he sees the number and
     * reports the block, or he was done before, and the caller reads the new block.
     */
    private static void watch(final PalettedContainer<BlockState> states, final int number) {
        synchronized (states) {
            states.weft$section = number;
        }
        bump(number & SLOT, number >>> SLOT_BITS); // somebody may remember another section that was here
    }

    /** Never 0. */
    private static int sectionSlot(final int sectionX, final int sectionY, final int sectionZ) {
        return (sectionX * 0x9E3779B1 + sectionY * 0xC2B2AE35 + sectionZ * 0x85EBCA6B) >>> 18 | 1;
    }

    private static int chunkSlot(final int chunkX, final int chunkZ) {
        return (chunkX * 0x9E3779B1 + chunkZ * 0x85EBCA6B) >>> 18 & ~1;
    }

    // ---- the kind of a block state

    /** In addition to the kind: nobody climbs in this block, or walks on it because it is powder snow. */
    private static final int NOT_CLIMBABLE = 1 << 3;

    private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
    private static final BlockState PLAIN_WATER_STATE = Blocks.WATER.defaultBlockState();

    private static int kind(final BlockState state, final int generation) {
        final int known = state.weft$surroundings;
        return (known >> 4 == generation ? known : classifyAll(state, generation)) & 7;
    }

    private static int classifyAll(final BlockState state, final int generation) {
        final boolean climbable = state.is(BlockTags.CLIMBABLE) || state.getBlock() instanceof TrapDoorBlock || state.is(Blocks.POWDER_SNOW);
        final int facts = generation << 4 | (climbable ? 0 : NOT_CLIMBABLE) | classify(state);
        state.weft$surroundings = facts;
        return facts;
    }

    /** Whether {@code LivingEntity.onClimbable} is false for every entity with this block at its feet. */
    public static boolean isNotClimbable(final BlockState state) {
        final int generation = StateFacts.tagGeneration();
        final int known = state.weft$surroundings;
        return ((known >> 4 == generation ? known : classifyAll(state, generation)) & NOT_CLIMBABLE) != 0;
    }

    private static int classify(final BlockState state) {
        if (!ClassInfo.isVanilla(state.getBlock().getClass()) || !state.weft$passiveInside || state.is(BlockTags.FIRE)
            || CollisionUtil.isSpecialCollidingBlock(state)) {
            return UNKNOWN;
        }
        // Not special also means that the shape depends on nothing but the state. Only fluids ask who collides with them.
        final boolean empty = state.moonrise$emptyCollisionShape();
        final boolean plainSpeed = state.getBlock().getSpeedFactor() == 1.0F;
        if (empty && !plainSpeed) {
            return UNKNOWN;
        }
        final FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            return !empty || !fluid.is(Fluids.WATER) || !fluid.isSource() || !fluid.is(FluidTags.WATER) || fluid.is(FluidTags.LAVA) ? UNKNOWN
                : state == PLAIN_WATER_STATE ? PLAIN_WATER : WATER;
        }
        return empty ? state == AIR_STATE ? AIR : FREE : state.weft$fullCube && state.blocksMotion() && plainSpeed ? SOLID : OTHER;
    }

    // ---- the area

    /** The area of the entity with these blocks read, or null if they are too far from it. */
    @Nullable
    private static Surroundings of(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = entity.weft$surroundings;
        if (area == null || area.seen != CHANGES[area.near] && !area.isUnchanged() || !area.covers(minX, minY, minZ, maxX, maxY, maxZ)
            || !area.hasRead(minY, maxY)) {
            return update(entity, area, minX, minY, minZ, maxX, maxY, maxZ);
        }
        if (Weft.VERIFY && (++questions & 63) == 0) {
            area.verify(entity);
        }
        return area;
    }

    private boolean isUnchanged() {
        final int now = (int)STAMP.getAcquire(CHANGES, this.near); // before the stamps, blockChanged writes them in the other order
        if (this.sum() != this.stamps) {
            return false;
        }
        this.seen = now;
        return true;
    }

    private boolean covers(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        return (minX - this.x | this.x + SIZE - 1 - maxX | minY - this.y | this.y + SIZE - 1 - maxY | minZ - this.z | this.z + SIZE - 1 - maxZ) >= 0;
    }

    private boolean hasRead(final int minY, final int maxY) {
        return (layers(minY - this.y, maxY - this.y) & ~this.layers) == 0;
    }

    private static int layers(final int first, final int last) {
        return (0xFF >>> (SIZE - 1 - (last - first))) << first;
    }

    @Nullable
    private static Surroundings update(final Entity entity, @Nullable Surroundings area, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        if (!entity.weft$classInfo.serverClass() || !(entity.level() instanceof ServerLevel level) || level.isDebug() || !TickThread.isTickThread()) {
            return null;
        }
        int usual = 0;
        if (area == null || !area.isUnchanged() || !area.covers(minX, minY, minZ, maxX, maxY, maxZ)) {
            if (area == null) {
                entity.weft$surroundings = area = new Surroundings();
            }
            final AABB box = entity.getBoundingBox();
            area.moveTo(level, box);
            // What collide() will ask for. To read it together costs less than the way to the sections twice.
            usual = layers(Math.max(0, Mth.floor(box.minY) - 2 - area.y), Math.min(SIZE - 1, Mth.floor(box.maxY) + 1 - area.y));
        }
        if (!area.covers(minX, minY, minZ, maxX, maxY, maxZ)) {
            return null;
        }
        area.read(level, (usual | layers(minY - area.y, maxY - area.y)) & ~area.layers);
        return area;
    }

    private int sum() {
        int sum = StateFacts.tagGeneration() + (MinecraftServer.currentTick + this.x >> MAX_AGE_SHIFT);
        for (int chunkZ = this.z - MARGIN >> 4; chunkZ <= this.z + SIZE - 1 + MARGIN >> 4; ++chunkZ) {
            for (int chunkX = this.x - MARGIN >> 4; chunkX <= this.x + SIZE - 1 + MARGIN >> 4; ++chunkX) {
                sum += STAMPS[chunkSlot(chunkX, chunkZ)];
            }
        }
        for (int sectionY = this.y >> 4; sectionY <= this.y + SIZE - 1 >> 4; ++sectionY) {
            for (int sectionZ = this.z >> 4; sectionZ <= this.z + SIZE - 1 >> 4; ++sectionZ) {
                for (int sectionX = this.x >> 4; sectionX <= this.x + SIZE - 1 >> 4; ++sectionX) {
                    sum += STAMPS[sectionSlot(sectionX, sectionY, sectionZ)];
                }
            }
        }
        return sum;
    }

    /** Forgets everything and puts the box into the middle. */
    private void moveTo(final ServerLevel level, final AABB box) {
        this.x = start(box.minX, box.maxX);
        this.y = start(box.minY, box.maxY);
        this.z = start(box.minZ, box.maxZ);
        this.layers = 0;
        this.known = 0;
        this.light = -1;
        this.state0 = this.state1 = this.state2 = this.state3 = null;
        this.near = near(this.x, this.z);
        this.seen = (int)STAMP.getAcquire(CHANGES, this.near);
        this.stamps = this.sum(); // before the blocks: a write from another thread in between is noticed at the next question
        this.reliable = true;
        for (int chunkZ = this.z - MARGIN >> 4; chunkZ <= this.z + SIZE - 1 + MARGIN >> 4; ++chunkZ) {
            for (int chunkX = this.x - MARGIN >> 4; chunkX <= this.x + SIZE - 1 + MARGIN >> 4; ++chunkX) {
                this.reliable &= level.weft$chunk(chunkX, chunkZ) != null;
            }
        }
    }

    private static int start(final double min, final double max) {
        final int first = Mth.floor(min);
        return first - (SIZE - 1 - (Mth.floor(max) - first) >> 1);
    }

    private void read(final ServerLevel level, final int newLayers) {
        final int generation = StateFacts.tagGeneration();
        final int minSection = level.getMinSectionY();
        final long[] bits = this.bits;
        for (int layer = 0; layer < SIZE; ++layer) {
            if ((newLayers >> layer & 1) != 0) {
                bits[layer] = bits[SIZE + layer] = bits[2 * SIZE + layer] = 0L; // UNKNOWN
            }
        }
        for (int chunkZ = this.z >> 4; chunkZ <= this.z + SIZE - 1 >> 4; ++chunkZ) {
            for (int chunkX = this.x >> 4; chunkX <= this.x + SIZE - 1 >> 4; ++chunkX) {
                final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                final LevelChunkSection[] sections = chunk.getSections();
                final int minX = Math.max(this.x, chunkX << 4);
                final int maxX = Math.min(this.x + SIZE - 1, chunkX << 4 | 15);
                final int minZ = Math.max(this.z, chunkZ << 4);
                final int maxZ = Math.min(this.z + SIZE - 1, chunkZ << 4 | 15);
                for (int layer = 0; layer < SIZE; ++layer) {
                    if ((newLayers >> layer & 1) == 0) {
                        continue;
                    }
                    final int blockY = this.y + layer;
                    final int index = (blockY >> 4) - minSection;
                    if (index < 0 || index >= sections.length) {
                        this.bits[layer] |= this.mask(minX, minZ, maxX, maxZ); // FREE: Level.getBlockState has void air there
                        continue;
                    }
                    final LevelChunkSection section = sections[index];
                    if (!section.weft$plain) {
                        this.reliable = false;
                        continue;
                    }
                    final int number = sectionNumber(chunkX, blockY >> 4, chunkZ);
                    if (section.states.weft$section != number) {
                        watch(section.states, number);
                        ++this.stamps;
                    }
                    if (section.hasOnlyAir()) {
                        this.readAir(layer, this.mask(minX, minZ, maxX, maxZ));
                        continue;
                    }
                    this.readLayer(section.states, generation, blockY, minX, minZ, maxX, maxZ);
                }
            }
        }
        this.layers |= newLayers;
    }

    /** {@code LevelChunk.getBlockState} returns plain air for every block of an empty section, whatever is stored there. */
    private void readAir(final int layer, final long mask) {
        this.bits[layer] |= mask;
        this.bits[SIZE + layer] |= mask;
    }

    private void readLayer(final PalettedContainer<BlockState> states, final int generation, final int blockY, final int minX, final int minZ, final int maxX, final int maxZ) {
        final PalettedContainer.Data<BlockState> data = states.data;
        final BitStorage storage = data.storage();
        // With up to 16 states in the section a row of 16 blocks is one word. Neighbouring rows are often equal.
        final long[] words = storage.getBits() == 4 ? storage.getRaw() : null;
        final int width = maxX - minX + 1;
        long bit0 = 0L;
        long bit1 = 0L;
        long bit2 = 0L;
        int lastId = -1;
        long kind = 0L;
        long lastIds = -1L;
        long row0 = 0L;
        long row1 = 0L;
        long row2 = 0L;
        for (int z = minZ; z <= maxZ; ++z) {
            final int row = (blockY & 15) << 8 | (z & 15) << 4;
            final long ids = words == null ? -1L : words[row >> 4] >>> ((minX & 15) << 2) & 0xFFFF_FFFFL >>> 32 - (width << 2);
            if (ids < 0L || ids != lastIds) {
                lastIds = ids;
                row0 = row1 = row2 = 0L;
                for (int i = 0; i < width; ++i) {
                    final int index = row | minX + i & 15;
                    final int id = ids < 0L ? storage.get(index) : (int)(ids >> (i << 2)) & 15;
                    if (id != lastId) {
                        lastId = id;
                        kind = kind(states.get(index), generation);
                    }
                    row0 |= (kind & 1L) << i;
                    row1 |= (kind >> 1 & 1L) << i;
                    row2 |= (kind >> 2) << i;
                }
            }
            final int shift = z - this.z << 3 | minX - this.x;
            bit0 |= row0 << shift;
            bit1 |= row1 << shift;
            bit2 |= row2 << shift;
        }
        final int layer = blockY - this.y;
        this.bits[layer] |= bit0;
        this.bits[SIZE + layer] |= bit1;
        this.bits[2 * SIZE + layer] |= bit2;
    }

    /** The bits of a rectangle inside the area. */
    private long mask(final int minX, final int minZ, final int maxX, final int maxZ) {
        final long row = (0xFFL >>> (SIZE - 1 - (maxX - minX))) << (minX - this.x);
        final long rows = (0x0101_0101_0101_0101L >>> (8 * (SIZE - 1 - (maxZ - minZ)))) << (8 * (minZ - this.z));
        return row * rows;
    }

    private void verify(final Entity entity) {
        boolean same = true;
        for (int layer = 0; layer < SIZE; ++layer) {
            for (int bit = 0; bit < 64 && (this.layers >> layer & 1) != 0; ++bit) {
                final BlockPos pos = new BlockPos(this.x + (bit & 7), this.y + layer, this.z + (bit >> 3));
                final boolean loaded = ((ServerLevel)entity.level()).getChunkIfLoaded(pos.getX() >> 4, pos.getZ() >> 4) != null;
                same &= this.kindAt(layer, bit) == (loaded ? classify(entity.level().getBlockState(pos)) : UNKNOWN);
            }
        }
        Verify.check("surroundings.area", same || this.changedBeside(), entity::toString);
    }

    /**
     * For a check that has found a difference: whether another turn has changed a block here while the check was comparing. Whoever writes a block writes the stamp right after it, so the difference
     * counts only if no stamp follows that {@link #of} would notice.
     */
    private boolean changedBeside() {
        for (int i = 0; i < 2000; ++i) {
            if ((int)STAMP.getAcquire(CHANGES, this.near) != this.seen && !this.isUnchanged()) { // the question that of() asks
                return true;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private int kindAt(final int layer, final int bit) {
        return (int)(this.bits[layer] >> bit & 1L | (this.bits[SIZE + layer] >> bit & 1L) << 1 | (this.bits[2 * SIZE + layer] >> bit & 1L) << 2);
    }

    /** True if no block of the range has a collision shape, except for those who can stand on fluids. */
    private boolean isFree(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final long mask = this.mask(minX, minZ, maxX, maxZ);
        for (int layer = minY - this.y; layer <= maxY - this.y; ++layer) {
            if ((mask & ~this.bits[layer]) != 0L) {
                return false;
            }
        }
        return true;
    }

    /** True if no block of the range is {@link #UNKNOWN}. */
    private boolean isKnown(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final long mask = this.mask(minX, minZ, maxX, maxZ);
        for (int layer = minY - this.y; layer <= maxY - this.y; ++layer) {
            if ((mask & ~(this.bits[layer] | this.bits[SIZE + layer] | this.bits[2 * SIZE + layer])) != 0L) {
                return false;
            }
        }
        return true;
    }

    /** For {@link EntityAhead}, after the object itself was asked for. */
    static int readAhead(final Entity entity) {
        final Surroundings area = entity.weft$surroundings;
        return area == null ? 0 : (int)(area.bits[0] + area.bits[area.bits.length - 1]);
    }

    /** Reads a field, for {@link EntityAhead}. */
    public int weft$read() {
        return this.known + (int)this.statePositions;
    }

    // ---- one block far from the entity

    /** A number that {@link #blockStamp} returns again as long as nobody writes into the section of the block, or 0 if the block is not empty or that is not known. */
    static long stampIfEmpty(final ServerLevel level, final BlockPos pos) {
        final LevelChunk chunk = level.weft$chunk(pos.getX() >> 4, pos.getZ() >> 4);
        final int index = (pos.getY() >> 4) - level.getMinSectionY();
        if (chunk == null || index < 0 || index >= chunk.getSections().length) {
            return 0L;
        }
        final LevelChunkSection section = chunk.getSections()[index];
        if (!section.weft$plain) {
            return 0L;
        }
        final int number = sectionNumber(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        if (section.states.weft$section != number) {
            watch(section.states, number);
        }
        final long stamp = blockStamp(pos); // before the block
        return level.isEmptyBlock(pos) ? stamp : 0L;
    }

    /** Never 0. */
    static long blockStamp(final BlockPos pos) {
        final int chunkX = pos.getX() >> 4;
        final int chunkZ = pos.getZ() >> 4;
        return 1L << 32 | STAMPS[chunkSlot(chunkX, chunkZ)] + STAMPS[sectionSlot(chunkX, pos.getY() >> 4, chunkZ)] + (MinecraftServer.currentTick >> MAX_AGE_SHIFT) & 0xFFFF_FFFFL;
    }

    // ---- facts

    /** Another number means that a block near the entity may have changed. */
    static int changes(final Entity entity) {
        final Surroundings area = entity.weft$surroundings;
        return area == null ? 0 : CHANGES[area.near];
    }

    /** Everything that was {@link #remember remembered} and is still true. */
    static int facts(final Entity entity) {
        final Surroundings area = entity.weft$surroundings;
        return area != null && area.place == entity.weft$place && (area.seen == CHANGES[area.near] || area.isUnchanged()) ? area.known : 0;
    }

    static boolean knows(final Entity entity, final int fact) {
        return (facts(entity) & fact) != 0;
    }

    /** Only for facts that follow from blocks which the area has just read. */
    static void remember(final Entity entity, final int facts) {
        final Surroundings area = entity.weft$surroundings;
        if (area.place != entity.weft$place) {
            area.place = entity.weft$place;
            area.known = 0;
        }
        area.known |= facts;
    }

    /**
     * The original code is about to find something out that depends on nothing but blocks in this range. Returns a value for
     * {@link #remember(Entity, int, int)}, or -1 if the blocks are not all in the area.
     */
    static int observe(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY, maxZ);
        return area != null && area.reliable ? entity.weft$place & Integer.MAX_VALUE : -1;
    }

    /** The original code is done. */
    static void remember(final Entity entity, final int observed, final int facts) {
        final Surroundings area = entity.weft$surroundings;
        if (observed >= 0 && area != null && observed == (entity.weft$place & Integer.MAX_VALUE) && (area.seen == CHANGES[area.near] || area.isUnchanged())) {
            remember(entity, facts);
        }
    }

    /** The original code has changed something in the entity that is said to be up to date. */
    public static void forget(final Entity entity) {
        final Surroundings area = entity.weft$surroundings;
        if (area != null) {
            area.known = 0;
            area.eyes = null;
        }
    }

    static void forget(final Entity entity, final int facts) {
        final Surroundings area = entity.weft$surroundings;
        if (area != null) {
            area.known &= ~facts;
        }
    }

    /** Whether the entity stands still on the block that it knows. */
    static boolean isSupported(final Entity entity) {
        return knows(entity, SUPPORTED) && entity.weft$surroundings.support == entity.mainSupportingBlockPos;
    }

    static void rememberSupport(final Entity entity, final Optional<BlockPos> support) {
        remember(entity, SUPPORTED);
        entity.weft$surroundings.support = support;
    }

    // ---- light

    /** The sky light and the block light ({@code sky << 4 | block}) if they were read at this position and are still the same, or -1. */
    static int light(final Entity entity, final BlockPos pos) {
        final Surroundings area = entity.weft$surroundings;
        return area != null && area.light >= 0 && area.lightPos == pos.asLong() && area.lightStamp == lightStamp(area.lightSlots)
            && (area.seen == CHANGES[area.near] || area.isUnchanged()) ? area.light : -1;
    }

    /** Reads and remembers what {@link #light} returns. The chunk is the one at the position. -1 if there is no simple answer. */
    static int readLight(final Entity entity, final BlockPos pos, final ServerLevel level, final LevelChunk chunk) {
        final Surroundings area = of(entity, pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
        final StarLightInterface engine = level.getLightEngine().starlight$getLightEngine();
        final int section = (pos.getY() >> 4) - WorldUtil.getMinLightSection(level);
        final SWMRNibbleArray[] skyArrays = chunk.starlight$getSkyNibbles();
        final SWMRNibbleArray[] blockArrays = chunk.starlight$getBlockNibbles();
        if (area == null || !area.reliable || Math.abs(pos.getX()) >= 30000000 || Math.abs(pos.getZ()) >= 30000000
            || section < 0 || section >= skyArrays.length || section >= blockArrays.length) {
            return -1;
        }
        final SWMRNibbleArray sky = skyArrays[section];
        final SWMRNibbleArray block = blockArrays[section];
        final int slots = sky.weft$slot << 16 | block.weft$slot;
        final int stamp = lightStamp(slots); // before the light
        if (level.dimensionType().hasSkyLight() && sky.isNullNibbleVisible()) {
            return -1; // the light comes from a section above
        }
        area.lightPos = pos.asLong();
        area.lightSlots = slots;
        area.lightStamp = stamp;
        return area.light = engine.getSkyLightValue(pos, chunk) << 4 | engine.getBlockLightValue(pos, chunk);
    }

    private static int lightStamp(final int slots) {
        return EntityLight.stamp(slots >>> 16) + EntityLight.stamp(slots & 0xFFFF);
    }

    // ---- questions. All answers can be "do not know", then the caller runs the original code.

    /** The block state at a position close to the entity, or null. */
    @Nullable
    public static BlockState state(final Entity entity, final int x, final int y, final int z) {
        final Surroundings area = of(entity, x, y, z, x, y, z);
        if (area == null || !area.reliable) {
            return null;
        }
        final int position = y - area.y << 6 | z - area.z << 3 | x - area.x;
        final int slot = y & 3;
        final int shift = slot << 4;
        final int kind = area.kindAt(y - area.y, position & 63);
        BlockState state = kind == AIR ? AIR_STATE : kind == PLAIN_WATER ? PLAIN_WATER_STATE : area.state(slot);
        if (kind == AIR || kind == PLAIN_WATER) {
            if (Weft.VERIFY) Verify.check("surroundings.plain", state == entity.level().getBlockState(new BlockPos(x, y, z)) || area.changedBeside(), entity::toString);
        } else if (state == null || (int)(area.statePositions >> shift & 0xFFFFL) != position) {
            state = entity.level().getBlockState(new BlockPos(x, y, z));
            if (TickThread.isTickThread()) {
                area.setState(slot, state);
                area.statePositions = area.statePositions & ~(0xFFFFL << shift) | (long)position << shift;
            }
        } else if (Weft.VERIFY) {
            Verify.check("surroundings.state", state == entity.level().getBlockState(new BlockPos(x, y, z)) || area.changedBeside(), entity::toString);
        }
        return state;
    }

    @Nullable
    private BlockState state(final int slot) {
        return switch (slot) {
            case 0 -> this.state0;
            case 1 -> this.state1;
            case 2 -> this.state2;
            default -> this.state3;
        };
    }

    private void setState(final int slot, final BlockState state) {
        switch (slot) {
            case 0 -> this.state0 = state;
            case 1 -> this.state1 = state;
            case 2 -> this.state2 = state;
            default -> this.state3 = state;
        }
    }

    /** Whether the chunk of a block close to the entity is loaded. */
    public static boolean isLoaded(final Entity entity, final BlockPos pos) {
        final Surroundings area = of(entity, pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
        return area != null && area.reliable;
    }

    /** Whether the block is a full cube for everybody, like {@code weft$fullCube}. */
    static boolean isSolid(final Entity entity, final int x, final int y, final int z) {
        final Surroundings area = of(entity, x, y, z, x, y, z);
        return area != null && (area.solid(y) >> (z - area.z << 3 | x - area.x) & 1L) != 0L;
    }

    /** Whether the collision shape of the block stays inside the block. */
    static boolean isInsideItsBlock(final Entity entity, final int x, final int y, final int z) {
        final Surroundings area = of(entity, x, y, z, x, y, z);
        return area != null && area.isKnown(x, y, z, x, y, z);
    }

    /**
     * 1 if there is no fluid in the range and all chunks up to two blocks around it are loaded, -1 if there is a fluid, 0 if that is
     * not known.
     */
    static int dryness(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY, maxZ);
        if (area == null) {
            return 0;
        }
        final long mask = area.mask(minX, minZ, maxX, maxZ);
        long water = 0L;
        for (int blockY = minY; blockY <= maxY; ++blockY) {
            water |= area.water(blockY);
        }
        if ((mask & water) != 0L) {
            return -1;
        }
        return area.reliable && area.isKnown(minX, minY, minZ, maxX, maxY, maxZ) ? 1 : 0;
    }

    /** Whether the water in the range flows nowhere: next to it there is only still water and blocks that it does not flow into. */
    static boolean isCalm(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = of(entity, minX - 1, minY, minZ - 1, maxX + 1, maxY, maxZ + 1);
        if (area == null || !area.reliable) {
            return false;
        }
        final long mask = area.mask(minX, minZ, maxX, maxZ);
        for (int blockY = minY; blockY <= maxY; ++blockY) {
            final long water = area.water(blockY);
            final long inside = mask & water;
            if (((inside << 1 | inside >>> 1 | inside << SIZE | inside >>> SIZE) & ~(water | area.solid(blockY))) != 0L) {
                return false;
            }
        }
        return true;
    }

    /**
     * The height that {@code Entity.updateFluidHeightAndDoFluidPushing} finds for water if there is no other fluid than still
     * water, or -1.0 if it finds none, or NaN if that is not known. The arguments are the blocks of {@code box.deflate(1.0E-3)}.
     */
    static double waterHeight(final Entity entity, final double bottom, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY + 1, maxZ);
        if (area == null || !area.reliable || !area.isKnown(minX, minY, minZ, maxX, maxY, maxZ)) {
            return Double.NaN;
        }
        final long mask = area.mask(minX, minZ, maxX, maxZ);
        for (int blockY = maxY; blockY >= minY; --blockY) {
            final long water = mask & area.water(blockY);
            if (water == 0L) {
                continue;
            }
            // the highest layer decides: water is 8/9 high, or 1 below other water
            final int above = blockY + 1 - area.y;
            if ((water & ~(area.bits[above] | area.bits[SIZE + above] | area.bits[2 * SIZE + above])) != 0L) {
                return Double.NaN;
            }
            final float height = (water & area.water(blockY + 1)) != 0L ? 1.0F : weft.entity.Fluids.WATER_HEIGHT;
            final double diff = (double)((float)blockY + height) - bottom;
            return diff < 0.0 ? -1.0 : diff;
        }
        return -1.0;
    }

    /** The fluid that an eye at this height in this block is in, {@code EMPTY} for none, null if that is not known. */
    @Nullable
    static FluidState fluidAt(final Entity entity, final int x, final int y, final int z, final double eyeY) {
        final Surroundings area = of(entity, x, y, z, x, y + 1, z);
        if (area == null) {
            return null;
        }
        final int bit = z - area.z << 3 | x - area.x;
        if ((area.water(y) >> bit & 1L) == 0L) {
            return area.kindAt(y - area.y, bit) == UNKNOWN ? null : Fluids.EMPTY.defaultFluidState();
        }
        if (area.kindAt(y + 1 - area.y, bit) == UNKNOWN) {
            return null;
        }
        final float height = (area.water(y + 1) >> bit & 1L) != 0L ? 1.0F : weft.entity.Fluids.WATER_HEIGHT;
        return y + height > eyeY ? Fluids.WATER.defaultFluidState() : Fluids.EMPTY.defaultFluidState();
    }

    /** The blocks of a layer that are {@link #WATER} or {@link #PLAIN_WATER}. */
    private long water(final int blockY) {
        return this.bits[blockY - this.y] & this.bits[2 * SIZE + blockY - this.y];
    }

    /** The blocks of a layer that are {@link #SOLID}. */
    private long solid(final int blockY) {
        return this.bits[SIZE + blockY - this.y] & ~this.bits[blockY - this.y];
    }

    /** Whether none of the blocks that the box touches has a collision shape. Not for entities that can stand on fluids. */
    private static boolean isFree(final Entity entity, final AABB box) {
        final int minX = Mth.floor(box.minX);
        final int minY = Mth.floor(box.minY);
        final int minZ = Mth.floor(box.minZ);
        final int maxX = Mth.floor(box.maxX);
        final int maxY = Mth.floor(box.maxY);
        final int maxZ = Mth.floor(box.maxZ);
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY, maxZ);
        if (area == null || !area.isFree(minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        if (Weft.VERIFY) {
            Verify.check("surroundings.free", BlockPos.betweenClosedStream(minX, minY, minZ, maxX, maxY, maxZ)
                .allMatch(pos -> entity.level().getBlockState(pos).getCollisionShape(entity.level(), pos).isEmpty()) || area.changedBeside(), entity::toString);
        }
        return true;
    }

    /**
     * Whether neither a block nor another entity is in the way of an entity in this box. False: that is not known. The world
     * border does not count. Not for entities that can stand on fluids.
     */
    public static boolean fits(final Entity entity, final AABB box) {
        if (!SWITCH.on() || entity.weft$classInfo.standsOnFluids() || !Crowd.hasNoObstacle(entity, box)) {
            return false;
        }
        final int minX = first(box.minX);
        final int minY = first(box.minY);
        final int minZ = first(box.minZ);
        final int maxX = last(box.maxX);
        final int maxY = last(box.maxY);
        final int maxZ = last(box.maxZ);
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return false;
        }
        // one block more on each side, for shapes that leave their block
        final Surroundings area = of(entity, minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1);
        return area != null && area.reliable && area.isKnown(minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1)
            && area.isFree(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** See {@link BatTurn#isClear}. */
    static boolean isClear(final Entity entity, final double minX, final double minY, final double minZ, final double maxX, final double maxY, final double maxZ) {
        final int fromX = Mth.floor(minX - EPSILON);
        final int fromY = Mth.floor(minY - EPSILON);
        final int fromZ = Mth.floor(minZ - EPSILON);
        final int toX = Mth.floor(maxX + EPSILON);
        final int toY = Mth.floor(maxY + EPSILON);
        final int toZ = Mth.floor(maxZ + EPSILON);
        // one block more on each side, for shapes that leave their block
        final Surroundings area = of(entity, fromX - 1, fromY - 1, fromZ - 1, toX + 1, toY + 1, toZ + 1);
        if (area == null || !area.reliable || !area.isKnown(fromX - 1, fromY - 1, fromZ - 1, toX + 1, toY + 1, toZ + 1)) {
            return false;
        }
        final long mask = area.mask(fromX, fromZ, toX, toZ);
        for (int blockY = fromY; blockY <= toY; ++blockY) {
            if ((mask & ~(area.bits[blockY - area.y] & ~area.water(blockY))) != 0L) {
                return false;
            }
        }
        return !CollisionUtil.isCollidingWithBorder(entity.level().getWorldBorder(), minX, maxX, minZ, maxZ);
    }

    /** Whether the block is nothing or a full block, and slows nobody down who is above it. Only within the blocks of {@link #isClear}. */
    static boolean hasPlainSpeed(final Entity entity, final int x, final int y, final int z) {
        final Surroundings area = of(entity, x, y, z, x, y, z);
        final int kind = area == null ? UNKNOWN : area.kindAt(y - area.y, z - area.z << 3 | x - area.x);
        return kind == FREE || kind == AIR || kind == SOLID;
    }

    /** Whether {@code Entity.isInWall} is certainly false for an entity with physics. */
    public static boolean isOutsideWalls(final Entity entity) {
        final boolean known = knows(entity, NOT_IN_WALL);
        if (known && !Weft.VERIFY) {
            return true;
        }
        final double width = entity.getBbWidth() * 0.8F;
        final boolean free = isFree(entity, AABB.ofSize(entity.getEyePosition(), width, 1.0E-6, width));
        if (known) Verify.check("surroundings.wall", free, entity::toString);
        if (!free) {
            return false;
        }
        remember(entity, NOT_IN_WALL);
        return true;
    }

    /** Whether none of the blocks does anything to an entity inside. */
    static boolean isPassive(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY, maxZ);
        return area != null && area.isKnown(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * What {@code Entity.collide} leaves of a movement if no other entity is in the way and the blocks are simple: nothing to the
     * sides and above, and below nothing or a full block to stand on. Otherwise null.
     *
     * @param sweep the box in which {@code Entity.collide} looks for blocks
     */
    @Nullable
    public static Vec3 collide(final Entity entity, final AABB box, final Vec3 movement, final AABB sweep) {
        if (entity.weft$classInfo.standsOnFluids() || entity.moonrise$isHardColliding() || isTiny(movement.x) || isTiny(movement.z)
            || isOutOfReach(entity, sweep)) {
            return null;
        }
        // The blocks that CollisionUtil.getCollisionsForBlocksOrWorldBorder looks at. The outermost ones are there for shapes that leave their block.
        final int minX = Mth.floor(sweep.minX - EPSILON) - 1;
        final int minY = Mth.floor(sweep.minY - EPSILON) - 1;
        final int minZ = Mth.floor(sweep.minZ - EPSILON) - 1;
        final int maxX = Mth.floor(sweep.maxX + EPSILON) + 1;
        final int maxY = Mth.floor(sweep.maxY + EPSILON) + 1;
        final int maxZ = Mth.floor(sweep.maxZ + EPSILON) + 1;
        final Surroundings area = of(entity, minX, minY, minZ, maxX, maxY, maxZ);
        if (area == null || !area.isKnown(minX, minY, minZ, maxX, maxY, maxZ)) {
            return null;
        }

        // first the movement up or down
        double y = movement.y;
        if (y < 0.0) {
            final int fromX = first(box.minX);
            final int fromZ = first(box.minZ);
            final int toX = last(box.maxX);
            final int toZ = last(box.maxZ);
            if (fromX > toX || fromZ > toZ) {
                return null;
            }
            final long mask = area.mask(fromX, fromZ, toX, toZ);
            if ((mask & ~area.bits[Mth.floor(box.minY) - area.y]) != 0L) {
                return null; // a low shape like a closed trapdoor right below the feet, which a fast entity leaves behind it in one tick
            }
            for (int below = Mth.floor(box.minY) - 1; below + 1 - sweep.minY > EPSILON; --below) {
                if ((mask & ~area.bits[below - area.y]) != 0L) {
                    if ((mask & area.solid(below)) == 0L) {
                        return null; // only shapes that may end lower
                    }
                    y = Math.max(below + 1 - box.minY, y);
                    break;
                }
            }
        }
        if (isTiny(y)) {
            return null;
        }

        // then to the sides at the new height. If the box touches nothing there and on the way, nothing stops it.
        double bottom = box.minY + y;
        double top = box.maxY + y;
        if (movement.x == 0.0 && movement.z == 0.0) {
            if (y > 0.0) {
                bottom = box.maxY;
            } else {
                top = box.minY;
            }
        } else if (y > 0.0) {
            bottom = Math.min(bottom, box.maxY); // a fast one can be above a ceiling after one tick
        }
        final int fromX = first(Math.min(box.minX, box.minX + movement.x));
        final int fromY = first(bottom);
        final int fromZ = first(Math.min(box.minZ, box.minZ + movement.z));
        final int toX = last(Math.max(box.maxX, box.maxX + movement.x));
        final int toY = last(top);
        final int toZ = last(Math.max(box.maxZ, box.maxZ + movement.z));
        if (fromX > toX || fromZ > toZ || fromY <= toY && !area.isFree(fromX, fromY, fromZ, toX, toY, toZ)) {
            return null;
        }
        return y == movement.y ? movement : new Vec3(movement.x, y, movement.z);
    }

    /** {@code CollisionUtil.getCollisionsForBlocksOrWorldBorder} with the world border, from the area if possible. */
    public static void getCollisions(final Entity entity, final AABB box, final List<VoxelShape> shapes, final List<AABB> boxes) {
        if (!SWITCH.on() || !addCollisions(entity, box, shapes, boxes)) {
            CollisionUtil.getCollisionsForBlocksOrWorldBorder(entity.level(), entity, box, shapes, boxes, CollisionUtil.COLLISION_FLAG_CHECK_BORDER, null);
        } else if (Weft.VERIFY) {
            final List<VoxelShape> foundShapes = new ArrayList<>();
            final List<AABB> foundBoxes = new ArrayList<>();
            addCollisions(entity, box, foundShapes, foundBoxes);
            final List<VoxelShape> originalShapes = new ArrayList<>();
            final List<AABB> originalBoxes = new ArrayList<>();
            CollisionUtil.getCollisionsForBlocksOrWorldBorder(entity.level(), entity, box, originalShapes, originalBoxes, CollisionUtil.COLLISION_FLAG_CHECK_BORDER, null);
            Verify.check("surroundings.collisions", foundBoxes.equals(originalBoxes)
                && foundShapes.stream().map(VoxelShape::toAabbs).toList().equals(originalShapes.stream().map(VoxelShape::toAabbs).toList()),
                () -> entity + " " + box + " " + foundBoxes + foundShapes + " " + originalBoxes + originalShapes);
        }
    }

    /** In the order of the original, which matters for blocks that the entity touches. False: not known, and nothing was added. */
    private static boolean addCollisions(final Entity entity, final AABB box, final List<VoxelShape> shapes, final List<AABB> boxes) {
        final int minX = Mth.floor(box.minX - EPSILON);
        final int minY = Mth.floor(box.minY - EPSILON);
        final int minZ = Mth.floor(box.minZ - EPSILON);
        final int maxX = Mth.floor(box.maxX + EPSILON);
        final int maxY = Mth.floor(box.maxY + EPSILON);
        final int maxZ = Mth.floor(box.maxZ + EPSILON);
        if (entity.weft$classInfo.standsOnFluids() || entity instanceof AbstractMinecart || isOutOfReach(entity, box)) {
            return false;
        }
        // one block more on each side, for shapes that leave their block
        final Surroundings area = of(entity, minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1);
        if (area == null || !area.isKnown(minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1)) {
            return false;
        }
        for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; ++chunkZ) {
            for (int chunkX = minX >> 4; chunkX <= maxX >> 4; ++chunkX) {
                final long mask = area.mask(Math.max(minX, chunkX << 4), Math.max(minZ, chunkZ << 4), Math.min(maxX, chunkX << 4 | 15), Math.min(maxZ, chunkZ << 4 | 15));
                for (int blockY = minY; blockY <= maxY; ++blockY) {
                    for (long blocks = mask & ~area.bits[blockY - area.y]; blocks != 0L; blocks &= blocks - 1L) {
                        final int bit = Long.numberOfTrailingZeros(blocks);
                        area.addCollision(entity, area.x + (bit & 7), blockY, area.z + (bit >> 3), box, shapes, boxes);
                    }
                }
            }
        }
        return true;
    }

    private void addCollision(final Entity entity, final int blockX, final int blockY, final int blockZ, final AABB box, final List<VoxelShape> shapes, final List<AABB> boxes) {
        VoxelShape shape = Shapes.block();
        if ((this.solid(blockY) >> (blockZ - this.z << 3 | blockX - this.x) & 1L) == 0L) {
            final BlockState state = ((ServerLevel)entity.level()).weft$chunk(blockX >> 4, blockZ >> 4).getBlockState(blockX, blockY, blockZ);
            shape = state.moonrise$getConstantContextCollisionShape();
            if (shape == null) {
                shape = state.getCollisionShape(entity.level(), new BlockPos(blockX, blockY, blockZ), new CollisionUtil.LazyEntityCollisionContext(entity));
            }
        }
        final AABB single = shape.moonrise$getSingleAABBRepresentation();
        if (single != null) {
            final AABB moved = single.move((double)blockX, (double)blockY, (double)blockZ);
            if (CollisionUtil.voxelShapeIntersect(box, moved)) {
                boxes.add(moved);
            }
        } else if (!shape.isEmpty()) {
            final VoxelShape moved = shape.move((double)blockX, (double)blockY, (double)blockZ);
            if (CollisionUtil.voxelShapeIntersectNoEmpty(moved, box)) {
                shapes.add(moved);
            }
        }
    }

    /**
     * Whether a box touches the world border or is higher than any area. Plugins can set a speed for which a block position
     * is no int any more; to the sides the border is in the way of that.
     */
    private static boolean isOutOfReach(final Entity entity, final AABB box) {
        return !(box.maxY - box.minY < SIZE) || CollisionUtil.isCollidingWithBorder(entity.level().getWorldBorder(), box);
    }

    /** The collision code sometimes turns so little into 0.0. */
    private static boolean isTiny(final double value) {
        return Math.abs(value) <= EPSILON && value != 0.0;
    }

    // The blocks that a box touches from min to max. The collision code ignores overlaps up to EPSILON.
    private static int first(final double min) {
        return Mth.floor(min + EPSILON);
    }

    private static int last(final double max) {
        return Mth.ceil(max - EPSILON) - 1;
    }
}

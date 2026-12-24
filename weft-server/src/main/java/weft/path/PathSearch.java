package weft.path;

import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.objects.Object2BooleanOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import net.minecraft.world.level.pathfinder.SwimNodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.StateFacts;
import weft.entity.ClassInfo;

/**
 * The path search of mobs that walk or swim: {@code PathFinder.findPath} with a {@link WalkNodeEvaluator} or a {@link SwimNodeEvaluator}, step by step the same, but with what it finds out in arrays that
 * all searches of a thread share. In Paper every mob has three hash maps of its own, cold in the processor's cache whenever the mob gets its turn, and asks
 * {@link PathTypeCache} about 80 times per node, nearly always for a block that the same search has just asked for.
 *
 * <p><b>Same answers, stale ones included.</b> An entry of {@link PathTypeCache} can be out of date (blocks written without an update, chunks that were not loaded
 * when somebody asked), and which ones survive depends on every question ever asked, because a question for one position drives out another. So this search
 * asks the same questions in the same order, except for those that certainly change nothing: {@link #bits} says for the blocks around the way that they are
 * in the cache right now. A bit is set by a question and cleared as soon as another position takes the place. The cache ends up as after Paper's search.</p>
 *
 * <p>One object per thread. Holds no reference to the world between two searches.</p>
 */
public final class PathSearch {

    public static final Switch SWITCH = Switch.of("pathsearch", true);
    /** The same for fish and others in the water. They do not use {@link PathTypeCache}. */
    public static final Switch SWIMS = Switch.of("swimsearch", true);

    private static final ThreadLocal<PathSearch> OF_THREAD = ThreadLocal.withInitial(PathSearch::new);

    /** Up to this range the keys of {@link #keys} are unique. */
    private static final float MAX_RANGE = 64.0F;
    /** Node.createHash takes nodes 256 blocks above each other for the same. */
    private static final int MAX_HEIGHT = 250;

    private static final PathType[] TYPES = PathType.values();
    private static final int BLOCKED = PathType.BLOCKED.ordinal();
    private static final int OPEN = PathType.OPEN.ordinal();
    private static final int WALKABLE = PathType.WALKABLE.ordinal();
    private static final int WALKABLE_DOOR = PathType.WALKABLE_DOOR.ordinal();
    private static final int TRAPDOOR = PathType.TRAPDOOR.ordinal();
    private static final int POWDER_SNOW = PathType.POWDER_SNOW.ordinal();
    private static final int FENCE = PathType.FENCE.ordinal();
    private static final int WATER = PathType.WATER.ordinal();
    private static final int BREACH = PathType.BREACH.ordinal();
    private static final int RAIL = PathType.RAIL.ordinal();
    private static final int UNPASSABLE_RAIL = PathType.UNPASSABLE_RAIL.ordinal();
    private static final int DOOR_OPEN = PathType.DOOR_OPEN.ordinal();
    private static final int DOOR_WOOD_CLOSED = PathType.DOOR_WOOD_CLOSED.ordinal();
    private static final int DOOR_IRON_CLOSED = PathType.DOOR_IRON_CLOSED.ordinal();
    private static final int STICKY_HONEY = PathType.STICKY_HONEY.ordinal();
    /** What the block below makes of an open one, or -1 if that depends on the blocks around it. */
    private static final byte[] ABOVE = new byte[TYPES.length];
    /** What a block makes of the ground next to it, or -1. */
    private static final byte[] BESIDE = new byte[TYPES.length];
    /** By 2D data value, and the order of {@code Direction.Plane.HORIZONTAL}. */
    private static final int[] STEP_X = new int[4];
    private static final int[] STEP_Z = new int[4];
    private static final int[] ORDER = new int[4];
    private static final int[] CLOCKWISE = new int[4];
    /** In the order of {@code Direction.values()}. */
    private static final int[] SIDES = {Direction.NORTH.get2DDataValue(), Direction.SOUTH.get2DDataValue(), Direction.WEST.get2DDataValue(), Direction.EAST.get2DDataValue()};
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    static {
        Arrays.fill(ABOVE, (byte)-1);
        ABOVE[OPEN] = ABOVE[WATER] = ABOVE[PathType.LAVA.ordinal()] = ABOVE[WALKABLE] = (byte)OPEN;
        for (final PathType same : new PathType[] {PathType.DAMAGE_FIRE, PathType.DAMAGE_OTHER, PathType.STICKY_HONEY, PathType.DAMAGE_CAUTIOUS}) {
            ABOVE[same.ordinal()] = (byte)same.ordinal();
        }
        ABOVE[POWDER_SNOW] = (byte)PathType.DANGER_POWDER_SNOW.ordinal();
        ABOVE[TRAPDOOR] = (byte)PathType.DANGER_TRAPDOOR.ordinal();
        Arrays.fill(BESIDE, (byte)-1);
        BESIDE[PathType.DAMAGE_OTHER.ordinal()] = (byte)PathType.DANGER_OTHER.ordinal();
        BESIDE[PathType.DAMAGE_FIRE.ordinal()] = BESIDE[PathType.LAVA.ordinal()] = (byte)PathType.DANGER_FIRE.ordinal();
        BESIDE[WATER] = (byte)PathType.WATER_BORDER.ordinal();
        BESIDE[PathType.DAMAGE_CAUTIOUS.ordinal()] = (byte)PathType.DAMAGE_CAUTIOUS.ordinal();
        int i = 0;
        for (final Direction direction : Direction.Plane.HORIZONTAL) {
            final int value = direction.get2DDataValue();
            STEP_X[value] = direction.getStepX();
            STEP_Z[value] = direction.getStepZ();
            CLOCKWISE[value] = direction.getClockWise().get2DDataValue();
            ORDER[i++] = value;
        }
    }

    private boolean busy;

    // ---- the question
    private PathNavigationRegion region;
    private ServerLevel level;
    private Mob mob;
    private boolean swims;
    private boolean breaches; // may leave the water
    private boolean canFloat;
    private boolean canOpenDoors;
    private boolean canPassDoors;
    private boolean canWalkOverFences;
    private boolean plainShapes; // the mob does not stand on fluids
    private boolean nearBorder;
    private int width;
    private int height;
    private float boxWidth;
    private int minY;
    private int maxFall;
    private int stepUp;
    private double jumpHeight;
    private int mobX;
    private int mobY;
    private int mobZ;
    private final float[] malus = new float[TYPES.length]; // NaN: not asked yet

    // ---- blocks: the last few sections
    private static final int SECTIONS = 64;
    private final long[] sectionKeys = new long[SECTIONS];
    /** Null: no chunk there. {@link #NOTHING}: air. */
    private final PalettedContainer<BlockState>[] sections = new PalettedContainer[SECTIONS];
    /** Has blocks with {@link CollisionUtil#isSpecialCollidingBlock}. */
    private final boolean[] sectionSpecial = new boolean[SECTIONS];
    private static final PalettedContainer<BlockState> NOTHING = new PalettedContainer<>(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    // ---- Paper's cache of block types, and what of it is known to be there
    private long[] cachePositions;
    private PathType[] cacheTypes;
    private static final int SIZE = 64; // blocks to each side of the window
    private static final int LAYERS = 32;
    private static final int LAYER = SIZE * 4;
    /**
     * A window of the cache: four words for each row of 64 blocks in x. The bit of a block says that the cache has it, and [0] that it is no danger to those beside it,
     * [1] that it is open, [2] that it is blocked. [3] is not used.
     */
    private final long[] bits = new long[LAYERS * LAYER];
    private int usedLayers;
    private int windowX;
    private int windowY;
    private int windowZ;
    /** 27 blocks without the three in the middle column. */
    private static final int AROUND = (1 << 27) - 1 & ~(1 << 10 | 1 << 13 | 1 << 16);
    private int lost; // blocks of the window that another one drove out of the cache

    // ---- what is known about the places a mob can be at, a hash table
    private static final int CELLS = 1 << 14;
    /** Cells beside each other are neighbours in the table too; a row has 67 places, a layer 64 rows. */
    private static final int ROW = 67;
    private static final int STOREY = 64 * ROW;
    private int generation;
    private int cells;
    private int[] keys = new int[CELLS];
    private byte[] types = new byte[CELLS]; // of the mob, -1: not known
    private int[] nodes = new int[CELLS]; // -1: none
    private double[] floors = new double[CELLS]; // NaN: not known

    // ---- nodes
    private static final int NODES = 1 << 10;
    private int nodeCount;
    private int[] nodeX = new int[NODES];
    private int[] nodeY = new int[NODES];
    private int[] nodeZ = new int[NODES];
    private float[] nodeG = new float[NODES];
    private float[] nodeH = new float[NODES];
    private float[] nodeF = new float[NODES];
    private float[] nodeWalked = new float[NODES];
    private float[] nodeMalus = new float[NODES];
    private int[] nodeFrom = new int[NODES];
    private int[] nodeHeap = new int[NODES];
    private byte[] nodeType = new byte[NODES];
    private boolean[] nodeClosed = new boolean[NODES];

    // ---- net.minecraft.world.level.pathfinder.BinaryHeap
    private int[] heap = new int[NODES];
    private float[] heapF = new float[NODES];
    private int heapSize;

    // ---- targets
    private int targetCount;
    private BlockPos[] targets = new BlockPos[4];
    private float[] targetBest = new float[4];
    private int[] targetNode = new int[4];
    private boolean[] targetReached = new boolean[4];

    private final int[] around = new int[4];
    private final int[] neighbors = new int[10];
    private final Object2BooleanOpenHashMap<AABB> collisions = new Object2BooleanOpenHashMap<>();

    private PathSearch() {
    }

    /** The search of the calling thread, or null if Paper's has to run: classes of plugins, a range that nobody has, or a target far away. */
    @Nullable
    public static PathSearch of(final NodeEvaluator evaluator, final PathNavigationRegion region, final Mob mob, final Set<BlockPos> targetPositions, final float maxRange) {
        // the class of the rules is asked every time, a plugin can put other ones into a PathFinder
        final Class<?> rules = evaluator.getClass();
        if (rules == WalkNodeEvaluator.class ? !SWITCH.on() : rules != SwimNodeEvaluator.class || !SWIMS.on()) {
            return null;
        }
        if (!mob.weft$classInfo.serverClass() || region.getClass() != PathNavigationRegion.class || region.weft$level() != mob.level() || !(mob.level() instanceof ServerLevel)
            || !tellsNodesApart(mob, targetPositions, maxRange)) {
            return null;
        }
        final PathSearch search = OF_THREAD.get();
        return search.busy ? null : search;
    }

    /**
     * Whether Paper's search has a node of its own for every place that this one can come to. {@code Node.createHash} takes two places for the same if they are 128 blocks apart in x or z, or
     * 256 in y, or a multiple of it: the second one gets the node of the first. The targets have their nodes before the search begins, so on the way to one that
     * is far away a place near the mob can be the target for Paper, and no way leads through it.
     */
    static boolean tellsNodesApart(final Mob mob, final Set<BlockPos> targets, final float maxRange) {
        final int fall = mob.getMaxFallDistance();
        if (targets.isEmpty() || !(maxRange <= MAX_RANGE) || fall + 2.0F * maxRange > MAX_HEIGHT) {
            return false;
        }
        final int reach = (int)maxRange + 3; // the last step, and the start can be beside the block of the mob
        final int far = targets.size() == 1 ? 127 - reach : Math.min(63, 127 - reach); // two targets are not the same either
        final int high = 255 - reach - fall;
        for (final BlockPos target : targets) {
            if (Math.abs(target.getX() - mob.getBlockX()) > far || Math.abs(target.getZ() - mob.getBlockZ()) > far || Math.abs(target.getY() - mob.getBlockY()) > high) {
                return false;
            }
        }
        return true;
    }

    /** {@code PathFinder.findPath}. */
    @Nullable
    public Path find(final NodeEvaluator evaluator, final PathNavigationRegion region, final Mob mob, final Set<BlockPos> targetPositions, final float maxRange, final int accuracy, final int maxVisited) {
        this.busy = true;
        try {
            this.prepare(evaluator, region, mob);
            this.setTargets(targetPositions);
            final int start;
            if (this.swims) {
                final AABB box = mob.getBoundingBox();
                start = this.node(Mth.floor(box.minX), Mth.floor(box.minY + 0.5), Mth.floor(box.minZ));
            } else {
                mob.onPathfindingStart();
                this.placeWindow();
                start = this.start();
            }
            final boolean reached = this.search(start, maxRange, accuracy, maxVisited);
            final Path path = this.best(reached);
            if (!this.swims) {
                mob.onPathfindingDone();
            }
            return path;
        } finally {
            this.forget();
            this.busy = false;
        }
    }

    // ---- before and after

    private void prepare(final NodeEvaluator evaluator, final PathNavigationRegion region, final Mob mob) {
        this.region = region;
        this.level = (ServerLevel)mob.level();
        this.mob = mob;
        final PathTypeCache cache = this.level.getPathTypeCache();
        this.cachePositions = cache.weft$positions();
        this.cacheTypes = cache.weft$types();
        this.boxWidth = mob.getBbWidth();
        this.width = Mth.floor(this.boxWidth + 1.0F);
        this.height = Mth.floor(mob.getBbHeight() + 1.0F);
        evaluator.weft$measured(this.width, this.height);
        this.swims = evaluator instanceof SwimNodeEvaluator;
        this.breaches = this.swims && ((SwimNodeEvaluator)evaluator).weft$breaches();
        this.canFloat = evaluator.canFloat();
        this.canOpenDoors = evaluator.canOpenDoors();
        this.canPassDoors = evaluator.canPassDoors();
        this.canWalkOverFences = evaluator.canWalkOverFences();
        this.plainShapes = !mob.weft$classInfo.standsOnFluids();
        final AABB box = mob.getBoundingBox(); // a plugin can give it another one than the mob's size
        this.nearBorder = this.level.getWorldBorder().getDistanceToBorder(mob) < 2.0 * (1.0 + Math.max(this.boxWidth, Math.max(box.getXsize(), box.getZsize())));
        this.minY = this.level.getMinY();
        this.maxFall = mob.getMaxFallDistance();
        final float step = mob.maxUpStep();
        this.stepUp = Mth.floor(Math.max(1.0F, step));
        this.jumpHeight = Math.max(1.125, (double)step);
        final BlockPos position = mob.blockPosition();
        this.mobX = position.getX();
        this.mobY = position.getY();
        this.mobZ = position.getZ();
        Arrays.fill(this.malus, Float.NaN);
        Arrays.fill(this.sectionKeys, Long.MIN_VALUE); // y is far outside of any world
        this.cells = 0;
        if (++this.generation == 16) {
            Arrays.fill(this.keys, 0);
            this.generation = 1;
        }
        this.nodeCount = 0;
        this.heapSize = 0;
        this.targetCount = 0;
    }

    private void forget() {
        this.region = null;
        this.level = null;
        this.mob = null;
        this.cachePositions = null;
        this.cacheTypes = null;
        Arrays.fill(this.sections, null);
        Arrays.fill(this.targets, 0, this.targetCount, null);
        if (!this.collisions.isEmpty()) {
            this.collisions.clear();
        }
    }

    private void setTargets(final Set<BlockPos> positions) {
        for (final BlockPos position : positions) {
            if (this.targetCount == this.targets.length) {
                this.targets = Arrays.copyOf(this.targets, 2 * this.targetCount);
                this.targetBest = new float[this.targets.length];
                this.targetNode = new int[this.targets.length];
                this.targetReached = new boolean[this.targets.length];
            }
            this.targets[this.targetCount++] = position;
        }
        Arrays.fill(this.targetBest, 0, this.targetCount, Float.MAX_VALUE);
        Arrays.fill(this.targetReached, 0, this.targetCount, false);
    }

    /** The mob is in the window, and as much as possible of the way to the first target. */
    private void placeWindow() {
        int usedLayers = this.usedLayers;
        while (usedLayers != 0) {
            final int layer = Integer.numberOfTrailingZeros(usedLayers);
            Arrays.fill(this.bits, layer * LAYER, (layer + 1) * LAYER, 0L);
            usedLayers &= usedLayers - 1;
        }
        this.usedLayers = 0;
        final BlockPos target = this.targets[0];
        this.windowX = this.mobX + Mth.clamp((target.getX() - this.mobX) / 2, -SIZE / 4, SIZE / 4) - SIZE / 2;
        this.windowY = this.mobY + Mth.clamp((target.getY() - this.mobY) / 2, -LAYERS / 4, LAYERS / 4) - LAYERS / 2;
        this.windowZ = this.mobZ + Mth.clamp((target.getZ() - this.mobZ) / 2, -SIZE / 4, SIZE / 4) - SIZE / 2;
    }

    // ---- PathFinder

    private boolean search(final int start, final float maxRange, final int accuracy, final int maxVisited) {
        this.nodeG[start] = 0.0F;
        this.nodeH[start] = this.distanceToTargets(start);
        this.nodeF[start] = this.nodeH[start];
        this.insert(start);
        final int startX = this.nodeX[start];
        final int startY = this.nodeY[start];
        final int startZ = this.nodeZ[start];
        int visited = 0;
        while (this.heapSize != 0) {
            if (++visited >= maxVisited) {
                break;
            }
            final int node = this.pop();
            this.nodeClosed[node] = true;
            final int x = this.nodeX[node];
            final int y = this.nodeY[node];
            final int z = this.nodeZ[node];
            boolean reached = false;
            for (int i = 0; i < this.targetCount; ++i) {
                final BlockPos target = this.targets[i];
                if ((float)(Math.abs(target.getX() - x) + Math.abs(target.getY() - y) + Math.abs(target.getZ() - z)) <= accuracy) {
                    this.targetReached[i] = true;
                    reached = true;
                }
            }
            if (reached) {
                return true;
            }
            if (distance(startX - x, startY - y, startZ - z) >= maxRange) {
                continue;
            }
            final int count = this.swims ? this.swimNeighbors(x, y, z) : this.neighbors(node, x, y, z);
            final float walked = this.nodeWalked[node];
            final float g = this.nodeG[node];
            for (int i = 0; i < count; ++i) {
                final int next = this.neighbors[i];
                final float way = distance(this.nodeX[next] - x, this.nodeY[next] - y, this.nodeZ[next] - z);
                final float nextWalked = walked + way;
                this.nodeWalked[next] = nextWalked;
                final float nextG = g + way + this.nodeMalus[next];
                final boolean open = this.nodeHeap[next] >= 0;
                if (nextWalked < maxRange && (!open || nextG < this.nodeG[next])) {
                    this.nodeFrom[next] = node;
                    this.nodeG[next] = nextG;
                    final float h = open ? this.nodeH[next] : this.distanceToTargets(next) * 1.5F; // the way to the targets is the same as at the first time
                    this.nodeH[next] = h;
                    if (open) {
                        this.changeCost(next, nextG + h);
                    } else {
                        this.nodeF[next] = nextG + h;
                        this.insert(next);
                    }
                }
            }
        }
        return false;
    }

    private static float distance(final int x, final int y, final int z) {
        final float dx = x;
        final float dy = y;
        final float dz = z;
        return Mth.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private float distanceToTargets(final int node) {
        final int x = this.nodeX[node];
        final int y = this.nodeY[node];
        final int z = this.nodeZ[node];
        float best = Float.MAX_VALUE;
        for (int i = 0; i < this.targetCount; ++i) {
            final BlockPos target = this.targets[i];
            final float distance = distance(target.getX() - x, target.getY() - y, target.getZ() - z);
            if (distance < this.targetBest[i]) {
                this.targetBest[i] = distance;
                this.targetNode[i] = node;
            }
            best = Math.min(distance, best);
        }
        return best;
    }

    /** The path to one of the targets that were reached, or to the place that is closest to one of them, by the same rules as in Paper. */
    private Path best(final boolean reached) {
        int best = -1;
        int bestCount = 0;
        double bestDistance = 0.0;
        for (int i = 0; i < this.targetCount; ++i) {
            if (reached && !this.targetReached[i]) {
                continue;
            }
            final int end = this.targetNode[i];
            int count = 1;
            for (int node = this.nodeFrom[end]; node >= 0; node = this.nodeFrom[node]) {
                ++count;
            }
            final BlockPos target = this.targets[i];
            final double distance = (float)Math.abs(target.getX() - this.nodeX[end]) + (float)Math.abs(target.getY() - this.nodeY[end]) + (float)Math.abs(target.getZ() - this.nodeZ[end]);
            if (best < 0 || (reached && distance != bestDistance ? distance < bestDistance : count < bestCount)) {
                best = i;
                bestCount = count;
                bestDistance = distance;
            }
        }
        final Node[] way = new Node[bestCount];
        int node = this.targetNode[best];
        Node after = null;
        for (int i = bestCount - 1; i >= 0; --i) {
            final Node made = new Node(this.nodeX[node], this.nodeY[node], this.nodeZ[node]);
            made.heapIdx = this.nodeHeap[node];
            made.g = this.nodeG[node];
            made.h = this.nodeH[node];
            made.f = this.nodeF[node];
            made.closed = this.nodeClosed[node];
            made.walkedDistance = this.nodeWalked[node];
            made.costMalus = this.nodeMalus[node];
            made.type = TYPES[this.nodeType[node]];
            if (after != null) {
                after.cameFrom = made;
            }
            way[i] = after = made;
            node = this.nodeFrom[node];
        }
        return new Path(new ArrayList<>(Arrays.asList(way)), this.targets[best], reached);
    }

    // ---- WalkNodeEvaluator

    private int start() {
        final Mob mob = this.mob;
        final BlockPos.MutableBlockPos pos = this.pos;
        int y = mob.getBlockY();
        final int x = Mth.floor(mob.getX());
        final int z = Mth.floor(mob.getZ());
        BlockState state = this.state(x, y, z);
        if (!mob.canStandOnFluid(state.getFluidState())) {
            if (this.canFloat && mob.isInWater()) {
                while (state.is(Blocks.WATER) || state.getFluidState() == Fluids.WATER.getSource(false)) {
                    state = this.state(x, ++y, z);
                }
                y--;
            } else if (mob.onGround()) {
                y = Mth.floor(mob.getY() + 0.5);
            } else {
                int below = Mth.floor(mob.getY() + 1.0);
                while (below > this.minY) {
                    y = below--;
                    state = this.state(x, below, z);
                    if (!state.isAir() && !state.isPathfindable(PathComputationType.LAND)) {
                        break;
                    }
                }
            }
        } else {
            while (mob.canStandOnFluid(state.getFluidState())) {
                state = this.state(x, ++y, z);
            }
            y--;
        }
        if (!this.canStartAt(this.mobX, y, this.mobZ)) {
            final AABB box = mob.getBoundingBox();
            final int minX = Mth.floor(box.minX);
            final int minZ = Mth.floor(box.minZ);
            final int maxX = Mth.floor(box.maxX);
            final int maxZ = Mth.floor(box.maxZ);
            if (this.canStartAt(minX, y, minZ)) {
                return this.startNode(minX, y, minZ);
            }
            if (this.canStartAt(minX, y, maxZ)) {
                return this.startNode(minX, y, maxZ);
            }
            if (this.canStartAt(maxX, y, minZ)) {
                return this.startNode(maxX, y, minZ);
            }
            if (this.canStartAt(maxX, y, maxZ)) {
                return this.startNode(maxX, y, maxZ);
            }
        }
        return this.startNode(this.mobX, y, this.mobZ);
    }

    private boolean canStartAt(final int x, final int y, final int z) {
        final int type = this.type(x, y, z);
        return type != OPEN && this.malus(type) >= 0.0F;
    }

    private int startNode(final int x, final int y, final int z) {
        final int type = this.type(x, y, z);
        final int node = this.node(x, y, z);
        this.nodeType[node] = (byte)type;
        this.nodeMalus[node] = this.malus(type);
        return node;
    }

    private int neighbors(final int from, final int x, final int y, final int z) {
        final int above = this.type(x, y + 1, z);
        final int here = this.type(x, y, z);
        final int up = this.malus(above) >= 0.0F && here != STICKY_HONEY ? this.stepUp : 0;
        final double floor = this.floor(x, y, z);
        final boolean anyway = this.nodeMalus[from] < 0.0F;
        final int[] around = this.around;
        final int[] found = this.neighbors;
        int count = 0;
        for (final int side : ORDER) {
            final int next = this.accepted(x + STEP_X[side], y, z + STEP_Z[side], up, floor, side, here);
            around[side] = next;
            if (next >= 0 && !this.nodeClosed[next] && (this.nodeMalus[next] >= 0.0F || anyway)) {
                found[count++] = next;
            }
        }
        for (final int side : ORDER) {
            final int other = CLOCKWISE[side];
            if (this.isCornerFree(y, around[side], around[other])) {
                final int next = this.accepted(x + STEP_X[side] + STEP_X[other], y, z + STEP_Z[side] + STEP_Z[other], up, floor, side, here);
                if (next >= 0 && !this.nodeClosed[next] && this.nodeType[next] != WALKABLE_DOOR && this.nodeMalus[next] >= 0.0F) {
                    found[count++] = next;
                }
            }
        }
        return count;
    }

    private boolean isCornerFree(final int y, final int a, final int b) {
        if (a < 0 || b < 0 || this.nodeY[a] > y || this.nodeY[b] > y || this.nodeType[a] == WALKABLE_DOOR || this.nodeType[b] == WALKABLE_DOOR) {
            return false;
        }
        final boolean posts = this.nodeType[a] == FENCE && this.nodeType[b] == FENCE && this.boxWidth < 0.5;
        return (this.nodeY[b] < y || this.nodeMalus[b] >= 0.0F || posts) && (this.nodeY[a] < y || this.nodeMalus[a] >= 0.0F || posts);
    }

    private static boolean hasGaps(final int type) {
        return type == FENCE || type == DOOR_WOOD_CLOSED || type == DOOR_IRON_CLOSED;
    }

    /** {@code findAcceptedNode}, -1 for null. */
    private int accepted(final int x, final int y, final int z, final int up, final double fromFloor, final int side, final int fromType) {
        if (this.floor(x, y, z) - fromFloor > this.jumpHeight) {
            return -1;
        }
        final int type = this.type(x, y, z);
        final float malus = this.malus(type);
        int node = -1;
        if (malus >= 0.0F) {
            node = this.node(x, y, z, type, malus);
        }
        if (node >= 0 && hasGaps(fromType) && this.nodeMalus[node] >= 0.0F && !this.isReachable(node)) {
            node = -1;
        }
        if (type == WALKABLE) {
            return node;
        }
        if ((node < 0 || this.nodeMalus[node] < 0.0F) && up > 0 && (type != FENCE || this.canWalkOverFences) && type != UNPASSABLE_RAIL && type != TRAPDOOR && type != POWDER_SNOW) {
            return this.above(x, y, z, up, fromFloor, side, fromType);
        } else if (type == WATER && !this.canFloat) {
            return this.belowWater(x, y, z, node);
        } else if (type == OPEN) {
            return this.ground(x, y, z);
        } else if (hasGaps(type) && node < 0) {
            node = this.node(x, y, z);
            this.nodeClosed[node] = true;
            this.nodeType[node] = (byte)type;
            this.nodeMalus[node] = TYPES[type].getMalus();
        }
        return node;
    }

    /** {@code tryJumpOn} */
    private int above(final int x, final int y, final int z, final int up, final double fromFloor, final int side, final int fromType) {
        final int node = this.accepted(x, y + 1, z, up - 1, fromFloor, side, fromType);
        if (node < 0 || this.boxWidth >= 1.0F || this.nodeType[node] != OPEN && this.nodeType[node] != WALKABLE) {
            return node;
        }
        final double centerX = x - STEP_X[side] + 0.5;
        final double centerZ = z - STEP_Z[side] + 0.5;
        final double half = this.boxWidth / 2.0;
        final AABB box = new AABB(
            centerX - half,
            this.floor(x - STEP_X[side], y + 1, z - STEP_Z[side]) + 0.001,
            centerZ - half,
            centerX + half,
            this.mob.getBbHeight() + this.floor(this.nodeX[node], this.nodeY[node], this.nodeZ[node]) - 0.002,
            centerZ + half
        );
        return this.collides(box) ? -1 : node;
    }

    /** {@code tryFindFirstNonWaterBelow} */
    private int belowWater(final int x, int y, final int z, int node) {
        final int top = y;
        while (--y > this.minY) {
            final int type = this.type(x, y, z);
            if (type != WATER) {
                return node;
            }
            // in very deep water Node.createHash finds the node 256 blocks above
            final boolean again = top - y >= 256 && this.nodes[this.cell(x, y + 256, z)] >= 0;
            node = this.node(x, again ? y + 256 : y, z, type, this.malus(type));
        }
        return node;
    }

    /** {@code tryFindFirstGroundNodeBelow} */
    private int ground(final int x, final int y, final int z) {
        for (int below = y - 1; below >= this.minY; --below) {
            if (y - below > this.maxFall) {
                return this.blocked(x, below, z);
            }
            final int type = this.type(x, below, z);
            if (type != OPEN) {
                final float malus = this.malus(type);
                return malus >= 0.0F ? this.node(x, below, z, type, malus) : this.blocked(x, below, z);
            }
        }
        return this.blocked(x, y, z);
    }

    private int blocked(final int x, final int y, final int z) {
        final int node = this.node(x, y, z);
        this.nodeType[node] = (byte)BLOCKED;
        this.nodeMalus[node] = -1.0F;
        return node;
    }

    /** {@code canReachWithoutCollision} */
    private boolean isReachable(final int node) {
        AABB box = this.mob.getBoundingBox();
        Vec3 way = new Vec3(
            this.nodeX[node] - this.mob.getX() + box.getXsize() / 2.0,
            this.nodeY[node] - this.mob.getY() + box.getYsize() / 2.0,
            this.nodeZ[node] - this.mob.getZ() + box.getZsize() / 2.0
        );
        final int steps = Mth.ceil(way.length() / box.getSize());
        way = way.scale(1.0F / steps);
        for (int i = 1; i <= steps; ++i) {
            box = box.move(way);
            if (this.collides(box)) {
                return false;
            }
        }
        return true;
    }

    private boolean collides(final AABB box) {
        final int answer = this.collidesWithCubes(box);
        if (answer >= 0) {
            if (Weft.VERIFY) {
                Verify.check("path.collision", this.region.noCollision(this.mob, box) == (answer == 0), () -> this.mob + " " + box);
            }
            return answer != 0;
        }
        if (this.collisions.containsKey(box)) {
            return this.collisions.getBoolean(box);
        }
        final boolean collides = !this.region.noCollision(this.mob, box);
        this.collisions.put(box, collides);
        return collides;
    }

    /** {@code CollisionGetter.noCollision} if there are only full blocks and blocks without a shape: 1 if one is in the way, 0 if none is. Otherwise -1. */
    private int collidesWithCubes(final AABB box) {
        if (!this.plainShapes || this.nearBorder) {
            return -1;
        }
        final int minX = Mth.floor(box.minX - 1.0E-7);
        final int minY = Mth.floor(box.minY - 1.0E-7);
        final int minZ = Mth.floor(box.minZ - 1.0E-7);
        final int maxX = Mth.floor(box.maxX + 1.0E-7);
        final int maxY = Mth.floor(box.maxY + 1.0E-7);
        final int maxZ = Mth.floor(box.maxZ + 1.0E-7);
        // shapes that leave their block, or are not the same for everybody
        boolean special = false;
        for (int x = minX - 1 >> 4; x <= maxX + 1 >> 4; ++x) {
            for (int z = minZ - 1 >> 4; z <= maxZ + 1 >> 4; ++z) {
                for (int y = minY - 1 >> 4; y <= maxY + 1 >> 4; ++y) {
                    final int section = this.sectionAt(x, y, z);
                    if (this.sections[section] == null) {
                        return -1;
                    }
                    special |= this.sectionSpecial[section];
                }
            }
        }
        if (special) {
            for (int y = minY - 1; y <= maxY + 1; ++y) {
                for (int z = minZ - 1; z <= maxZ + 1; ++z) {
                    for (int x = minX - 1; x <= maxX + 1; ++x) {
                        if (CollisionUtil.isSpecialCollidingBlock(this.stateIfLoaded(x, y, z))) {
                            return -1;
                        }
                    }
                }
            }
        }
        boolean collides = false;
        for (int y = minY; y <= maxY; ++y) {
            for (int z = minZ; z <= maxZ; ++z) {
                for (int x = minX; x <= maxX; ++x) {
                    final BlockState state = this.stateIfLoaded(x, y, z);
                    if (state.moonrise$emptyCollisionShape()) {
                        if (state.isAir() || ClassInfo.isVanilla(state.getBlock().getClass())) {
                            continue;
                        }
                        return -1; // a block of a plugin can have a shape for some entities only
                    }
                    if (!state.weft$fullCube) {
                        return -1;
                    }
                    // how far it reaches into the block; if it is not clear whether that is anything, Paper has to say
                    final double depth = Math.min(Math.min(Math.min(box.maxX - x, x + 1.0 - box.minX), Math.min(box.maxZ - z, z + 1.0 - box.minZ)), Math.min(box.maxY - y, y + 1.0 - box.minY));
                    if (depth > 1.0E-5) {
                        collides = true;
                    } else if (depth > 0.0) {
                        return -1;
                    }
                }
            }
        }
        return collides ? 1 : 0;
    }

    private float malus(final int type) {
        final float malus = this.malus[type];
        return malus == malus ? malus : (this.malus[type] = this.mob.getPathfindingMalus(TYPES[type]));
    }

    // ---- SwimNodeEvaluator

    private int swimNeighbors(final int x, final int y, final int z) {
        final int[] around = this.around;
        final int[] found = this.neighbors;
        int count = 0;
        final int below = this.swimsTo(x, y - 1, z);
        if (below >= 0 && !this.nodeClosed[below]) {
            found[count++] = below;
        }
        final int above = this.swimsTo(x, y + 1, z);
        if (above >= 0 && !this.nodeClosed[above]) {
            found[count++] = above;
        }
        for (final int side : SIDES) {
            final int next = around[side] = this.swimsTo(x + STEP_X[side], y, z + STEP_Z[side]);
            if (next >= 0 && !this.nodeClosed[next]) {
                found[count++] = next;
            }
        }
        for (final int side : ORDER) {
            final int other = CLOCKWISE[side];
            if (around[side] >= 0 && this.nodeMalus[around[side]] >= 0.0F && around[other] >= 0 && this.nodeMalus[around[other]] >= 0.0F) {
                final int next = this.swimsTo(x + STEP_X[side] + STEP_X[other], y, z + STEP_Z[side] + STEP_Z[other]);
                if (next >= 0 && !this.nodeClosed[next]) {
                    found[count++] = next;
                }
            }
        }
        return count;
    }

    /** {@code findAcceptedNode}, -1 for null. */
    private int swimsTo(final int x, final int y, final int z) {
        final int cell = this.cell(x, y, z);
        int type = this.types[cell];
        if (type < 0) {
            this.types[cell] = (byte)(type = this.typeInWater(x, y, z));
        }
        if (type != WATER && (type != BREACH || !this.breaches)) {
            return -1;
        }
        final float malus = this.malus(type);
        if (malus < 0.0F) {
            return -1;
        }
        final int node = this.node(x, y, z, type, malus);
        if (this.state(x, y, z).getFluidState().isEmpty()) {
            this.nodeMalus[node] += 8.0F; // every time
        }
        return node;
    }

    private int typeInWater(final int x, final int y, final int z) {
        BlockState state = null;
        for (int i = x; i < x + this.width; ++i) {
            for (int j = y; j < y + this.height; ++j) {
                for (int k = z; k < z + this.width; ++k) {
                    final BlockState next = this.state(i, j, k);
                    if (next == state) {
                        continue; // water like the last one
                    }
                    state = next;
                    final FluidState fluid = state.getFluidState();
                    if (fluid.isEmpty() && state.isPathfindable(PathComputationType.WATER) && state.isAir()) {
                        return BREACH;
                    }
                    if (!fluid.is(FluidTags.WATER)) {
                        return BLOCKED;
                    }
                }
            }
        }
        return state.isPathfindable(PathComputationType.WATER) ? WATER : BLOCKED;
    }

    // ---- places

    /** Where the place is in the table, entered if it is new. Stays there until a new one is entered. */
    private int cell(final int x, final int y, final int z) {
        final int key = this.generation << 28 | (y & 0xFFF) << 16 | (z & 0xFF) << 8 | x & 0xFF;
        final int[] keys = this.keys;
        final int mask = keys.length - 1;
        int cell = x + z * ROW + y * STOREY & mask;
        for (int found; (found = keys[cell]) != key; cell = cell + 1 & mask) {
            if (found >>> 28 != this.generation) {
                if (this.cells << 1 >= keys.length) {
                    this.moreCells();
                    return this.cell(x, y, z);
                }
                ++this.cells;
                keys[cell] = key;
                this.types[cell] = -1;
                this.nodes[cell] = -1;
                this.floors[cell] = Double.NaN;
                break;
            }
        }
        return cell;
    }

    private void moreCells() {
        final int[] keys = this.keys;
        final byte[] types = this.types;
        final int[] nodes = this.nodes;
        final double[] floors = this.floors;
        final int size = 2 * keys.length;
        this.keys = new int[size];
        this.types = new byte[size];
        this.nodes = new int[size];
        this.floors = new double[size];
        for (int old = 0; old < keys.length; ++old) {
            final int key = keys[old];
            if (key >>> 28 != this.generation) {
                continue;
            }
            // the key does not have the whole position, so the hash is a different one: put it in where the search from the position begins
            final int x = near(key & 0xFF, this.mobX, 0xFF);
            final int z = near(key >> 8 & 0xFF, this.mobZ, 0xFF);
            final int y = near(key >> 16 & 0xFFF, this.mobY, 0xFFF);
            int cell = x + z * ROW + y * STOREY & size - 1;
            while (this.keys[cell] != 0) {
                cell = cell + 1 & size - 1;
            }
            this.keys[cell] = key;
            this.types[cell] = types[old];
            this.nodes[cell] = nodes[old];
            this.floors[cell] = floors[old];
        }
    }

    /** The number closest to another one whose lowest bits are known. */
    private static int near(final int low, final int other, final int mask) {
        final int half = mask + 1 >> 1;
        return other - half + (low - (other - half) & mask);
    }

    private int node(final int x, final int y, final int z) {
        final int cell = this.cell(x, y, z);
        final int known = this.nodes[cell];
        if (known >= 0) {
            return known;
        }
        final int node = this.nodeCount++;
        if (node == this.nodeX.length) {
            this.moreNodes();
        }
        this.nodes[cell] = node;
        this.nodeX[node] = x;
        this.nodeY[node] = y;
        this.nodeZ[node] = z;
        this.nodeG[node] = 0.0F;
        this.nodeH[node] = 0.0F;
        this.nodeF[node] = 0.0F;
        this.nodeWalked[node] = 0.0F;
        this.nodeMalus[node] = 0.0F;
        this.nodeFrom[node] = -1;
        this.nodeHeap[node] = -1;
        this.nodeType[node] = (byte)BLOCKED;
        this.nodeClosed[node] = false;
        return node;
    }

    /** {@code getNodeAndUpdateCostToMax} */
    private int node(final int x, final int y, final int z, final int type, final float malus) {
        final int node = this.node(x, y, z);
        this.nodeType[node] = (byte)type;
        this.nodeMalus[node] = Math.max(this.nodeMalus[node], malus);
        return node;
    }

    private void moreNodes() {
        final int size = 2 * this.nodeX.length;
        this.nodeX = Arrays.copyOf(this.nodeX, size);
        this.nodeY = Arrays.copyOf(this.nodeY, size);
        this.nodeZ = Arrays.copyOf(this.nodeZ, size);
        this.nodeG = Arrays.copyOf(this.nodeG, size);
        this.nodeH = Arrays.copyOf(this.nodeH, size);
        this.nodeF = Arrays.copyOf(this.nodeF, size);
        this.nodeWalked = Arrays.copyOf(this.nodeWalked, size);
        this.nodeMalus = Arrays.copyOf(this.nodeMalus, size);
        this.nodeFrom = Arrays.copyOf(this.nodeFrom, size);
        this.nodeHeap = Arrays.copyOf(this.nodeHeap, size);
        this.nodeType = Arrays.copyOf(this.nodeType, size);
        this.nodeClosed = Arrays.copyOf(this.nodeClosed, size);
        this.heap = Arrays.copyOf(this.heap, size);
        this.heapF = Arrays.copyOf(this.heapF, size);
    }

    /** {@code getFloorLevel} */
    private double floor(final int x, final int y, final int z) {
        final int cell = this.cell(x, y, z);
        final double known = this.floors[cell];
        if (known == known) {
            return known;
        }
        final double floor;
        if (this.canFloat && this.state(x, y, z).getFluidState().is(FluidTags.WATER)) {
            floor = y + 0.5;
        } else {
            final BlockState below = this.state(x, y - 1, z);
            if (below.moonrise$emptyCollisionShape()) {
                floor = y - 1 + 0.0;
            } else if (below.weft$fullCube) {
                floor = y - 1 + 1.0;
            } else {
                final VoxelShape shape = below.getCollisionShape(this.region, this.pos.set(x, y - 1, z));
                floor = y - 1 + (shape.isEmpty() ? 0.0 : shape.max(Direction.Axis.Y));
            }
        }
        return this.floors[cell] = floor;
    }

    /** {@code getCachedPathType}: what the place is for this mob. */
    private int type(final int x, final int y, final int z) {
        final int cell = this.cell(x, y, z);
        final int known = this.types[cell];
        if (known >= 0) {
            return known;
        }
        final int type = this.typeOfMob(x, y, z);
        this.types[cell] = (byte)type;
        return type;
    }

    private int typeOfMob(final int x, final int y, final int z) {
        long set = 0L;
        for (int i = 0; i < this.width; ++i) {
            for (int j = 0; j < this.height; ++j) {
                for (int k = 0; k < this.width; ++k) {
                    int type = this.typeOfPlace(x + i, y + j, z + k);
                    if (type == DOOR_WOOD_CLOSED && this.canOpenDoors && this.canPassDoors) {
                        type = WALKABLE_DOOR;
                    }
                    if (type == DOOR_OPEN && !this.canPassDoors) {
                        type = BLOCKED;
                    }
                    if (type == RAIL && this.typeOfPlace(this.mobX, this.mobY, this.mobZ) != RAIL && this.typeOfPlace(this.mobX, this.mobY - 1, this.mobZ) != RAIL) {
                        type = UNPASSABLE_RAIL;
                    }
                    set |= 1L << type;
                }
            }
        }
        if ((set & (1L << FENCE | 1L << UNPASSABLE_RAIL)) != 0L) {
            return (set & 1L << FENCE) != 0L ? FENCE : UNPASSABLE_RAIL;
        }
        int type = BLOCKED;
        float worst = this.malus(BLOCKED);
        for (; set != 0L; set &= set - 1L) {
            final int next = Long.numberOfTrailingZeros(set);
            final float malus = this.malus(next);
            if (malus < 0.0F) {
                return next;
            }
            if (malus >= worst) {
                type = next;
                worst = malus;
            }
        }
        return this.width <= 1 && type != OPEN && worst == 0.0F && this.typeOfPlace(x, y, z) == OPEN ? OPEN : type;
    }

    /** {@code getPathTypeStatic} */
    private int typeOfPlace(final int x, final int y, final int z) {
        final int column = x - this.windowX;
        final int layer = y - this.windowY;
        final int row = z - this.windowZ;
        if (column < 1 || column > SIZE - 2 || layer < 1 || layer > LAYERS - 2 || row < 1 || row > SIZE - 2) {
            return this.askTypeOfPlace(x, y, z);
        }
        final long[] bits = this.bits;
        final int here = layer * LAYER + (row << 2);
        final int below = here - LAYER;
        if ((bits[here + 1] >> column & 1L) == 0L) {
            return (bits[here + 2] >> column & 1L) != 0L ? BLOCKED : this.askTypeOfPlace(x, y, z);
        }
        if ((bits[below + 2] >> column & 1L) == 0L || y <= this.minY) {
            return (bits[below + 1] >> column & 1L) != 0L ? OPEN : this.askTypeOfPlace(x, y, z);
        }
        // an open place on a blocked one: checkNeighbourBlocks
        final int over = here + LAYER;
        final long sides = bits[below - 4] & bits[below + 4] & bits[here - 4] & bits[here + 4] & bits[over - 4] & bits[over + 4];
        final long ends = bits[below] & bits[here] & bits[over];
        if ((~(sides >> column - 1) & 7L | ~(ends >> column - 1) & 5L) == 0L) {
            return WALKABLE;
        }
        return this.askNeighbors(x, y, z);
    }

    private int askTypeOfPlace(final int x, final int y, final int z) {
        final int type = this.ask(x, y, z);
        if (type != OPEN || y < this.minY + 1) {
            return type;
        }
        final int above = ABOVE[this.ask(x, y - 1, z)];
        return above >= 0 ? above : this.askNeighbors(x, y, z);
    }

    private int askNeighbors(final int x, final int y, final int z) {
        final int column = x - this.windowX;
        final int layer = y - this.windowY;
        final int row = z - this.windowZ;
        if (column < 1 || column > SIZE - 2 || layer < 1 || layer > LAYERS - 2 || row < 1 || row > SIZE - 2) {
            return this.askNeighborsOneByOne(x, y, z);
        }
        final int first = (layer - 1) * LAYER + (row - 1 << 2);
        int missing = this.missing(first, column - 1);
        while (missing != 0) {
            final int next = Integer.numberOfTrailingZeros(missing);
            final int lost = this.lost;
            final int type = BESIDE[this.ask(x - 1 + next / 9, y - 1 + next / 3 % 3, z - 1 + next % 3)];
            if (type >= 0) {
                return type;
            }
            // the block may have taken the place of one that is still to come
            missing = (lost == this.lost ? missing : this.missing(first, column - 1)) & -2 << next;
        }
        return WALKABLE;
    }

    /** The blocks around a place that are not known to be harmless, in the order in which Paper asks for them: x, y, z. */
    private int missing(final int first, final int column) {
        final long[] bits = this.bits;
        int harmless = 0;
        for (int j = 0; j < 3; ++j) {
            for (int k = 0; k < 3; ++k) {
                final int three = (int)(bits[first + j * LAYER + (k << 2)] >>> column);
                harmless |= (three & 1 | (three & 2) << 8 | (three & 4) << 16) << j * 3 + k;
            }
        }
        return ~harmless & AROUND;
    }

    private int askNeighborsOneByOne(final int x, final int y, final int z) {
        for (int i = -1; i <= 1; ++i) {
            for (int j = -1; j <= 1; ++j) {
                for (int k = -1; k <= 1; ++k) {
                    if ((i != 0 || k != 0) && !this.isHarmless(x + i, y + j, z + k)) {
                        final int type = BESIDE[this.ask(x + i, y + j, z + k)];
                        if (type >= 0) {
                            return type;
                        }
                    }
                }
            }
        }
        return WALKABLE;
    }

    // ---- blocks

    /** Whether a question for this block would change nothing and find no danger. */
    private boolean isHarmless(final int x, final int y, final int z) {
        final int column = x - this.windowX;
        final int layer = y - this.windowY;
        final int row = z - this.windowZ;
        return ((column | row) & -SIZE | layer & -LAYERS) == 0 && (this.bits[layer * LAYER + (row << 2)] >> column & 1L) != 0L;
    }

    /** {@code PathTypeCache.getOrCompute} */
    private int ask(final int x, final int y, final int z) {
        final long position = BlockPos.asLong(x, y, z);
        final int index = (int)HashCommon.mix(position) & this.cachePositions.length - 1;
        final long old = this.cachePositions[index];
        PathType cached = this.cacheTypes[index];
        if (old != position || cached == null) {
            final BlockState state = this.stateIfLoaded(x, y, z);
            cached = state == null ? PathType.BLOCKED : StateFacts.of(state).pathType();
            if (old != position) {
                this.lose(old);
                this.cachePositions[index] = position;
            }
            this.cacheTypes[index] = cached;
        }
        final int type = cached.ordinal();
        final int column = x - this.windowX;
        final int layer = y - this.windowY;
        final int row = z - this.windowZ;
        if (((column | row) & -SIZE | layer & -LAYERS) == 0) {
            this.usedLayers |= 1 << layer;
            final int here = layer * LAYER + (row << 2);
            final long bit = 1L << column;
            if (BESIDE[type] < 0) {
                this.bits[here] |= bit;
            }
            if (type == OPEN) {
                this.bits[here + 1] |= bit;
            } else if (type == BLOCKED) {
                this.bits[here + 2] |= bit;
            }
        }
        return type;
    }

    private void lose(final long position) {
        final int column = BlockPos.getX(position) - this.windowX;
        final int layer = BlockPos.getY(position) - this.windowY;
        final int row = BlockPos.getZ(position) - this.windowZ;
        if (((column | row) & -SIZE | layer & -LAYERS) == 0) {
            final int here = layer * LAYER + (row << 2);
            final long others = ~(1L << column);
            this.bits[here] &= others;
            this.bits[here + 1] &= others;
            this.bits[here + 2] &= others;
            ++this.lost;
        }
    }

    /** {@code PathNavigationRegion.getBlockState} */
    private BlockState state(final int x, final int y, final int z) {
        final BlockState state = this.stateIfLoaded(x, y, z);
        return state != null ? state : this.level.isOutsideBuildHeight(y) ? AIR : Blocks.VOID_AIR.defaultBlockState();
    }

    /** {@code PathNavigationRegion.getBlockStateIfLoaded} */
    @Nullable
    private BlockState stateIfLoaded(final int x, final int y, final int z) {
        final int sectionX = x >> 4;
        final int sectionY = y >> 4;
        final int sectionZ = z >> 4;
        final int index = this.sectionAt(sectionX, sectionY, sectionZ);
        final PalettedContainer<BlockState> states = this.sections[index];
        return states == null ? null : states == NOTHING ? AIR : states.get((y & 15) << 8 | (z & 15) << 4 | x & 15);
    }

    /** Its place in {@link #sections}. */
    private int sectionAt(final int sectionX, final int sectionY, final int sectionZ) {
        final long key = (long)sectionX << 36 ^ (long)(sectionZ & 0xFFFFFFF) << 8 ^ sectionY & 0xFF; // sections of the world fit into 8 bits
        final int index = sectionX & 3 | (sectionZ & 3) << 2 | (sectionY & 3) << 4;
        if (this.sectionKeys[index] != key) {
            this.sectionKeys[index] = key;
            this.sectionSpecial[index] = false;
            final ChunkAccess chunk = this.region.weft$chunk(sectionX, sectionZ);
            if (chunk == null) {
                this.sections[index] = null;
                return index;
            }
            final LevelChunkSection[] all = chunk.getSections();
            final int number = sectionY - this.level.getMinSectionY();
            if (number < 0 || number >= all.length || all[number].hasOnlyAir()) {
                this.sections[index] = NOTHING;
            } else {
                this.sections[index] = all[number].states;
                this.sectionSpecial[index] = all[number].moonrise$hasSpecialCollidingBlocks();
            }
        }
        return index;
    }

    // ---- BinaryHeap

    private void insert(final int node) {
        final int index = this.heapSize++;
        this.up(index, node, this.nodeF[node]);
    }

    private int pop() {
        final int node = this.heap[0];
        final int last = --this.heapSize;
        if (last > 0) {
            this.down(this.heap[last], this.heapF[last], 0);
        }
        this.nodeHeap[node] = -1;
        return node;
    }

    private void changeCost(final int node, final float cost) {
        final float before = this.nodeF[node];
        this.nodeF[node] = cost;
        if (cost < before) {
            this.up(this.nodeHeap[node], node, cost);
        } else {
            this.down(node, cost, this.nodeHeap[node]);
        }
    }

    private void up(int index, final int node, final float f) {
        final int[] heap = this.heap;
        final float[] heapF = this.heapF;
        while (index > 0) {
            final int parent = index - 1 >> 1;
            final float parentF = heapF[parent];
            if (!(f < parentF)) {
                break;
            }
            final int other = heap[parent];
            heap[index] = other;
            heapF[index] = parentF;
            this.nodeHeap[other] = index;
            index = parent;
        }
        heap[index] = node;
        heapF[index] = f;
        this.nodeHeap[node] = index;
    }

    private void down(final int node, final float f, int index) {
        final int[] heap = this.heap;
        final float[] heapF = this.heapF;
        final int size = this.heapSize;
        while (true) {
            int child = 1 + (index << 1);
            if (child >= size) {
                break;
            }
            float childF = heapF[child];
            final float otherF = child + 1 >= size ? Float.POSITIVE_INFINITY : heapF[child + 1];
            if (!(childF < otherF)) {
                ++child;
                childF = otherF;
            }
            if (!(childF < f)) {
                break;
            }
            final int other = heap[child];
            heap[index] = other;
            heapF[index] = childF;
            this.nodeHeap[other] = index;
            index = child;
        }
        heap[index] = node;
        heapF[index] = f;
        this.nodeHeap[node] = index;
    }
}

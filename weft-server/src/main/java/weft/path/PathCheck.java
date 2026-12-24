package weft.path;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import net.minecraft.world.level.pathfinder.SwimNodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import weft.Verify;
import weft.Weft;
import weft.area.Areas;

/** Runs {@link PathSearch} and Paper's search from the same state and compares the paths, node by node, and what is left in the {@link PathTypeCache}. */
public final class PathCheck {

    /** {@code -Dweft.pathbench=true}: both searches, one after the other in changing order. The time of the first one counts, the second finds everything in the processor's cache. */
    private static final boolean BENCH = Boolean.getBoolean("weft.pathbench");
    /** {@code -Dweft.pathstress=n}: also n searches with other targets, ranges and abilities for every real one. The game does not see them, but they ask the cache. */
    private static final int STRESS = Integer.getInteger("weft.pathstress", 0);
    public static final boolean ON = Weft.VERIFY || BENCH || STRESS != 0;

    /** {@code PathFinder.findPath} without the region and the mob. */
    @FunctionalInterface
    public interface Search {
        @Nullable
        Path find(Set<BlockPos> targets, float maxRange, int accuracy, float depth);
    }

    private static void stress(final Mob mob, final NodeEvaluator evaluator, final Search search, final Search original) {
        final boolean floats = evaluator.canFloat();
        final boolean opens = evaluator.canOpenDoors();
        final boolean passes = evaluator.canPassDoors();
        final boolean climbs = evaluator.canWalkOverFences();
        final Random random = new Random(++stressed);
        for (int i = 0; i < STRESS; ++i) {
            final Set<BlockPos> targets = new HashSet<>();
            for (int j = random.nextInt(4) == 0 ? 1 + random.nextInt(6) : 1; j > 0; --j) {
                final int far = 2 + random.nextInt(random.nextInt(4) == 0 ? 250 : 40);
                targets.add(mob.blockPosition().offset(random.nextInt(2 * far) - far, random.nextInt(9) - 4, random.nextInt(2 * far) - far));
            }
            evaluator.setCanFloat(random.nextBoolean());
            evaluator.setCanOpenDoors(random.nextBoolean());
            evaluator.setCanPassDoors(random.nextBoolean());
            evaluator.setCanWalkOverFences(random.nextInt(4) == 0);
            final float range = 8.0F + random.nextInt(56);
            final int accuracy = random.nextInt(3);
            final float depth = random.nextInt(8) == 0 ? 0.05F : 1.0F;
            if (!PathSearch.tellsNodesApart(mob, targets, range)) {
                continue;
            }
            compare(mob, evaluator, () -> search.find(targets, range, accuracy, depth), () -> original.find(targets, range, accuracy, depth));
        }
        if (stressed % 200 == 0) {
            org.slf4j.LoggerFactory.getLogger(PathCheck.class).info("[weft-pathstress] {} real searches with {} more for each: {}", stressed, STRESS, Verify.json());
        }
        evaluator.setCanFloat(floats);
        evaluator.setCanOpenDoors(opens);
        evaluator.setCanPassDoors(passes);
        evaluator.setCanWalkOverFences(climbs);
    }

    private static long stressed;

    private static final Class<?> TIMED = Boolean.getBoolean("weft.pathbench.swim") ? SwimNodeEvaluator.class : WalkNodeEvaluator.class;

    private static long random = 1L;
    private static final long[] NANOS = new long[4];
    private static final long[] COUNT = new long[4];

    private PathCheck() {
    }

    @Nullable
    public static Path run(final Mob mob, final NodeEvaluator evaluator, final Set<BlockPos> targets, final float maxRange, final int accuracy, final float depth, final Search search, final Search original) {
        if (STRESS != 0) {
            stress(mob, evaluator, search, original);
        }
        return compare(mob, evaluator, () -> search.find(targets, maxRange, accuracy, depth), () -> original.find(targets, maxRange, accuracy, depth));
    }

    @Nullable
    private static Path compare(final Mob mob, final NodeEvaluator evaluator, final Supplier<Path> search, final Supplier<Path> original) {
        final PathTypeCache cache = ((ServerLevel)mob.level()).getPathTypeCache();
        final long[] positions = cache.weft$positions().clone();
        final PathType[] types = cache.weft$types().clone();
        random = random * 6364136223846793005L + 1442695040888963407L;
        final boolean searchFirst = !BENCH || random < 0L;
        final long start = System.nanoTime();
        final Path first = (searchFirst ? search : original).get();
        final long middle = System.nanoTime();
        final long[] positionsAfter = cache.weft$positions().clone();
        final PathType[] typesAfter = cache.weft$types().clone();
        System.arraycopy(positions, 0, cache.weft$positions(), 0, positions.length);
        System.arraycopy(types, 0, cache.weft$types(), 0, types.length);
        final long again = System.nanoTime();
        final Path second = (searchFirst ? original : search).get();
        final long end = System.nanoTime();
        if (BENCH && evaluator.getClass() == TIMED) {
            add(searchFirst ? 0 : 1, middle - start);
            add(searchFirst ? 3 : 2, end - again);
        }
        Verify.check(evaluator.getClass() == SwimNodeEvaluator.class ? "path.swim" : "path.search", difference(first, second) == null, () -> mob + ": " + difference(first, second));
        final String left = left(positions, types, positionsAfter, typesAfter, cache.weft$positions(), cache.weft$types());
        Verify.check("path.cache", left == null, () -> mob + ": " + left);
        return second;
    }

    /**
     * What is different in the cache after the two searches. With areas a thread that writes a block clears its type in the caches of all threads (see WorkerPathTypes), also
     * while two searches are compared here, for a block of its own area that this thread has asked for in an earlier tick. A search never writes null, so that can be told
     * apart from a question that only one of the searches has asked: there the type was missing before, for the same position.
     */
    @Nullable
    private static String left(final long[] positions, final PathType[] types, final long[] positionsA, final PathType[] typesA, final long[] positionsB, final PathType[] typesB) {
        for (int i = 0; i < positions.length; ++i) {
            final PathType a = typesA[i];
            final PathType b = typesB[i];
            if (positionsA[i] == positionsB[i] && (a == b || (a == null || b == null) && !(types[i] == null && positions[i] == positionsA[i]) && Areas.ENABLED)) {
                continue;
            }
            return "place " + i + ": " + BlockPos.of(positionsA[i]).toShortString() + " " + a + " but " + BlockPos.of(positionsB[i]).toShortString() + " " + b
                + ", before " + BlockPos.of(positions[i]).toShortString() + " " + types[i];
        }
        return null;
    }

    private static void add(final int what, final long nanos) {
        NANOS[what] += nanos;
        if (++COUNT[what] % 500 == 0 && what == 0) {
            org.slf4j.LoggerFactory.getLogger(PathCheck.class).info(String.format(Locale.ROOT, "[weft-pathbench] us per search: first %.2f, Paper's %.2f; when the other one has just run %.2f and %.2f (%d searches) %s",
                NANOS[0] / 1e3 / COUNT[0], NANOS[1] / 1e3 / Math.max(1, COUNT[1]), NANOS[2] / 1e3 / Math.max(1, COUNT[2]), NANOS[3] / 1e3 / Math.max(1, COUNT[3]), COUNT[0] + COUNT[1], Verify.json()));
            Arrays.fill(NANOS, 0L);
            Arrays.fill(COUNT, 0L);
        }
    }

    @Nullable
    private static String difference(@Nullable final Path a, @Nullable final Path b) {
        if (a == null || b == null) {
            return a == b ? null : a + " but " + b;
        }
        if (a.getNodeCount() != b.getNodeCount() || !a.getTarget().equals(b.getTarget()) || a.canReach() != b.canReach() || a.getDistToTarget() != b.getDistToTarget()) {
            return a + " but " + b;
        }
        for (int i = 0; i < a.getNodeCount(); ++i) {
            final Node x = a.getNode(i);
            final Node y = b.getNode(i);
            if (!x.equals(y) || x.g != y.g || x.h != y.h || x.f != y.f || x.heapIdx != y.heapIdx || x.closed != y.closed || x.walkedDistance != y.walkedDistance || x.costMalus != y.costMalus
                || x.type != y.type || (x.cameFrom == null ? y.cameFrom != null : !x.cameFrom.equals(y.cameFrom))) {
                return "node " + i + ": " + describe(x) + " but " + describe(y);
            }
        }
        return null;
    }

    private static String describe(final Node node) {
        return node + " " + node.type + " g " + node.g + " h " + node.h + " f " + node.f + " heap " + node.heapIdx + " closed " + node.closed + " walked " + node.walkedDistance + " malus " + node.costMalus;
    }
}

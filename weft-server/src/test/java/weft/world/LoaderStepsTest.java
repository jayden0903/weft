package weft.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.util.ParallelSearchRadiusIteration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A model of what the chunk loader knows of the chunks around a player: he walks, and between two steps he gets everything. Both ways have to do the same in the same order. */
class LoaderStepsTest {

    private static final class Model {
        private final int load;
        private final int send;
        private final int tick;
        private final Map<Long, Boolean> stages = new HashMap<>(); // true: ticks
        private final Set<Long> sent = new HashSet<>();
        private int x;
        private int z;

        Model(final int load, final int send, final int tick) {
            this.load = load;
            this.send = send;
            this.tick = tick;
        }

        private boolean isNear(final long chunk, final int distance) {
            return Math.max(Math.abs(CoordinateUtils.getChunkX(chunk) - this.x), Math.abs(CoordinateUtils.getChunkZ(chunk) - this.z)) <= distance;
        }

        /** What the three area maps do, and then the loop over these places. */
        List<String> go(final int toX, final int toZ, final long[] places) {
            final List<String> done = new ArrayList<>();
            this.x = toX;
            this.z = toZ;
            this.sent.removeIf(chunk -> !this.isNear(chunk, this.send + 1));
            this.stages.keySet().removeIf(chunk -> !this.isNear(chunk, this.load + 1));
            this.stages.replaceAll((chunk, ticks) -> ticks && this.isNear(chunk, this.tick));
            for (final long place : places) {
                final int dx = CoordinateUtils.getChunkX(place);
                final int dz = CoordinateUtils.getChunkZ(place);
                final long chunk = CoordinateUtils.getChunkKey(toX + dx, toZ + dz);
                final boolean shown = LoaderSteps.isShown(dx, dz, this.send);
                if (!shown && this.sent.remove(chunk)) {
                    done.add("hide " + dx + " " + dz);
                }
                final Boolean ticks = this.stages.get(chunk);
                if (ticks == null) {
                    done.add("load " + dx + " " + dz);
                    continue;
                }
                if (shown && !this.sent.contains(chunk)) {
                    done.add("send " + dx + " " + dz);
                }
                if (!ticks && this.isNear(chunk, this.tick)) {
                    done.add("tick " + dx + " " + dz);
                }
            }
            return done;
        }

        void complete() {
            for (final long place : ParallelSearchRadiusIteration.getSearchIteration(this.load + 1)) {
                final int dx = CoordinateUtils.getChunkX(place);
                final int dz = CoordinateUtils.getChunkZ(place);
                final long chunk = CoordinateUtils.getChunkKey(this.x + dx, this.z + dz);
                this.stages.put(chunk, this.isNear(chunk, this.tick));
                if (LoaderSteps.isShown(dx, dz, this.send)) {
                    this.sent.add(chunk);
                }
            }
        }
    }

    @Test
    void sameAsAllChunks() {
        final Random random = new Random(21L);
        int most = 0;
        for (final int[] distances : new int[][] {{11, 10, 10}, {11, 10, 4}, {3, 2, 2}, {33, 32, 32}, {9, 5, 8}, {17, 16, 6}, {11, 0, 0}}) {
            final Model paper = new Model(distances[0], distances[1], distances[2]);
            final Model steps = new Model(distances[0], distances[1], distances[2]);
            final long[] all = ParallelSearchRadiusIteration.getSearchIteration(distances[0] + 1);
            assertEquals(paper.go(0, 0, all), steps.go(0, 0, all));
            for (int i = 0; i < 60; ++i) {
                paper.complete();
                steps.complete();
                final int dx = random.nextInt(3) - 1;
                final int dz = random.nextInt(3) - 1;
                final long[] some = LoaderSteps.of(distances[0], distances[1], distances[2], dx, dz);
                assertEquals(paper.go(paper.x + dx, paper.z + dz, all), steps.go(steps.x + dx, steps.z + dz, some));
                assertEquals(paper.stages, steps.stages);
                assertEquals(paper.sent, steps.sent);
                if (distances[0] == 11 && distances[1] == 10) {
                    most = Math.max(most, some.length);
                }
            }
        }
        assertTrue(most < 200, "of 625 places " + most + " are left");
        System.out.println("at most " + most + " of 625 places");
    }

    @Test
    void whatIsAStep() {
        assertTrue(LoaderSteps.isStep(1, -1) && LoaderSteps.isStep(0, 0));
        assertTrue(!LoaderSteps.isStep(2, 0) && !LoaderSteps.isStep(0, -2) && !LoaderSteps.isStep(Integer.MIN_VALUE, 0));
    }
}

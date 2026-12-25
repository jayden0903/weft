package weft.team;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.area.Area;
import weft.entity.Unsafely;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The order of the second halves of players while the main thread runs block entities, against looking at every pair. */
class PlayerPlanTest {

    /** They have no health here, so those who only reach the same air keep their order as well. */
    static {
        System.setProperty("weft.team.playersAir", "false");
    }

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final class Players extends Round {

        private final Entity[] players;
        private final BlocksNear near;
        private final boolean[] alsoHeld;

        private Players(final Entity[] players, final BlocksNear near, final boolean[] alsoHeld) {
            this.players = players;
            this.near = near;
            this.alsoHeld = alsoHeld;
        }

        @Override
        boolean isOfPlayers() {
            return true;
        }

        @Override
        int size() {
            return this.players.length;
        }

        @Override
        Entity at(final int place) {
            return this.players[place];
        }

        @Override
        void turn(final Entity entity) {
        }

        @Override
        long seed(final Area area) {
            return 0L;
        }

        @Override
        Runnable before() {
            return this.near == null ? null : () -> { };
        }

        @Override
        boolean isHeld(final int place, final double[] boxes) {
            return this.alsoHeld[place] || this.near.meets(boxes, place);
        }
    }

    /** For the plan only where it is counts, and this kind of entity needs nothing else. */
    private static Entity player(final SplittableRandom random, final double wide) throws ReflectiveOperationException {
        final Entity player = Unsafely.allocate(ItemEntity.class);
        final Vec3 at = new Vec3(random.nextDouble(-wide, wide), 64.0 + random.nextInt(3), random.nextDouble(-wide, wide));
        Unsafely.set(Entity.class, "position", player, at);
        Unsafely.set(Entity.class, "bb", player, new AABB(at.x - 0.3, at.y, at.z - 0.3, at.x + 0.3, at.y + 1.8, at.z + 0.3));
        Unsafely.set(Entity.class, "deltaMovement", player, random.nextInt(10) == 0 ? new Vec3(random.nextDouble(-2.0, 2.0), 0.0, random.nextDouble(-2.0, 2.0)) : Vec3.ZERO);
        return player;
    }

    @Test
    void blockEntitiesComeBeforeWhoeverTheyCanTouch() throws ReflectiveOperationException {
        final SplittableRandom random = new SplittableRandom(4L);
        final PlayerPlan plan = new PlayerPlan();
        int heldInAll = 0;
        int followedHeld = 0;
        int beganBeside = 0;
        int longRows = 0;
        for (int round = 0; round < 400; ++round) {
            final int size = random.nextInt(1, 130);
            final double wide = random.nextDouble(3.0, 80.0);
            final Entity[] players = new Entity[size];
            final boolean[] alsoHeld = new boolean[size];
            for (int i = 0; i < size; ++i) {
                players[i] = player(random, wide);
                alsoHeld[i] = random.nextInt(40) == 0;
            }
            final boolean holds = random.nextInt(5) != 0;
            final List<BlockPos> blocks = new ArrayList<>();
            final BlocksNear near = new BlocksNear();
            for (int i = random.nextInt(6); i > 0; --i) {
                final BlockPos pos = BlockPos.containing(random.nextDouble(-wide, wide), 64.0, random.nextDouble(-wide, wide));
                blocks.add(pos);
                near.add(pos, 3.0);
            }
            final int threads = random.nextInt(1, 9);
            plan.prepare(new Players(players, holds ? near : null, alsoHeld), size, threads, random.nextDouble());
            for (int piece = 0; piece < plan.looks(); ++piece) {
                plan.look(piece);
            }
            final Member member = new Member(random.nextInt(threads)); // whoever comes first
            plan.enter(member);
            for (int piece = plan.pieceCount - 1; piece >= 0; --piece) {
                plan.use(piece);
            }
            plan.link(member, threads);

            // whoever waits for nobody is in the share of one thread, or at the front of a long row that anybody takes
            final int[] shares = new int[size];
            final Member.Ints first = plan.first(threads);
            for (int i = 0; i < first.size; ++i) {
                ++shares[first.values[i]];
                assertTrue(i == 0 || !plan.isBefore(first.values[i], first.values[i - 1]), "a longer row comes later");
            }
            longRows += first.size;
            for (int i = 0; i < plan.ends[threads - 1]; ++i) {
                ++shares[plan.run[i]];
            }
            final Member.Ints ready = new Member.Ints();
            for (int i = 0; i < size; ++i) {
                assertEquals(plan.waits[i] == 0 ? 1 : 0, shares[i]);
                if (shares[i] != 0) {
                    ready.add(i);
                }
            }

            final Member.Ints held = plan.held();
            final boolean[] isHeld = new boolean[size];
            for (int i = 0; i < (holds ? held.size : 0); ++i) {
                isHeld[held.values[i]] = true;
            }
            heldInAll += holds ? held.size : 0;
            for (int i = 0; i < size && holds; ++i) {
                final AABB body = players[i].getBoundingBox().inflate(1.0); // what he picks things up from
                assertTrue(isHeld[i] || !alsoHeld[i] && blocks.stream().noneMatch(pos -> new AABB(pos).inflate(3.0).intersects(body)), "nobody holds " + i);
            }

            // the turns in any order that the plan allows, and the end of the block entities at any moment
            final int[] at = new int[size];
            Arrays.fill(at, -1);
            boolean before = holds;
            for (int time = 0, over = 0; over < size; ++time) {
                if (before && (ready.size == 0 || random.nextInt(size) == 0)) {
                    before = false;
                    for (int i = 0; i < held.size; ++i) {
                        if (--plan.waits[held.values[i]] == 0) {
                            ready.add(held.values[i]);
                        }
                    }
                    continue;
                }
                assertTrue(ready.size > 0, "nobody can begin");
                final int index = random.nextInt(ready.size);
                final int turn = ready.values[index];
                ready.values[index] = ready.values[--ready.size];
                assertEquals(-1, at[turn]);
                assertFalse(before && isHeld[turn], "a block entity could touch him");
                beganBeside += before ? 1 : 0;
                at[turn] = time;
                ++over;
                for (int node = plan.followers[turn]; node != -1; node = plan.nextFollower(node)) {
                    if (--plan.waits[plan.followerTurn(node)] == 0) {
                        ready.add(plan.followerTurn(node));
                        followedHeld += isHeld[turn] ? 1 : 0;
                    }
                }
            }
            for (int one = 0; one < size; ++one) {
                for (int other = one + 1; other < size; ++other) {
                    if (players[one].getBoundingBox().inflate(1.0).intersects(players[other].getBoundingBox().inflate(1.0))) {
                        assertTrue(at[one] < at[other], one + " and " + other + " have changed places");
                    }
                }
            }
            plan.release();
        }
        assertTrue(longRows > 100, longRows + " long rows");
        assertTrue(heldInAll > 1_000 && followedHeld > 100 && beganBeside > 1_000, heldInAll + " held, " + followedHeld + " after one of them, " + beganBeside + " beside");
    }

    /** A single turn that had to wait for something says little, one that takes long every time is known soon. */
    @Test
    void whatATurnTakes() {
        assertEquals(5_000, PlayerTurns.cost(0, 5_000));
        assertTrue(PlayerTurns.cost(5_000, 500_000) < 10_000);
        int cost = 5_000;
        for (int i = 0; i < 8; ++i) {
            cost = PlayerTurns.cost(cost, 90_000);
        }
        assertEquals(90_000, cost);
        for (int i = 0; i < 12; ++i) {
            cost = PlayerTurns.cost(cost, 5_000);
        }
        assertEquals(5_000, cost);
    }
}

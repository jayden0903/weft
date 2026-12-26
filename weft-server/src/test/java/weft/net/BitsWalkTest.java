package weft.net;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.MainEpoch;
import weft.entity.ClassInfo;
import weft.entity.Unsafely;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The players whose answer has changed, by number, against Paper's two loops over the players near and the viewers. */
class BitsWalkTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A tracker whose rule is two sets. */
    private static final class Tracker extends TrackedViewers {
        final Entity entity;
        final Set<ServerPlayer> near;
        final Set<ServerPlayer> seenBy;
        final Set<String> done = new HashSet<>();
        int calls;
        int disturbedAt = -1;

        Tracker(final Entity entity, final Set<ServerPlayer> near, final Set<ServerPlayer> seenBy) {
            super(entity);
            this.entity = entity;
            this.near = new ReferenceOpenHashSet<>(near);
            this.seenBy = new ReferenceOpenHashSet<>(seenBy);
        }

        @Override
        public void updatePlayer(final ServerPlayer player) {
            if (this.calls++ == this.disturbedAt) { // a listener
                this.near.clear();
                MainEpoch.countedMob();
            }
            if (player == this.entity) {
                return;
            }
            if (this.near.contains(player) ? this.seenBy.add(player) : this.seenBy.remove(player)) {
                this.done.add((this.near.contains(player) ? "add " : "remove ") + System.identityHashCode(player));
            }
        }

        @Override
        public void removePlayer(final ServerPlayer player) {
            if (this.seenBy.remove(player)) {
                this.done.add("remove " + System.identityHashCode(player));
            }
        }

        /** What Paper does. */
        void loops(final ReferenceList<ServerPlayer> players, final boolean purge) {
            for (final ServerPlayer player : players) {
                this.updatePlayer(player);
            }
            if (purge) {
                for (final ServerPlayer player : new ArrayList<>(this.seenBy)) {
                    if (!players.contains(player)) {
                        this.removePlayer(player);
                    }
                }
            }
        }
    }

    private static ServerPlayer player(final PlayerNumbers numbers) throws ReflectiveOperationException {
        final ServerPlayer player = Unsafely.allocate(ServerPlayer.class);
        Unsafely.set(Entity.class, "weft$classInfo", player, ClassInfo.of(ServerPlayer.class));
        Unsafely.set(ServerPlayer.class, "weft$viewerState", player, new ViewerState());
        player.connection = Unsafely.allocate(ServerGamePacketListenerImpl.class);
        numbers.join(player);
        return player;
    }

    @Test
    void sameAsBothLoops() throws ReflectiveOperationException {
        final Random random = new Random(33L);
        int asked = 0;
        int listed = 0;
        for (int round = 0; round < 3_000; ++round) {
            final PlayerNumbers numbers = new PlayerNumbers();
            final List<ServerPlayer> all = new ArrayList<>();
            for (int i = 0, count = 1 + random.nextInt(150); i < count; ++i) {
                all.add(player(numbers));
            }
            final ReferenceList<ServerPlayer> players = new ReferenceList<>(new ServerPlayer[0]);
            final Set<ServerPlayer> near = new ReferenceOpenHashSet<>(); // all have the same id
            final Set<ServerPlayer> seen = new ReferenceOpenHashSet<>();
            final int changing = 1 + random.nextInt(20);
            for (final ServerPlayer player : all) {
                final boolean sees = random.nextBoolean();
                if (random.nextInt(10) != 0) {
                    players.add(player);
                    if (random.nextInt(changing) == 0 ? !sees : sees) {
                        near.add(player);
                    }
                }
                if (sees && player != all.get(0)) {
                    seen.add(player);
                }
            }
            if (all.size() > 3 && random.nextBoolean()) { // he has left, and nobody has forgotten him yet
                final ServerPlayer gone = all.get(1 + random.nextInt(all.size() - 1));
                numbers.leave(gone);
                players.remove(gone);
                near.remove(gone);
                seen.remove(gone);
            }
            // with a purge the list is news, without it a viewer who is not in the list is none either
            final boolean purge = random.nextBoolean();
            if (!purge) {
                seen.removeIf(player -> !players.contains(player));
            }
            final long[] different = new long[numbers.words()];
            for (final ServerPlayer player : all) {
                final int number = numbers.number(player);
                if (number >= 0 && player != all.get(0) && near.contains(player) != seen.contains(player)) {
                    different[number >> 6] |= 1L << number;
                }
            }
            if (random.nextInt(20) == 0) { // the regular look at everybody
                java.util.Arrays.fill(different, -1L);
            }
            final Tracker expected = new Tracker(all.get(0), near, seen);
            expected.loops(players, purge);
            final Tracker tracker = new Tracker(all.get(0), near, seen);
            assertTrue(tracker.weft$updateChanged(players, numbers, different, purge, MainEpoch.now()));
            assertEquals(expected.seenBy, tracker.seenBy);
            assertEquals(expected.done, tracker.done);
            asked += tracker.calls;
            listed += expected.calls;
        }
        assertTrue(asked * 2 < listed, asked + " of " + listed);
    }

    @Test
    void afterAListenerEverybodyIsAsked() throws ReflectiveOperationException {
        final PlayerNumbers numbers = new PlayerNumbers();
        final ServerPlayer entity = player(numbers);
        final ReferenceList<ServerPlayer> players = new ReferenceList<>(new ServerPlayer[0]);
        final Set<ServerPlayer> near = new ReferenceOpenHashSet<>(); // all have the same id
        final long[] different = new long[numbers.words()];
        for (int i = 0; i < 40; ++i) {
            final ServerPlayer player = player(numbers);
            players.add(player);
            near.add(player);
            different[numbers.number(player) >> 6] |= 1L << numbers.number(player);
        }
        final Tracker tracker = new Tracker(entity, near, Set.of());
        tracker.disturbedAt = 7; // nobody is near any more
        assertFalse(tracker.weft$updateChanged(players, numbers, different, true, MainEpoch.now()));
        assertEquals(8, tracker.calls);
        assertEquals(7, tracker.seenBy.size());
        tracker.loops(players, true);
        assertEquals(Set.of(), tracker.seenBy);
    }
}

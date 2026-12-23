package weft.ai;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.ChunkPos;
import weft.area.Area;
import weft.state.AreaState;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * The navigations of one level that may have to look for a new path when a block changes: those with a path. Paper asks
 * every mob of the level at each change of a collision shape, although most mobs stand around without a path.
 *
 * <p>{@link #collect} returns the same navigations in the same order as Paper's loop over {@code ServerLevel.navigatingMobs}.</p>
 *
 * <p>While several areas tick, each has an index of its own, which gets its part of the level's index at the front and gives it back afterwards: a block change
 * must not look at the paths of mobs that others move. Then the order is that of the ids that do not depend on who was first, those of {@link Mob#getUUID}. The lock is
 * for {@link #update} in turns of a team.</p>
 */
public final class NavIndex {

    /** The set of all mobs, which also tells where in its iteration order a mob is. */
    public static final class SlotSet<K> extends ObjectOpenHashSet<K> { // generic, because key is an Object[]

        /** The slot of exactly this object, or -1. Iteration goes from the highest slot to the lowest. */
        int slotOf(final K object) {
            int slot = HashCommon.mix(object.hashCode()) & this.mask;
            K current;
            while ((current = this.key[slot]) != null) {
                if (current == object) {
                    return slot;
                }
                slot = slot + 1 & this.mask;
            }
            return -1;
        }
    }

    /** Null in the index of an area. */
    @Nullable
    private final SlotSet<Mob> mobs;
    /** That of the level. */
    private final NavIndex home;
    /** Navigations with a path, and all navigations of plugin classes. Each knows its index: PathNavigation.weft$hotSlot. */
    private PathNavigation[] hot = new PathNavigation[64];
    private int size;
    /** Mobs of plugin classes. They may override getNavigation, so they are asked like in Paper. */
    private final ReferenceArrayList<Mob> foreign = new ReferenceArrayList<>();

    /** The matches of the current search: slot of the mob in the upper half, index into {@link #found} in the lower half. */
    private long[] order = new long[16];
    private final ObjectArrayList<PathNavigation> found = new ObjectArrayList<>();

    public NavIndex(final SlotSet<Mob> mobs) {
        this.mobs = mobs;
        this.home = this;
    }

    private NavIndex(final NavIndex home) {
        this.mobs = null;
        this.home = home;
    }

    /** An empty one for an area of the same level. */
    public NavIndex forArea() {
        return new NavIndex(this.home);
    }

    // ---- several areas

    /** Server thread at the front: everything goes to the index of its area. What is in no area stays. */
    public void distribute(final AreaState.Finder areas) {
        for (int i = this.size - 1; i >= 0; --i) {
            final PathNavigation navigation = this.hot[i];
            final ChunkPos pos = navigation.weft$mob().chunkPosition();
            final AreaState area = areas.at(pos.x, pos.z);
            if (area != null && area.navigations != null) {
                this.remove(navigation);
                area.navigations.add(navigation);
            }
        }
        for (int i = this.foreign.size() - 1; i >= 0; --i) {
            final Mob mob = this.foreign.get(i);
            final AreaState area = areas.at(mob.chunkPosition().x, mob.chunkPosition().z);
            if (area != null && area.navigations != null) {
                this.foreign.remove(i);
                area.navigations.foreign.add(mob);
                mob.weft$navIndex = area.navigations;
            }
        }
    }

    /** Server thread, when the areas are done. The one of the area is empty afterwards. */
    public void takeBack(final NavIndex area) {
        while (area.size > 0) {
            final PathNavigation navigation = area.hot[area.size - 1];
            area.remove(navigation);
            this.add(navigation);
        }
        for (final Mob mob : area.foreign) {
            this.foreign.add(mob);
            mob.weft$navIndex = this;
        }
        area.foreign.clear();
    }

    /** Server thread, while no area runs: the mob belongs to the area of this index now. */
    public void take(final Mob mob) {
        final NavIndex from = mob.weft$navIndex;
        if (from == null || from == this) {
            return;
        }
        if (!mob.weft$classInfo.serverClass() && from.foreign.remove(mob)) {
            this.foreign.add(mob);
        }
        for (int i = from.size - 1; i >= 0 && mob.weft$hotNavigations > 0; --i) {
            final PathNavigation navigation = from.hot[i];
            if (navigation.weft$mob() == mob) {
                from.remove(navigation);
                this.add(navigation);
            }
        }
        mob.weft$navIndex = this;
    }

    /** Where a navigation of this mob, which is in the level, has to be. All of one mob are in the same. */
    private static NavIndex of(final Mob mob, final NavIndex last) {
        if (mob.weft$hotNavigations > 0) {
            return last;
        }
        final Area own = mob.weft$area;
        if (own != null && own.ownsLists()) {
            final NavIndex index = own.current().areaState() == null ? null : own.current().areaState().navigations;
            return index == null || index.home != last.home ? last.home : index;
        }
        if (Shared.isShared()) {
            final AreaState area = TurnState.now().area;
            if (area != null && area.navigations != null && area.navigations.home == last.home) {
                return area.navigations;
            }
        }
        return last.home;
    }

    // ----

    /** The mob was added to the level. */
    public void track(final Mob mob) {
        final NavIndex index = of(mob, this);
        mob.weft$navIndex = index;
        if (!mob.weft$classInfo.serverClass()) {
            synchronized (index) {
                index.foreign.add(mob);
            }
        }
        update(mob.weft$navigation());
    }

    /** The mob was removed from the level. */
    public void untrack(final Mob mob) {
        final NavIndex index = mob.weft$navIndex;
        (index == null ? this : index).forget(mob);
    }

    /** Usually only its current navigation is here, but a Drowned has two. */
    private synchronized void forget(final Mob mob) {
        mob.weft$navIndex = null;
        if (!mob.weft$classInfo.serverClass()) {
            this.foreign.remove(mob);
        }
        final PathNavigation current = mob.weft$navigation();
        if (current != null && current.weft$hotSlot >= 0 && current.weft$mob() == mob) {
            this.remove(current);
        }
        for (int i = this.size - 1; i >= 0 && mob.weft$hotNavigations > 0; --i) {
            if (this.hot[i].weft$mob() == mob) {
                this.remove(this.hot[i]);
            }
        }
    }

    /** Has to be called whenever a navigation got a path. Does nothing while its mob is not in a level. */
    public static void update(@Nullable final PathNavigation navigation) {
        if (navigation != null && navigation.weft$hotSlot < 0 && (!navigation.weft$serverClass || navigation.getPath() != null)) {
            final Mob mob = navigation.weft$mob();
            final NavIndex index = mob.weft$navIndex;
            if (index != null) {
                of(mob, index).add(navigation);
            }
        }
    }

    private synchronized void add(final PathNavigation navigation) {
        if (this.size == this.hot.length) {
            this.hot = Arrays.copyOf(this.hot, this.size * 2);
        }
        navigation.weft$hotSlot = this.size;
        this.hot[this.size++] = navigation;
        final Mob mob = navigation.weft$mob();
        ++mob.weft$hotNavigations;
        mob.weft$navIndex = this;
    }

    private synchronized void remove(final PathNavigation navigation) {
        final PathNavigation last = this.hot[--this.size];
        this.hot[this.size] = null;
        if (last != navigation) {
            this.hot[navigation.weft$hotSlot] = last;
            last.weft$hotSlot = navigation.weft$hotSlot;
        }
        navigation.weft$hotSlot = -1;
        --navigation.weft$mob().weft$hotNavigations;
    }

    /** Appends every navigation that has to be computed again after a change at the position, once per mob that uses it. */
    public void collect(final BlockPos pos, final List<PathNavigation> out) {
        this.found.clear(); // not empty if a method of a plugin threw an exception in the last search
        for (int i = this.size - 1; i >= 0; --i) { // backwards, remove() moves the last one here
            final PathNavigation navigation = this.hot[i];
            if (navigation.weft$serverClass) {
                if (navigation.getPath() == null) {
                    this.remove(navigation); // it comes back with its next path
                    continue;
                }
                if (!navigation.shouldRecomputePath(pos)) {
                    continue;
                }
            }
            // A mob that controls the mob it rides uses the navigation of that one, so Paper finds that navigation twice.
            for (Mob mob = navigation.weft$mob(); mob != null && mob.weft$classInfo.serverClass(); mob = controllerOf(mob)) {
                if (mob.getNavigation() == navigation && (navigation.weft$serverClass || navigation.shouldRecomputePath(pos))) {
                    this.found(mob, navigation);
                }
            }
        }
        for (int i = 0; i < this.foreign.size(); ++i) {
            Mob mob = this.foreign.get(i);
            do {
                final PathNavigation navigation = mob.getNavigation();
                if (navigation.shouldRecomputePath(pos)) {
                    this.found(mob, navigation);
                }
                mob = controllerOf(mob);
            } while (mob != null && mob.weft$classInfo.serverClass()); // another foreign one is in the list itself
        }

        final int count = this.found.size();
        if (count == 0) {
            return;
        }
        if (this.mobs == null) {
            this.found.sort(Comparator.comparing(navigation -> navigation.weft$mob().getUUID()));
            out.addAll(this.found);
            this.found.clear();
            return;
        }
        Arrays.sort(this.order, 0, count);
        for (int i = count - 1; i >= 0; --i) {
            out.add(this.found.get((int)this.order[i]));
        }
        this.found.clear(); // keeps no mob alive
    }

    private void found(final Mob mob, final PathNavigation navigation) {
        if (this.mobs == null) {
            this.found.add(navigation);
            return;
        }
        final int slot = this.mobs.slotOf(mob);
        if (slot < 0) {
            return;
        }
        final int count = this.found.size();
        if (count == this.order.length) {
            this.order = Arrays.copyOf(this.order, count * 2);
        }
        this.order[count] = (long)slot << 32 | count;
        this.found.add(navigation);
    }

    /** The mob that rides this one and controls it. */
    @Nullable
    private static Mob controllerOf(final Mob vehicle) {
        return vehicle.getControllingPassenger() instanceof final Mob rider && rider.getControlledVehicle() == vehicle ? rider : null;
    }

    /** For the verify mode, after {@link #collect}: the same list as Paper's loop, and nothing kept of mobs that are gone. */
    public void verify(final BlockPos pos, final List<PathNavigation> collected, final Set<Mob> allMobs) {
        final List<PathNavigation> original = new ObjectArrayList<>();
        for (final Mob mob : allMobs) {
            final PathNavigation navigation = mob.getNavigation();
            if (navigation.shouldRecomputePath(pos)) {
                original.add(navigation);
            }
        }
        boolean same = original.size() == collected.size();
        for (int i = 0; same && i < original.size(); ++i) {
            same = original.get(i) == collected.get(i);
        }
        weft.Verify.check("nav.recompute", same, () -> pos.toShortString() + ": " + collected.size() + " navigations instead of " + original.size());
        if (!original.isEmpty()) {
            weft.Verify.check("nav.found", same, pos::toShortString);
        }
        for (int i = 0; i < this.size; ++i) {
            final PathNavigation navigation = this.hot[i];
            weft.Verify.check("nav.tracked", navigation.weft$hotSlot == i && navigation.weft$mob().weft$navIndex == this && this.mobs.slotOf(navigation.weft$mob()) >= 0,
                () -> navigation.weft$mob() + " is not in the level");
        }
    }
}

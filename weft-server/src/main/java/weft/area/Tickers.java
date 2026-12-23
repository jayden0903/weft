package weft.area;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import weft.lane.Lane;
import weft.world.IdleBlockEntities;
import weft.world.SleepingBlockEntities;

/**
 * The block entities of an area that tick, in the order in which they came: what {@code Level.blockEntityTickers} and {@code pendingBlockEntityTickers} are for a level that is not
 * divided. {@link #tick} is Paper's {@code Level.tickBlockEntities} for them.
 */
public final class Tickers {

    /** By number: the order of the list that Paper has for the whole level. */
    static final Comparator<TickingBlockEntity> ORDER = Comparator.comparingLong(TickingBlockEntity::weft$number);

    private final ServerLevel level;
    private final List<TickingBlockEntity> list = new ArrayList<>();
    private final List<TickingBlockEntity> pending = new ArrayList<>();
    public final SleepingBlockEntities sleeping;
    private boolean ticking;

    Tickers(final ServerLevel level) {
        this.level = level;
        this.sleeping = new SleepingBlockEntities(level);
    }

    /** While the loop runs, the new ones wait for the next tick, as in Paper. */
    void add(final TickingBlockEntity ticker) {
        if (this.ticking) {
            this.pending.add(ticker);
        } else {
            this.sleeping.added(1);
            this.list.add(ticker);
        }
    }

    /** Without those that wait. Do not write into it. */
    List<TickingBlockEntity> list() {
        return this.list;
    }

    int size() {
        return this.list.size();
    }

    boolean isEmpty() {
        return this.list.isEmpty() && this.pending.isEmpty();
    }

    /** Whoever runs the area. */
    void tick(final Here here) {
        this.ticking = true;
        this.takePending();
        final boolean runsNormally = this.level.tickRateManager().runsNormally();
        if (runsNormally && IdleBlockEntities.SWITCH.on() && SleepingBlockEntities.SWITCH.on()) {
            this.sleeping.tick(this.list, here);
        } else {
            this.sleeping.forget();
            this.tickAll(here, runsNormally);
        }
        this.ticking = false;
    }

    private void takePending() {
        if (!this.pending.isEmpty()) {
            this.sleeping.added(this.pending.size());
            this.list.addAll(this.pending);
            this.pending.clear();
        }
    }

    private void tickAll(final Here here, final boolean runsNormally) {
        final ReferenceOpenHashSet<TickingBlockEntity> removed = new ReferenceOpenHashSet<>();
        for (int i = 0; i < this.list.size(); ++i) {
            final TickingBlockEntity ticker = this.list.get(i);
            if (ticker.isRemoved()) {
                removed.add(ticker);
            } else if (runsNormally && ticker.weft$chunkTicks(this.level)) {
                Lane.between(here);
                ticker.tick();
            }
        }
        if (!removed.isEmpty()) {
            this.list.removeIf(removed::contains);
        }
    }

    // ---- land that goes to another area. Server thread, while no area runs

    /** Everything, in order. This one is empty afterwards. */
    List<TickingBlockEntity> takeAll() {
        this.takePending();
        final List<TickingBlockEntity> all = new ArrayList<>(this.list);
        this.list.clear();
        this.sleeping.forget();
        return all;
    }

    /** Takes out those for which this is true, in order. Those that are removed do not count: they leave when the list ticks. */
    List<TickingBlockEntity> take(final java.util.function.Predicate<TickingBlockEntity> which) {
        this.takePending();
        final List<TickingBlockEntity> taken = new ArrayList<>();
        for (final TickingBlockEntity ticker : this.list) {
            if (!ticker.isRemoved() && which.test(ticker)) {
                taken.add(ticker);
            }
        }
        if (!taken.isEmpty()) {
            this.list.removeAll(new ReferenceOpenHashSet<>(taken));
            this.sleeping.forget();
        }
        return taken;
    }

    /** Those that are removed leave, for an area without land, whose list never ticks. */
    void sweep() {
        if (this.list.removeIf(TickingBlockEntity::isRemoved)) {
            this.sleeping.forget();
        }
    }

    /** @param added in order */
    void addAll(final Collection<TickingBlockEntity> added) {
        if (added.isEmpty()) {
            return;
        }
        this.takePending();
        if (this.list.isEmpty() || ORDER.compare(this.list.getLast(), added.iterator().next()) < 0) { // nearly always: they are new
            this.sleeping.added(added.size());
            this.list.addAll(added);
            return;
        }
        this.list.addAll(added);
        this.list.sort(ORDER); // two sorted runs: one merge
        this.sleeping.forget();
    }
}

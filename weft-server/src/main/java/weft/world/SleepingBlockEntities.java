package weft.world;

import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Here;
import weft.lane.Lane;

/**
 * The block entities of a level that do nothing until somebody calls {@link BlockEntity#weft$wake}: the sculk of an ancient city is
 * thousands of them. {@link IdleBlockEntities} asks each one in every tick whether it is idle, here it is asked once and then
 * passed over, without touching it.
 *
 * <p>Only for block entities whose every way out of idleness calls {@code weft$wake}, see {@link BlockEntity#weft$fallAsleep}.
 * The order of the list is kept. One tick in 16 they take Paper's path as before, see {@link IdleBlockEntities#FULL_TICK_MASK}.</p>
 *
 * <p>This knows entries by their position in {@code Level.blockEntityTickers} and holds no reference to any block entity. If somebody else
 * changed the list, all of them are awake again.</p>
 */
public final class SleepingBlockEntities {

    public static final Switch SWITCH = Switch.of("blockentitysleep", true);

    /** The positions in a word that get a full tick in tick 0, see {@link IdleBlockEntities#FULL_TICK_MASK}. */
    private static final long FULL_TICK = 0x0001_0001_0001_0001L;
    private static final int NONE = -1;

    private final ServerLevel level;
    private long[] asleep = new long[1]; // a bit per position
    // A block entity knows its slot, so that nobody has to tell it when its position changes.
    private int[] slotAt = new int[0]; // per position, NONE if awake
    private int[] positionOf = new int[16]; // per slot, NONE if free
    private int[] freeSlots = new int[16];
    private int free;
    private int slots;

    private int size; // of the list after the last tick
    private int added; // since then
    private int[] removed = new int[16]; // positions, in this tick
    private final BlockEntityAhead ahead = new BlockEntityAhead();

    public SleepingBlockEntities(final ServerLevel level) {
        this.level = level;
    }

    /** An entry was added at the end of the list. */
    public void added(final int count) {
        this.added += count;
    }

    /** Paper's loop runs in this tick, and what it does to the list is not reported. */
    public void forget() {
        if (this.slots != 0) {
            Arrays.fill(this.asleep, 0L);
            Arrays.fill(this.slotAt, NONE);
            this.slots = 0;
            this.free = 0;
        }
        this.size = NONE;
    }

    public void tick(final List<TickingBlockEntity> tickers) {
        this.tick(tickers, null);
    }

    /**
     * The same as Paper's loop in Level.tickBlockEntities. Only while the game is not frozen.
     *
     * @param here null for the whole level. In an area the server thread may come between two of them, see {@link Lane#between}, and nobody does chunk tasks in the middle
     */
    public void tick(final List<TickingBlockEntity> tickers, @Nullable final Here here) {
        final int size = tickers.size();
        if (size != this.size + this.added) {
            this.forget();
        }
        this.added = 0;
        if (size > this.slotAt.length) {
            final int before = this.slotAt.length;
            this.slotAt = Arrays.copyOf(this.slotAt, Math.max(size, 2 * before));
            Arrays.fill(this.slotAt, before, this.slotAt.length, NONE);
            this.asleep = Arrays.copyOf(this.asleep, (this.slotAt.length >> 6) + 1);
        }

        final int time = (int)this.level.getGameTime() & IdleBlockEntities.FULL_TICK_MASK;
        int removed = 0;
        int idle = 0;
        int ticked = 0;
        int aheadTo = BlockEntityAhead.SWITCH.on() ? 0 : size; // up to here everything is read
        for (int i = this.next(0, size, time); i < size; i = this.next(i + 1, size, time)) {
            if (i >= aheadTo) {
                aheadTo = this.readAhead(tickers, i, size, time);
            }
            final TickingBlockEntity ticker = tickers.get(i);
            if (ticker.isRemoved()) {
                if (Weft.VERIFY) {
                    Verify.check("blockentitysleep", this.slotAt[i] == NONE, () -> "removed in its sleep");
                }
                this.wake(i);
                if (removed == this.removed.length) {
                    this.removed = Arrays.copyOf(this.removed, 2 * removed);
                }
                this.removed[removed++] = i;
                continue;
            }
            final boolean fullTick = (i & IdleBlockEntities.FULL_TICK_MASK) == time;
            if (this.slotAt[i] != NONE) {
                if (Weft.VERIFY) {
                    Verify.check("blockentitysleep", ticker.weft$isIdle(this.level), () -> "nobody woke up " + ticker);
                }
                if (fullTick && !ticker.weft$isIdle(this.level)) {
                    this.wake(i);
                }
            }
            if (!fullTick && ticker.weft$isIdle(this.level)) {
                if (Weft.VERIFY) {
                    IdleBlockEntities.verify(this.level, ticker);
                }
                if (this.slotAt[i] == NONE) {
                    final BlockEntity blockEntity = ticker.weft$blockEntity();
                    if (blockEntity.weft$fallAsleep()) {
                        this.sleep(i, blockEntity);
                    }
                }
                if ((++idle & 63) == 0) {
                    this.pause(here);
                }
            } else if (ticker.weft$chunkTicks(this.level)) {
                if (here != null) {
                    Lane.between(here);
                }
                ticker.tick();
                if (here == null && (++ticked & 7) == 0) {
                    this.level.moonrise$midTickTasks();
                }
            }
        }
        this.remove(tickers, removed);
        this.size = tickers.size();
    }

    private void pause(@Nullable final Here here) {
        if (here == null) {
            this.level.moonrise$midTickTasks();
        } else {
            Lane.between(here);
        }
    }

    /** Reads the memory of the next entries that will get a turn, if nobody else wakes up. Returns the position behind them. */
    private int readAhead(final List<TickingBlockEntity> tickers, final int from, final int size, final int time) {
        int next = from;
        for (int left = this.ahead.start(); left > 0 && next < size; --left) {
            this.ahead.add(tickers, next);
            next = next + 1 < size ? this.nextAwake(next + 1, size, time) : size;
        }
        this.ahead.read();
        return next;
    }

    /** The next position to visit. Asked anew each time, because every tick can wake up others. */
    private int next(final int from, final int size, final int time) {
        if (from >= size) {
            return from;
        }
        final int next = this.nextAwake(from, size, time);
        if (Weft.VERIFY) {
            for (int i = from; i < Math.min(next + 1, size); ++i) {
                final boolean passedOver = this.slotAt[i] != NONE && (i & IdleBlockEntities.FULL_TICK_MASK) != time;
                Verify.check("blockentitysleep.next", passedOver == i < next, () -> "from " + from + " to " + next + " of " + size + " in tick " + time);
            }
            return from; // look at all of them
        }
        return next;
    }

    /** The first position from {@code from} on that is awake or gets a full tick, or {@code size}. */
    private int nextAwake(final int from, final int size, final int time) {
        int word = from >> 6;
        long found = (~this.asleep[word] | FULL_TICK << time) & -1L << from;
        while (found == 0L) {
            found = ~this.asleep[++word] | FULL_TICK << time; // never 0
        }
        return Math.min((word << 6) + Long.numberOfTrailingZeros(found), size);
    }

    private void sleep(final int position, final BlockEntity blockEntity) {
        final int slot = this.free > 0 ? this.freeSlots[--this.free] : this.slots++;
        if (slot == this.positionOf.length) {
            this.positionOf = Arrays.copyOf(this.positionOf, 2 * slot);
            this.freeSlots = Arrays.copyOf(this.freeSlots, 2 * slot);
        }
        this.positionOf[slot] = position;
        this.slotAt[position] = slot;
        this.asleep[position >> 6] |= 1L << position;
        blockEntity.weft$sleepSlot = slot;
    }

    private void wake(final int position) {
        final int slot = this.slotAt[position];
        if (slot != NONE) {
            this.slotAt[position] = NONE;
            this.positionOf[slot] = NONE;
            this.freeSlots[this.free++] = slot;
            this.asleep[position >> 6] &= ~(1L << position);
        }
    }

    /** Only from {@link BlockEntity#weft$wake}. If everything was forgotten the slot may be another's by now, who is asked once more then. */
    public void wake(final BlockEntity blockEntity) {
        final int slot = blockEntity.weft$sleepSlot;
        blockEntity.weft$sleepSlot = NONE;
        if (slot < this.slots && this.positionOf[slot] != NONE) {
            this.wake(this.positionOf[slot]);
        }
    }

    /** Takes the first {@code count} positions of {@link #removed} out of the list. */
    private void remove(final List<TickingBlockEntity> tickers, final int count) {
        if (count == 0) {
            return;
        }
        final int size = tickers.size();
        for (int last = count - 1; last >= 0; --last) { // a block of neighbours at a time, usually they were in the same chunk
            int first = last;
            while (first > 0 && this.removed[first - 1] == this.removed[first] - 1) {
                --first;
            }
            tickers.subList(this.removed[first], this.removed[last] + 1).clear();
            last = first;
        }
        int next = 0;
        int to = this.removed[0];
        for (int position = to; position < size; ++position) {
            if (next < count && this.removed[next] == position) {
                ++next;
                continue;
            }
            final int slot = this.slotAt[position];
            this.slotAt[to] = slot;
            if (slot == NONE) {
                this.asleep[to >> 6] &= ~(1L << to);
            } else {
                this.positionOf[slot] = to;
                this.asleep[to >> 6] |= 1L << to;
            }
            ++to;
        }
        for (; to < size; ++to) {
            this.slotAt[to] = NONE;
            this.asleep[to >> 6] &= ~(1L << to);
        }
    }
}

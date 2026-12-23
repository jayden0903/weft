package weft.world;

import weft.Switch;

public final class ScheduledTicks {

    /**
     * Paper means to look for chunk system tasks after every eighth scheduled tick, as it does for block entities, but the
     * comparison is the wrong way round, so it looks (and reads the clock) after the other seven.
     */
    public static final Switch CADENCE = Switch.of("midTickCadence", true);

    /** {@code LevelTicks} remembers when the next scheduled tick of any chunk is due and does not look through all chunks before. */
    public static final Switch NEXT_DUE = Switch.of("scheduledTickMin", true);

    private ScheduledTicks() {
    }
}

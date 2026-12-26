package weft.kinds;

import weft.Switch;

/**
 * Work of the tick that is not divided by land but by its kind: one kind of it is done ahead of the tick or by a thread of its own, for all players and wherever they stand. That helps where a hundred players stand in one
 * place, which is one area for {@link weft.area.AreaRun}.
 */
public final class Kinds {

    /** For all of them together. Each kind has its own switch besides. */
    public static final Switch SWITCH = Switch.of("kinds", true);

    private Kinds() {
    }
}

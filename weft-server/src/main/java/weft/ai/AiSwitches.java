package weft.ai;

import weft.Switch;

/** The switches of everything mobs think: goals, path finding, brains, points of interest, and minecarts. */
public final class AiSwitches {

    /** {@code MoveToBlockGoal} asks the section palettes before it reads thousands of blocks. */
    public static final Switch BLOCK_SEARCH = Switch.of("blocksearch", true);

    /** The path type of a block state is computed once per state. */
    public static final Switch PATH_STATE = Switch.of("pathstate", true);

    /** A path search that leaves the loaded chunks no longer creates an empty chunk for each block it reads there. */
    public static final Switch PATH_REGION = Switch.of("pathregion", true);

    /**
     * The search for dangerous neighbours of a path node is skipped where the sections have no such block. Off by default:
     * the skipped reads would have filled Paper's cache of path types, whose entries can be out of date, so mobs can
     * choose another path than in Paper.
     */
    public static final Switch PATH_DANGER = Switch.of("pathdanger", false);

    /** A changed block asks only the mobs that have a path whether they need a new one. */
    public static final Switch NAV_INDEX = Switch.of("navindex", true);

    /** A villager looks again for others with its job site only after some villager got a job site or its list of neighbours changed. */
    public static final Switch POI_COMPETITOR = Switch.of("poicompetitor", true);

    /** Villagers that miss a bed, bell or job do not search again while nothing free is near. */
    public static final Switch POI_ABSENCE = Switch.of("poiabsence", true);

    /** Villagers read 405 blocks for secondary job sites only if the sections can have one. */
    public static final Switch POI_SECONDARY = Switch.of("poisecondary", true);

    /** Repellents, water and flowers: the section palettes are asked before thousands of blocks are read. */
    public static final Switch BLOCK_SCAN = Switch.of("blockscan", true);

    /** Nearby entities are sorted by distances that are computed once. */
    public static final Switch NEAREST_SORT = Switch.of("nearestsort", true);

    /** Sensors and gate behaviours use loops instead of streams. */
    public static final Switch SENSOR_LOOPS = Switch.of("sensorloops", true);

    /** The behaviours of a brain as flat arrays instead of maps of maps of sets. */
    public static final Switch BRAIN_LISTS = Switch.of("brainlists", true);

    /** A brain keeps bits of the memories it has, and behaviours test all memories they need with a few bit operations. */
    public static final Switch BRAIN_MASKS = Switch.of("brainmasks", true);

    /** A brain asks only the behaviours and sensors that can do something now. */
    public static final Switch BRAIN_PLAN = Switch.of("brainplan", true);

    /** The exits of rails come from a table, and a minecart looks up the rail it is on once instead of twice in a row. */
    public static final Switch RAIL_TABLE = Switch.of("railtable", true);

    /** No objects for the vehicle update and move events while no plugin listens to them. */
    public static final Switch CART_EVENTS = Switch.of("cartevents", true);

    private AiSwitches() {
    }
}

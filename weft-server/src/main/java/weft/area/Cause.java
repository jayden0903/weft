package weft.area;

/** What a {@link Gate} is about to let through. */
public enum Cause {

    // of an entity
    /** Something else of an entity that need not be the one whose turn it is. */
    OTHER_ENTITY(Owner.ENTITY),
    DAMAGE(Owner.ENTITY), REMOVAL(Owner.ENTITY), RIDING(Owner.ENTITY), LEASH(Owner.ENTITY), TELEPORT(Owner.ENTITY), GOSSIP(Owner.ENTITY),
    GOALS(Owner.ENTITY), ATTRIBUTE(Owner.ENTITY), EFFECT(Owner.ENTITY), EQUIPMENT(Owner.ENTITY), TAG(Owner.ENTITY),
    /** The content of a stack, a container or an offer of a trader. */
    ITEM(Owner.ENTITY),
    /** Something touches the mob, so they push each other. */
    TOUCHED(Owner.ENTITY),

    // of the land
    BLOCK_WRITE(Owner.AREA), BLOCK_ENTITY(Owner.AREA), SCHEDULED_TICK(Owner.AREA), BLOCK_EVENT(Owner.AREA), GAME_EVENT(Owner.AREA), EXPLOSION(Owner.AREA),
    /** An entity gets into the lists of the level or out of them. */
    ENTITY_LISTS(Owner.AREA),
    /** It uses up some of the budget for waking up inactive entities. */
    WAKE_UP(Owner.AREA),

    // tables that all areas of a level share
    /** A chunk is loaded in the middle of a turn. */
    CHUNK(Owner.LEVEL),
    POI(Owner.LEVEL), RAID(Owner.LEVEL),
    /** Which mobs count for spawning, see {@link weft.spawn.MobLedger}. */
    LEDGER(Owner.LEVEL),
    /** A list or a map that remembers what others found is about to get a new entry. */
    INDEX(Owner.LEVEL),

    // of the server
    SCOREBOARD(Owner.SERVER), MAP(Owner.SERVER), LOOT(Owner.SERVER),
    /** The next entity id. */
    NEW_ENTITY(Owner.SERVER),
    /** The cache of the shapes that a fluid flows between. */
    FLUID_SHAPE(Owner.SERVER),
    /** An exception in a turn is reported. */
    EXCEPTION(Owner.SERVER),
    OTHER(Owner.SERVER);

    /** To whom the thing that is written belongs, and so what protects it. */
    public enum Owner {
        /** The area of that entity. If the gate does not know which one: whoever asked for the object had to pass a gate with the entity. */
        ENTITY,
        /** The area of the place. */
        AREA,
        /** Everybody in the level: a table that is safe by itself, or a short lock. */
        LEVEL,
        /** Everybody. */
        SERVER
    }

    public final Owner owner;

    Cause(final Owner owner) {
        this.owner = owner;
    }
}

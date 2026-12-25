package weft.entity;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import weft.Switch;
import weft.area.Areas;
import weft.area.Gate;
import weft.state.Shared;

/**
 * How many entities are in each cell of 2x2x2 blocks. In every tick each mob looks for others to push, and nearly every time
 * it is alone. To find that out by looking at the boxes of everybody in the sections around is a lot of memory; here it is one
 * or two cache lines.
 *
 * <p>The cells are found by a hash, so two places in the level can share one. That is why only one answer means something: if
 * every cell that the box of an entity touches contains nobody but the entity, then no other box intersects its box. The same
 * holds for obstacles, the boats and shulkers that others can not walk through: every movement asks for them.</p>
 *
 * <p>Counts the entities of one {@code EntityLookup} that may be pushed, see {@link ClassInfo#pushable}, and the obstacles.
 * Knows none of them, {@code Entity.setBoundingBox} reports every new box. Only for the thread that owns the entity, like the
 * lookup itself.</p>
 *
 * <p>Areas share the array: places of two of them can have the same cell. So while several threads tick, a number is changed in one
 * atomic step. A thread always sees what it counted itself, and entities of others in the same cell only make the answer "not sure".</p>
 */
public final class Crowd {

    public static final Switch SWITCH = Switch.of("crowd", true);

    /** 4x4x4 cells that are next to each other in the array: 1 MB, most of it is never touched. The more there are the fewer places share one. */
    private static final int BRICKS_SHIFT = 13;
    private static final int BRICKS = 1 << BRICKS_SHIFT;
    /** A power of two. An entity in more cells than that is not counted there but in {@link #giants}. */
    private static final int MAX_CELLS = 64;
    private static final int GIANT = -1;
    /** One entity that is an obstacle too. The entities are counted in the bits below. */
    private static final int OBSTACLE = 1 << 12;
    private static final int MAX_ENTITIES = OBSTACLE - 1;
    private static final int MAX_OBSTACLES = Short.MAX_VALUE & ~MAX_ENTITIES;

    /** A cell with more entities or obstacles than its bits can count. Stays like that, nobody knows any more how many there are. */
    private static final short OVERFLOWN = -1;

    /** For a level in which no such entity has been yet, as often in the Nether and the End and in the worlds of small games. Nobody writes to it. */
    private static final short[] NOBODY = new short[BRICKS * 64];
    /** Not volatile: only who comes into the level at this moment can be missed by another thread. */
    private short[] counts = NOBODY;
    /** As long as there is one nothing is known. */
    private int giants;
    private static final VarHandle GIANTS;
    private static final VarHandle COUNT = MethodHandles.arrayElementVarHandle(short[].class);

    static {
        try {
            GIANTS = MethodHandles.lookup().findVarHandle(Crowd.class, "giants", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The entity is in the lookup now. */
    public void add(final Entity entity) {
        if (entity.weft$classInfo.pushable() || entity.moonrise$isHardColliding()) {
            final AABB box = entity.getBoundingBox();
            entity.weft$crowd = this;
            if (this.counts == NOBODY) {
                this.open();
            }
            this.enter(entity, cell(box.minX), cell(box.minY), cell(box.minZ), cell(box.maxX), cell(box.maxY), cell(box.maxZ));
        }
    }

    private synchronized void open() {
        if (this.counts == NOBODY) {
            this.counts = new short[NOBODY.length];
        }
    }

    /** The entity is not in a lookup any more. */
    public static void remove(final Entity entity) {
        final Crowd crowd = entity.weft$crowd;
        if (crowd != null) {
            crowd.leave(entity);
            entity.weft$crowd = null;
        }
    }

    /** The entity has a new box. */
    public void moved(final Entity entity, final AABB box) {
        final int minX = cell(box.minX);
        final int minY = cell(box.minY);
        final int minZ = cell(box.minZ);
        final int maxX = cell(box.maxX);
        final int maxY = cell(box.maxY);
        final int maxZ = cell(box.maxZ);
        if (minX != entity.weft$cellX || minY != entity.weft$cellY || minZ != entity.weft$cellZ || cells(minX, minY, minZ, maxX, maxY, maxZ) != entity.weft$cells) {
            if (Shared.isShared()) {
                this.moveShared(entity, minX, minY, minZ, maxX, maxY, maxZ);
                return;
            }
            this.leave(entity);
            this.enter(entity, minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    /** True if no other entity that may be pushed has a box that intersects the box of this one, which has to be in this lookup. */
    public boolean isAlone(final Entity entity) {
        Gate.asked(entity.getBoundingBox());
        final int cells = entity.weft$cells;
        if (this.giants != 0) {
            return false;
        }
        final int maxX = entity.weft$cellX + (cells & 0xFF);
        final int maxY = entity.weft$cellY + (cells >> 8 & 0xFF);
        final int maxZ = entity.weft$cellZ + (cells >> 16);
        for (int y = entity.weft$cellY; y <= maxY; ++y) {
            for (int z = entity.weft$cellZ; z <= maxZ; ++z) {
                for (int x = entity.weft$cellX; x <= maxX; ++x) {
                    if (this.counts[index(x, y, z)] != 1) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * True if no other entity that may be pushed, and no other obstacle, touches these cells, which have to contain those of the
     * entity.
     *
     * @param cells from {@link #cells}
     */
    boolean isAlone(final Entity entity, final int minX, final int minY, final int minZ, final int cells) {
        final int own = entity.weft$cells;
        if (this.giants != 0 || cells == GIANT) {
            return false;
        }
        if (Areas.isAsking()) {
            Gate.asked(new AABB(minX << 1, minY << 1, minZ << 1, minX + (cells & 0xFF) + 1 << 1, minY + (cells >> 8 & 0xFF) + 1 << 1, minZ + (cells >> 16) + 1 << 1));
        }
        final int one = entity.moonrise$isHardColliding() ? 1 + OBSTACLE : 1;
        for (int y = minY, maxY = minY + (cells >> 8 & 0xFF); y <= maxY; ++y) {
            for (int z = minZ, maxZ = minZ + (cells >> 16); z <= maxZ; ++z) {
                for (int x = minX, maxX = minX + (cells & 0xFF); x <= maxX; ++x) {
                    final boolean inside = x >= entity.weft$cellX && x <= entity.weft$cellX + (own & 0xFF) && y >= entity.weft$cellY && y <= entity.weft$cellY + (own >> 8 & 0xFF)
                        && z >= entity.weft$cellZ && z <= entity.weft$cellZ + (own >> 16);
                    if (this.counts[index(x, y, z)] != (inside ? one : 0)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** True if an entity in this box, which is not an obstacle itself, can not collide with another entity. */
    public static boolean hasNoObstacle(final Entity entity, final AABB box) {
        if (!SWITCH.on() || entity.moonrise$isHardColliding()) {
            return false;
        }
        Crowd crowd = entity.weft$crowd;
        if (crowd == null && entity.level() instanceof ServerLevel level) { // items are not counted
            crowd = level.moonrise$getEntityLookup().weft$crowd;
        }
        Gate.asked(box);
        return crowd != null && crowd.hasNoObstacle(box);
    }

    /** The same for the box of an entity that is not counted, and the space below it. */
    static boolean hasNoObstacleBelow(final Entity entity, final double depth) {
        Gate.asked(entity.getBoundingBox(), 0.0, depth);
        return SWITCH.on() && entity.level() instanceof final ServerLevel level && level.moonrise$getEntityLookup().weft$crowd.hasNoObstacle(entity.getBoundingBox(), depth);
    }

    private boolean hasNoObstacle(final AABB box) {
        return this.hasNoObstacle(box, 0.0);
    }

    private boolean hasNoObstacle(final AABB box, final double depth) {
        final int minX = cell(box.minX);
        final int minY = cell(box.minY - depth);
        final int minZ = cell(box.minZ);
        final int cells = cells(minX, minY, minZ, cell(box.maxX), cell(box.maxY), cell(box.maxZ));
        if (this.giants != 0 || cells == GIANT) {
            return false;
        }
        int found = 0;
        for (int y = minY, maxY = minY + (cells >> 8 & 0xFF); y <= maxY; ++y) {
            for (int z = minZ, maxZ = minZ + (cells >> 16); z <= maxZ; ++z) {
                for (int x = minX, maxX = minX + (cells & 0xFF); x <= maxX; ++x) {
                    found |= this.counts[index(x, y, z)];
                }
            }
        }
        return (found & ~MAX_ENTITIES) == 0;
    }

    private void enter(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        entity.weft$cellX = minX;
        entity.weft$cellY = minY;
        entity.weft$cellZ = minZ;
        entity.weft$cells = cells(minX, minY, minZ, maxX, maxY, maxZ);
        this.count(entity, true);
    }

    private void leave(final Entity entity) {
        this.count(entity, false);
    }

    /** The new cells first: whoever looks meanwhile finds the entity in one of them, or in both. */
    private void moveShared(final Entity entity, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final int oldX = entity.weft$cellX;
        final int oldY = entity.weft$cellY;
        final int oldZ = entity.weft$cellZ;
        final int oldCells = entity.weft$cells;
        this.enter(entity, minX, minY, minZ, maxX, maxY, maxZ);
        this.countShared(oldX, oldY, oldZ, oldCells, entity.moonrise$isHardColliding() ? 1 + OBSTACLE : 1, false);
    }

    private void countShared(final int minX, final int minY, final int minZ, final int cells, final int one, final boolean enters) {
        if (cells == GIANT) {
            GIANTS.getAndAdd(this, enters ? 1 : -1);
            return;
        }
        final int maxX = minX + (cells & 0xFF);
        final int maxY = minY + (cells >> 8 & 0xFF);
        final int maxZ = minZ + (cells >> 16);
        for (int y = minY; y <= maxY; ++y) {
            for (int z = minZ; z <= maxZ; ++z) {
                for (int x = minX; x <= maxX; ++x) {
                    final int index = index(x, y, z);
                    short before = this.counts[index];
                    while (before != OVERFLOWN) {
                        final short after = !enters ? (short)(before - one)
                            : (before & MAX_ENTITIES) == MAX_ENTITIES || (before & ~MAX_ENTITIES) == MAX_OBSTACLES ? OVERFLOWN : (short)(before + one);
                        final short found = (short)COUNT.compareAndExchange(this.counts, index, before, after);
                        if (found == before) {
                            break;
                        }
                        before = found;
                    }
                }
            }
        }
    }

    private void count(final Entity entity, final boolean enters) {
        final int cells = entity.weft$cells;
        if (Shared.isShared()) {
            this.countShared(entity.weft$cellX, entity.weft$cellY, entity.weft$cellZ, cells, entity.moonrise$isHardColliding() ? 1 + OBSTACLE : 1, enters);
            return;
        }
        if (cells == GIANT) {
            this.giants += enters ? 1 : -1;
            return;
        }
        final int one = entity.moonrise$isHardColliding() ? 1 + OBSTACLE : 1;
        final int maxX = entity.weft$cellX + (cells & 0xFF);
        final int maxY = entity.weft$cellY + (cells >> 8 & 0xFF);
        final int maxZ = entity.weft$cellZ + (cells >> 16);
        for (int y = entity.weft$cellY; y <= maxY; ++y) {
            for (int z = entity.weft$cellZ; z <= maxZ; ++z) {
                for (int x = entity.weft$cellX; x <= maxX; ++x) {
                    final int index = index(x, y, z);
                    final int count = this.counts[index];
                    if (count == OVERFLOWN) {
                        continue;
                    }
                    if (!enters) {
                        this.counts[index] = (short)(count - one);
                    } else if ((count & MAX_ENTITIES) == MAX_ENTITIES || (count & ~MAX_ENTITIES) == MAX_OBSTACLES) {
                        this.counts[index] = OVERFLOWN;
                    } else {
                        this.counts[index] = (short)(count + one);
                    }
                }
            }
        }
    }

    static int cell(final double coordinate) {
        return Mth.floor(coordinate) >> 1;
    }

    /** The number of cells minus one in each direction, or {@link #GIANT}. */
    static int cells(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final int x = maxX - minX;
        final int y = maxY - minY;
        final int z = maxZ - minZ;
        // the first test is for movements so long that the numbers overflow
        return ((x | y | z) & -MAX_CELLS) == 0 && (x + 1) * (y + 1) * (z + 1) <= MAX_CELLS ? x | y << 8 | z << 16 : GIANT;
    }

    private static int index(final int x, final int y, final int z) {
        final int brick = ((x >> 2) * 0x9E3779B1 + (y >> 2) * 0xC2B2AE35 + (z >> 2) * 0x85EBCA6B) >>> 32 - BRICKS_SHIFT;
        return brick << 6 | (y & 3) << 4 | (z & 3) << 2 | x & 3;
    }
}

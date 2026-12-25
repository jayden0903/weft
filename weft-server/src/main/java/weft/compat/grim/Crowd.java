package weft.compat.grim;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * The entities that GrimAC keeps for one player, beside its own map of them: close together what its loops ask of all, so that they only go to those that matter.
 *
 * <p>For every movement of the player GrimAC lets each entity take a step on its way, looks whether somebody rides on it, whether it touches the player and whether it is a boat.
 * In a crowd that is hundreds of objects in several places each, and most of the time is spent on waiting for the memory. Here the steps are only counted. An entity takes
 * those that it has missed before anything else is asked of it or happens to it, which gives the same as taking them in time: a step depends on nothing but the entity itself
 * and on whether the player's movements come reliably, and that is kept for the last {@link #KEPT} steps.</p>
 */
public final class Crowd {

    /** After ten steps every way is at its end, and it does not matter any more how reliable they were. */
    public static final int KEPT = 64;

    private int size;
    private Object[] members = new Object[16];
    /** For each member the area that it cannot reach out of: least and greatest x, least and greatest z. */
    private float[] areas = new float[64];

    /** How many steps there have been. */
    private int steps;
    /** The last step in the lowest bit. */
    private long reliable;

    /** Members that need to be told of every step. */
    public final ArrayList<Object> odd = new ArrayList<>(0);
    /** Boats and the like, on which one can stand. */
    public final ArrayList<Object> hard = new ArrayList<>(0);
    /** Whether somebody may ride on one of them. */
    public boolean carries = true;

    public int size() {
        return this.size;
    }

    public int steps() {
        return this.steps;
    }

    public void step(final boolean reliable) {
        ++this.steps;
        this.reliable = this.reliable << 1 | (reliable ? 1L : 0L);
    }

    /** @param ago 1 for the last step */
    public boolean wasReliable(final int ago) {
        return ago > KEPT || (this.reliable >>> ago - 1 & 1L) != 0L;
    }

    public Object member(final int place) {
        return this.members[place];
    }

    public boolean has(final Object member, final int place) {
        return place < this.size && this.members[place] == member;
    }

    /** @return its place */
    public int add(final Object member, final boolean odd, final boolean hard) {
        final int place = this.size;
        if (place == this.members.length) {
            this.members = Arrays.copyOf(this.members, place * 2);
            this.areas = Arrays.copyOf(this.areas, place * 8);
        }
        this.members[place] = member;
        this.size = place + 1;
        this.setAnywhere(place);
        if (odd) {
            this.odd.add(member);
        }
        if (hard) {
            this.hard.add(member);
        }
        return place;
    }

    /** @return the member that is at this place now, null if there is none */
    public Object remove(final int place) {
        final Object gone = this.members[place];
        leave(this.odd, gone);
        leave(this.hard, gone);
        final int last = --this.size;
        final Object moved = place == last ? null : this.members[last];
        this.members[place] = moved;
        this.members[last] = null;
        System.arraycopy(this.areas, last * 4, this.areas, place * 4, 4);
        return moved;
    }

    private static void leave(final ArrayList<Object> list, final Object gone) {
        for (int i = list.size() - 1; i >= 0; --i) {
            if (list.get(i) == gone) {
                list.remove(i);
            }
        }
    }

    public void clear() {
        Arrays.fill(this.members, 0, this.size, null);
        this.size = 0;
        this.odd.clear();
        this.hard.clear();
        this.carries = true;
    }

    public void setAnywhere(final int place) {
        final int at = place * 4;
        this.areas[at] = this.areas[at + 2] = Float.NEGATIVE_INFINITY;
        this.areas[at + 1] = this.areas[at + 3] = Float.POSITIVE_INFINITY;
    }

    public void setArea(final int place, final double minX, final double maxX, final double minZ, final double maxZ) {
        final int at = place * 4;
        this.areas[at] = Math.nextDown((float) minX);
        this.areas[at + 1] = Math.nextUp((float) maxX);
        this.areas[at + 2] = Math.nextDown((float) minZ);
        this.areas[at + 3] = Math.nextUp((float) maxZ);
    }

    /** The first place from the given one on whose member may be in this box, -1 if there is none. */
    public int near(final int from, final double minX, final double maxX, final double minZ, final double maxZ) {
        final float[] areas = this.areas;
        final int size = this.size;
        for (int place = from, at = from * 4; place < size; ++place, at += 4) {
            // the other way round something that is not a number would be far away
            if (!(areas[at] > maxX || areas[at + 1] < minX || areas[at + 2] > maxZ || areas[at + 3] < minZ)) {
                return place;
            }
        }
        return -1;
    }
}

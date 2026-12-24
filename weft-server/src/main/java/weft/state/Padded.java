package weft.state;

/**
 * Nothing but room, for objects that one thread writes while the neighbours in memory are read by others: the fields of a subclass, and the lock in the header of an object that comes
 * before, are not in the same cache line then. 128 bytes, because that is a line on Apple's processors, and others fetch pairs of 64.
 */
public abstract class Padded {

    /** Fills the gap behind the header, else the first field of the subclass gets there. */
    private int room;
    private long room01, room02, room03, room04, room05, room06, room07, room08, room09, room10, room11, room12, room13, room14, room15, room16;
}

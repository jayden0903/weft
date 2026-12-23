package weft.skript;

/**
 * How often something changed below one first part of the names, like "mana" in <code>{mana::%uuid of player%}</code>.
 * Written while the lock for changing global variables is held, read while the one for reading them is held.
 */
public final class Changes {

    /** First parts that are counted at once. A name with a new one is looked up in the plain way when there are so many. */
    public static final int MOST = 4096;

    /** Goes up whenever an entry of the trees may have become a dead one: after a removal, and when a value becomes a list. */
    public int removals;
    /** Goes up whenever a variable is there that was not there before. */
    public int additions;
    /** Nobody counts here any longer. */
    public boolean over;

    public void end() {
        ++this.removals;
        ++this.additions;
        this.over = true;
    }
}

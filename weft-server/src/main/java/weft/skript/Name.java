package weft.skript;

/** A finished name of a variable, with all that is worked out of it. */
public final class Name {

    /** As the script made it. */
    public final String shown;
    /** What the maps of the variables are asked for. */
    public final String low;
    /** Whether it names a whole list. */
    public final boolean list;
    /** Whether the maps take it for a list. */
    public final boolean star;
    /** {@link #low} between the separators. */
    public final String[] parts;

    /** Whether the parts and the separators between them are all of it. Not so for "a::", which has the place of "a" in the tree. */
    public final boolean exact;
    /** Whether it has a place in the map and one in the tree. Skript takes a last part "*" for the whole list, whatever follows. */
    public final boolean single;
    /** See {@link Changes#stripe}. */
    public final int stripe;

    // Only for global variables, and only used while one of their locks is held. Several readers may write these at once;
    // what they write is right each time.
    public Changes changes;
    public Place place;
    /** The counts at the last use without a place. A place is only looked for if nothing happened in between. */
    public int removals = -1;
    public int additions = -1;

    /** The value between the percent signs, null for a name that is not kept. */
    Object key;
    /** The name that was asked for after this one the last time. Loops and moves go through the players in the same order each time. */
    Name next;

    /** Only for the main thread: the last look that asked for this, and where it has it, see {@link weft.skript.compile.Sight}. */
    public int look;
    public int lookAt;

    public Name(final String shown, final boolean insensitive) {
        this.shown = shown;
        this.low = insensitive ? shown.toLowerCase(java.util.Locale.ENGLISH) : shown;
        this.list = shown.endsWith("::*");
        this.star = this.low.endsWith("*");
        this.parts = Names.split(this.low);
        this.stripe = Changes.stripe(this.parts);
        this.exact = Names.exact(this.low, this.parts);
        this.single = this.exact && !this.star && this.parts.length != 0 && !this.parts[this.parts.length - 1].equals("*");
    }
}

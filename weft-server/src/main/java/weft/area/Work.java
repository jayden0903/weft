package weft.area;

/** Something the {@link Crew} takes part in: a loop, or areas. */
public abstract class Work {

    /** Different from that of the work before it, and never 0. Written before the work is published. */
    int id;

    /** Called by every thread that notices the work, at any time until long after it is over. */
    protected abstract void work();
}

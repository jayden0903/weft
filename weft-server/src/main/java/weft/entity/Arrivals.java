package weft.entity;

/**
 * How many regions of chunks the entity lookup of a level has made. {@link Absence} asks for it where there is no region: it could come, with entities. How often an entity of a class came
 * into a chunk that had none is counted by each region for itself, see {@link RegionCounts}: a count for the whole level would change all the time and make every mob look
 * again, and all threads would wait for its cache line.
 */
public final class Arrivals {

    long regions;

    public void newRegion() {
        ++this.regions;
    }
}

package weft.spawn;

import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.biome.MobSpawnSettings;

/**
 * Walks like {@link SpawnWalk}, but inside of a parallel loop and without spawning anything. It ends at the first step where only
 * other entities could be in the way of a mob. If it finds none, the real walk with the same seed does nothing.
 */
public final class SpawnTry extends SpawnWalk {

    final SimpleThreadUnsafeRandom random;
    private boolean found;

    public SpawnTry(final ServerLevel level) {
        this(level, new SimpleThreadUnsafeRandom(0L));
    }

    private SpawnTry(final ServerLevel level, final SimpleThreadUnsafeRandom random) {
        super(level, random, random);
        this.random = random;
    }

    void begin(final long seed) {
        this.random.setSeed(seed);
        this.found = false;
        this.reach = 0;
    }

    /** So many chunks away it looked at blocks, or -1 if a mob may spawn. */
    int result() {
        return this.found ? -1 : this.reach;
    }

    @Override
    int place(final int pack, final int step, final MobSpawnSettings.SpawnerData type, final double distance, final boolean chosenHere) {
        // a plugin can register other rules, and they are not made for this thread
        this.found = !SpawnPlacements.weft$hasServerRules(type.type) || this.mayPlace(type, distance, chosenHere);
        return this.found ? END : NEXT_STEP;
    }
}

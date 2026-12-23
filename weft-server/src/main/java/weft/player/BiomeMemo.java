package weft.player;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The biome at one block while the conditions of one player's advancements are asked. More than fifty of them want to know
 * in which biome the player is, and to find that out takes eight distances with noise.
 */
public final class BiomeMemo {

    public static final Switch SWITCH = Switch.of("biomememo", true);

    private static final ThreadLocal<BiomeMemo> OF_THREAD = ThreadLocal.withInitial(BiomeMemo::new);

    private boolean active;
    private ServerLevel level;
    private long pos;
    private Holder<Biome> biome;

    private BiomeMemo() {
    }

    /** Until {@link #end}, only conditions are asked and nobody changes the world. */
    public static BiomeMemo begin() {
        final BiomeMemo memo = OF_THREAD.get();
        memo.active = SWITCH.on();
        return memo;
    }

    public void end() {
        this.active = false;
        this.level = null;
        this.biome = null;
    }

    /** {@code level.getBiome(pos)} */
    public static Holder<Biome> getBiome(final ServerLevel level, final BlockPos pos) {
        final BiomeMemo memo = OF_THREAD.get();
        if (!memo.active) {
            return level.getBiome(pos);
        }
        if (memo.level != level || memo.pos != pos.asLong()) {
            memo.biome = level.getBiome(pos);
            memo.level = level;
            memo.pos = pos.asLong();
        } else if (Weft.VERIFY) {
            Verify.check("biomememo", memo.biome == level.getBiome(pos), pos::toString);
        }
        return memo.biome;
    }
}

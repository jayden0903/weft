package weft.worldgen;

import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import weft.Switch;

/**
 * The biome of a block during the surface step of one chunk, on one thread. {@link BiomeManager#getBiome} takes the biome of one of the eight
 * 4x4x4 cells around the block, and which one depends on a hash of the seed. Where all eight have the same biome the hash does not matter. The
 * biomes of this chunk and of its neighbours are finished before the surface step starts, so every cell is read once.
 */
public final class BiomeCells implements Function<BlockPos, Holder<Biome>>, Supplier<Holder<Biome>> {
    public static final Switch SWITCH = Switch.of("gen.surfacebiome", true);
    private static final int WIDTH = 6; // cells a chunk's blocks can ask for along x and z: one before the chunk, one behind it

    private final BiomeManager manager;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int height;
    private final Holder<Biome>[] cells;
    private final Holder<Biome>[] same; // for the eight cells from here on: their one biome
    private final boolean[] known;
    // the block the surface rules are at
    private final BlockPos.MutableBlockPos pos;
    private int x;
    private int y;
    private int z;
    private Holder<Biome> current;

    @SuppressWarnings("unchecked")
    public BiomeCells(final BiomeManager manager, final ChunkAccess chunk, final BlockPos.MutableBlockPos pos) {
        this.manager = manager;
        this.pos = pos;
        this.minX = (chunk.getPos().getMinBlockX() >> 2) - 1;
        this.minZ = (chunk.getPos().getMinBlockZ() >> 2) - 1;
        this.minY = (chunk.getMinY() >> 2) - 1;
        this.height = (chunk.getHeight() >> 2) + 3;
        final int size = WIDTH * WIDTH * this.height;
        this.cells = new Holder[size];
        this.same = new Holder[size];
        this.known = new boolean[size];
    }

    /** The next block; its biome is only looked up if a rule asks for it. */
    public void at(final int x, final int y, final int z) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.current = null;
    }

    @Override
    public Holder<Biome> get() {
        Holder<Biome> biome = this.current;
        if (biome == null) {
            this.current = biome = this.apply(this.pos.set(this.x, this.y, this.z));
        }
        return biome;
    }

    @Override
    public Holder<Biome> apply(final BlockPos pos) {
        final int cellX = (pos.getX() - 2 >> 2) - this.minX;
        final int cellY = (pos.getY() - 2 >> 2) - this.minY;
        final int cellZ = (pos.getZ() - 2 >> 2) - this.minZ;
        if (cellX < 0 || cellY < 0 || cellZ < 0 || cellX + 1 >= WIDTH || cellZ + 1 >= WIDTH || cellY + 1 >= this.height) {
            return this.manager.getBiome(pos);
        }
        final int at = (cellY * WIDTH + cellZ) * WIDTH + cellX;
        if (!this.known[at]) {
            this.known[at] = true;
            this.same[at] = this.one(at, cellX, cellY, cellZ);
        }
        final Holder<Biome> biome = this.same[at];
        return biome != null ? biome : this.manager.getBiome(pos);
    }

    private Holder<Biome> one(final int at, final int cellX, final int cellY, final int cellZ) {
        final Holder<Biome> first = this.cell(at, cellX, cellY, cellZ);
        for (int i = 1; i < 8; ++i) {
            final int dx = i & 1;
            final int dz = i >> 1 & 1;
            final int dy = i >> 2;
            if (this.cell(at + (dy * WIDTH + dz) * WIDTH + dx, cellX + dx, cellY + dy, cellZ + dz) != first) {
                return null;
            }
        }
        return first;
    }

    private Holder<Biome> cell(final int at, final int cellX, final int cellY, final int cellZ) {
        Holder<Biome> biome = this.cells[at];
        if (biome == null) {
            this.cells[at] = biome = this.manager.getNoiseBiomeAtQuart(this.minX + cellX, this.minY + cellY, this.minZ + cellZ);
        }
        return biome;
    }
}

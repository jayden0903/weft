package weft.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The blocks and biomes of a section from its tag, the other way round as {@link SaveSections}. The codecs look every block and each of its properties up in registries and maps for every
 * section of every chunk; here each tag of a palette is decoded by them once and then known. Whatever is not as the server writes it (nothing in the palette, an unknown block, numbers
 * instead of an array) is left to the codecs, which also know what to say about it.
 */
public final class LoadSections {

    public static final Switch SWITCH = Switch.of("load.sections", true);

    /** More different ones than there are block states only exist if somebody writes nonsense into his files. */
    private static final int MOST = 1 << 15;

    private static final ConcurrentHashMap<CompoundTag, BlockState> STATES = new ConcurrentHashMap<>();
    private static volatile Names names = new Names(null, new ConcurrentHashMap<>());

    /** The biomes of one registry. */
    private record Names(Registry<Biome> registry, ConcurrentHashMap<String, Holder<Biome>> known) {
    }

    private LoadSections() {
    }

    /** @return null if the codec has to do it */
    public static PalettedContainer<BlockState> blocks(final CompoundTag tag, final BlockState[] preset) {
        if (!SWITCH.on() || !(tag.get("palette") instanceof final ListTag palette) || palette.isEmpty()) {
            return null;
        }
        final int size = palette.size();
        final List<BlockState> entries = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            if (!(palette.get(i) instanceof final CompoundTag entry)) {
                return null;
            }
            BlockState state = STATES.get(entry);
            if (state == null) {
                state = BlockState.CODEC.parse(NbtOps.INSTANCE, entry).result().orElse(null);
                if (state == null) {
                    return null;
                }
                if (STATES.size() < MOST) {
                    STATES.put(entry.copy(), state); // the one of the chunk belongs to others
                }
            }
            entries.add(state);
        }
        return container(tag, longs -> PalettedContainer.weft$unpack(Block.BLOCK_STATE_REGISTRY, PalettedContainer.Strategy.SECTION_STATES, entries, longs, Blocks.AIR.defaultBlockState(), preset));
    }

    /** @return null if the codec has to do it */
    public static PalettedContainer<Holder<Biome>> biomes(final CompoundTag tag, final Registry<Biome> registry) {
        if (!SWITCH.on() || !(tag.get("palette") instanceof final ListTag palette) || palette.isEmpty()) {
            return null;
        }
        Names names = LoadSections.names;
        if (names.registry != registry) {
            LoadSections.names = names = new Names(registry, new ConcurrentHashMap<>());
        }
        final int size = palette.size();
        final List<Holder<Biome>> entries = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            if (!(palette.get(i) instanceof final StringTag entry)) {
                return null;
            }
            final String name = entry.getAsString();
            Holder<Biome> biome = names.known.get(name);
            if (biome == null) {
                biome = registry.holderByNameCodec().parse(NbtOps.INSTANCE, entry).result().orElse(null);
                if (biome == null) {
                    return null;
                }
                if (names.known.size() < MOST) {
                    names.known.put(name, biome);
                }
            }
            entries.add(biome);
        }
        return container(tag, longs -> PalettedContainer.weft$unpack(registry.asHolderIdMap(), PalettedContainer.Strategy.SECTION_BIOMES, entries, longs, registry.getOrThrow(Biomes.PLAINS), null));
    }

    private static <T> PalettedContainer<T> container(final CompoundTag tag, final java.util.function.Function<long[], PalettedContainer<T>> maker) {
        final Tag data = tag.get("data");
        return data == null ? maker.apply(null) : data instanceof final LongArrayTag longs ? maker.apply(longs.getAsLongArray()) : null;
    }

    /** In the verify mode: the same as the codec has made. */
    public static <T> void check(final PalettedContainer<T> mine, final PalettedContainer<T> paper, final int size) {
        if (Weft.VERIFY) {
            boolean same = mine.data.palette().getSize() == paper.data.palette().getSize() && mine.data.storage().getBits() == paper.data.storage().getBits()
                && mine.data.palette().getClass() == paper.data.palette().getClass();
            for (int i = 0; i < size && same; ++i) {
                same = mine.get(i) == paper.get(i);
            }
            Verify.check("load.sections", same, () -> "another content");
        }
    }
}

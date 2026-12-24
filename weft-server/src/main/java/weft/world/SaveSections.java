package weft.world;

import com.mojang.serialization.Codec;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The blocks and biomes of a section as they are saved. The codecs build the same tags out of several maps, lists and results per entry and look every block up in a map; here
 * the palette is renumbered once per entry, words with the same blocks as the one before are copied, and a block state is turned into its tag only the first time. A tag of a
 * block state is shared by all chunks: it is written and read but never changed, and who loads a chunk that is still waiting to be written gets a copy.
 */
public final class SaveSections {

    public static final Switch SWITCH = Switch.of("savesections", true);

    /** Final, so that a thread that sees it sees the whole tag. */
    public record Kept(Tag tag) {
    }

    private SaveSections() {
    }

    public static Tag blocks(final PalettedContainer<BlockState> states, final Codec<PalettedContainer<BlockState>> codec) {
        Tag tag = SWITCH.on() ? blocks(states) : null;
        if (tag == null) {
            return codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow();
        }
        if (Weft.VERIFY) {
            final Tag paper = codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow();
            Verify.check("savesections blocks", tag.equals(paper), () -> "one is " + paper);
        }
        return tag;
    }

    private static Tag blocks(final PalettedContainer<BlockState> states) {
        final List<BlockState> entries = new ArrayList<>();
        final long[] data = states.weft$pack(entries, PalettedContainer.Strategy.SECTION_STATES);
        if (entries.isEmpty()) {
            return null;
        }
        final ListTag palette = new ListTag();
        for (int i = 0; i < entries.size(); ++i) {
            final BlockState state = entries.get(i);
            Kept kept = state.weft$saved;
            if (kept == null) {
                kept = new Kept(BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow());
                state.weft$saved = kept;
            }
            palette.add(kept.tag);
        }
        return container(palette, data);
    }

    public static Tag biomes(final PalettedContainerRO<Holder<Biome>> biomes, final Codec<PalettedContainerRO<Holder<Biome>>> codec) {
        Tag tag = SWITCH.on() && biomes instanceof PalettedContainer<Holder<Biome>> container ? biomes(container) : null;
        if (tag == null) {
            return codec.encodeStart(NbtOps.INSTANCE, biomes).getOrThrow();
        }
        if (Weft.VERIFY) {
            final Tag paper = codec.encodeStart(NbtOps.INSTANCE, biomes).getOrThrow();
            Verify.check("savesections biomes", tag.equals(paper), () -> "one is " + paper);
        }
        return tag;
    }

    private static Tag biomes(final PalettedContainer<Holder<Biome>> biomes) {
        final List<Holder<Biome>> entries = new ArrayList<>();
        final long[] data = biomes.weft$pack(entries, PalettedContainer.Strategy.SECTION_BIOMES);
        if (entries.isEmpty()) {
            return null;
        }
        final ListTag palette = new ListTag();
        for (int i = 0; i < entries.size(); ++i) {
            if (!(entries.get(i) instanceof Holder.Reference<Biome> reference)) {
                return null; // the codec knows what to say
            }
            palette.add(StringTag.valueOf(reference.key().location().toString()));
        }
        return container(palette, data);
    }

    private static Tag container(final ListTag palette, final long[] data) {
        final CompoundTag tag = new CompoundTag();
        tag.put("palette", palette);
        if (data != null) {
            tag.put("data", new LongArrayTag(data));
        }
        return tag;
    }

    /**
     * Numbers the values of a storage in the order they come in.
     *
     * @param order receives the old numbers in the new order
     * @return per old number the new one + 1
     */
    public static int[] order(final long[] words, final int bits, final int size, final int known, final int[] order) {
        final int[] ids = new int[1 << bits];
        final int perWord = 64 / bits;
        final int mask = (1 << bits) - 1;
        int count = 0;
        long last = ~words[0];
        for (int i = 0, left = size; left > 0 && count < known; ++i, left -= perWord) {
            long word = words[i];
            if (word == last) {
                continue;
            }
            last = word;
            for (int j = Math.min(perWord, left); j > 0; --j, word >>>= bits) {
                final int id = (int) word & mask;
                if (ids[id] == 0) {
                    order[count] = id;
                    ids[id] = ++count;
                }
            }
        }
        return ids;
    }

    /** The storage with new numbers and another width. */
    public static long[] renumber(final long[] words, final int bits, final int size, final int[] ids, final int newBits) {
        final int perWord = 64 / bits;
        final int newPerWord = 64 / newBits;
        final int mask = (1 << bits) - 1;
        final long[] out = new long[(size + newPerWord - 1) / newPerWord];
        if (bits == newBits) {
            long last = 0L;
            long made = 0L;
            boolean any = false;
            for (int i = 0, left = size; left > 0; ++i, left -= perWord) {
                final long word = words[i];
                if (!any || word != last || left < perWord) {
                    long value = 0L;
                    for (int j = Math.min(perWord, left) - 1; j >= 0; --j) {
                        value = value << bits | ids[(int) (word >>> j * bits) & mask] - 1;
                    }
                    last = word;
                    made = value;
                    any = true;
                }
                out[i] = made;
            }
            return out;
        }
        int to = 0;
        int shift = 0;
        long value = 0L;
        for (int i = 0, left = size; left > 0; ++i, left -= perWord) {
            long word = words[i];
            for (int j = Math.min(perWord, left); j > 0; --j, word >>>= bits) {
                value |= (long) (ids[(int) word & mask] - 1) << shift;
                shift += newBits;
                if (shift + newBits > 64) {
                    out[to++] = value;
                    value = 0L;
                    shift = 0;
                }
            }
        }
        if (shift != 0) {
            out[to] = value;
        }
        return out;
    }
}

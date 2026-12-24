package weft.world;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Blocks, biomes and light of one section for the thread that saves the chunk. Paper copies all of them on the thread that ticks the chunk. Here
 * that thread hands over its own arrays and marks them as lent. Nobody writes into a lent array: whoever changes the section next gives the
 * section a copy first ({@link PalettedContainer}) or a new array anyway (light), so what is not changed is never copied. What belongs to the saving
 * thread was complete when it got it, through the queue of the executor, and does not change any more, so there is nothing to order or to check later.
 *
 * <p>The mark stays after the chunk is written, the next change of the section still copies once. Only for {@link LevelChunk}: generation writes into
 * the sections of other chunks in ways that do not ask for the mark.</p>
 *
 * <p>A plugin that takes the storage out of a {@link PalettedContainer} and writes into that is not seen. The world is right then too, but a block
 * can be in the file one save too early.</p>
 */
public final class LentSection {

    /** Exact: the same bytes on disk. */
    public static final Switch SWITCH = Switch.of("lentsections", true);
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int TRIES = 3;

    private final @Nullable LevelChunkSection from;
    private final PalettedContainer.@Nullable Data<BlockState> blocks;
    private final PalettedContainer.@Nullable Data<Holder<Biome>> biomes;
    private final long counts;
    private byte @Nullable [] blockLight;
    private byte @Nullable [] skyLight;
    private int blockLightState;
    private int skyLightState;

    /** The data is null for a section whose containers are not plain ones, then {@code from} is a copy already. */
    public LentSection(
        final @Nullable LevelChunkSection from, final PalettedContainer.@Nullable Data<BlockState> blocks,
        final PalettedContainer.@Nullable Data<Holder<Biome>> biomes, final long counts
    ) {
        this.from = from;
        this.blocks = blocks;
        this.biomes = biomes;
        this.counts = counts;
    }

    public static boolean lends(final ChunkAccess chunk) {
        return SWITCH.on() && chunk instanceof LevelChunk;
    }

    /** By the thread that ticks the chunk. {@code section} is null above and below the world, where only light is. */
    public static LentSection of(final @Nullable LevelChunkSection section, final SWMRNibbleArray blockLight, final SWMRNibbleArray skyLight) {
        final LentSection lent = section == null ? new LentSection(null, null, null, 0L) : section.weft$lend();
        blockLight.weft$lend(lent, false);
        skyLight.weft$lend(lent, true);
        return lent;
    }

    public void light(final boolean sky, final byte @Nullable [] data, final int state) {
        if (sky) {
            this.skyLight = data;
            this.skyLightState = state;
        } else {
            this.blockLight = data;
            this.blockLightState = state;
        }
    }

    /** About what the section holds in memory. */
    public long bytes() {
        return bytes(this.blocks) + bytes(this.biomes) + (this.blockLight == null ? 0L : this.blockLight.length) + (this.skyLight == null ? 0L : this.skyLight.length)
            + (this.from == null || this.blocks != null ? 0L : bytes(this.from.getStates()) + bytes(this.from.getBiomes()));
    }

    private static long bytes(final PalettedContainer.@Nullable Data<?> data) {
        return data == null ? 0L : (long)data.storage().getRaw().length << 3;
    }

    public static long bytes(final PalettedContainerRO<?> container) {
        return container instanceof final PalettedContainer<?> plain ? bytes(plain.data) : 0L;
    }

    // from here on by the thread that saves

    public @Nullable LevelChunkSection section() {
        return this.blocks == null ? this.from : new LevelChunkSection(this.from, this.blocks, this.biomes, this.counts);
    }

    /** Null as in Paper if the section is to be saved without a state of this light. */
    public SWMRNibbleArray.@Nullable SaveState light(final boolean sky) {
        return sky ? SWMRNibbleArray.weft$saveState(this.skyLight, this.skyLightState) : SWMRNibbleArray.weft$saveState(this.blockLight, this.blockLightState);
    }

    public static @Nullable DataLayer layer(final SWMRNibbleArray.@Nullable SaveState state) {
        return state == null || state.data == null ? null : new DataLayer(state.data);
    }

    /** What Paper would save at this moment, only to compare it. */
    public static @Nullable SerializableChunkData paper(final ServerLevel level, final ChunkAccess chunk) {
        return Weft.VERIFY && lends(chunk) ? SerializableChunkData.weft$copyOf(level, chunk, false) : null;
    }

    /**
     * @param before null or what {@link #paper} gave just before the chunk was lent
     * @param after the same just after it. Light changes on other threads all the time, so each part has to be as in one of the two. And the first of them
     *     creates the block entities that nobody has asked for yet, which moves them in the list, so their order does not count.
     */
    public static CompoundTag write(final SerializableChunkData chunk, final @Nullable SerializableChunkData before, final @Nullable SerializableChunkData after) {
        final CompoundTag tag = write(chunk);
        if (before != null && after != null) {
            final CompoundTag first = before.write(), second = after.write();
            Verify.check(
                "lentsections", isOneOf(first, second, tag, 3) || isOneOf(ordered(first), ordered(second), ordered(tag), 3),
                () -> "chunk " + chunk.chunkPos() + ": " + difference(ordered(second), ordered(tag))
            );
        }
        return tag;
    }

    /** A copy whose block entities are in the order of their places. */
    private static CompoundTag ordered(final CompoundTag tag) {
        final CompoundTag copy = tag.copy();
        copy.getList("block_entities", Tag.TAG_COMPOUND).sort(Comparator.comparingInt((final Tag entity) -> ((CompoundTag)entity).getInt("y"))
            .thenComparingInt(entity -> ((CompoundTag)entity).getInt("x")).thenComparingInt(entity -> ((CompoundTag)entity).getInt("z")));
        return copy;
    }

    /** @param depth how far down each part may choose on its own: the chunk, its list of sections, a section */
    private static boolean isOneOf(final @Nullable Tag before, final @Nullable Tag after, final @Nullable Tag tag, final int depth) {
        if (Objects.equals(before, tag) || Objects.equals(after, tag)) {
            return true;
        }
        if (depth > 0 && before instanceof final CompoundTag first && after instanceof final CompoundTag second && tag instanceof final CompoundTag all) {
            final Set<String> keys = new TreeSet<>(first.getAllKeys());
            keys.addAll(second.getAllKeys());
            keys.addAll(all.getAllKeys());
            return keys.stream().allMatch(key -> isOneOf(first.get(key), second.get(key), all.get(key), depth - 1));
        }
        if (depth > 0 && before instanceof final ListTag first && after instanceof final ListTag second && tag instanceof final ListTag all
            && first.size() == all.size() && second.size() == all.size()) {
            for (int i = 0; i < all.size(); ++i) {
                if (!isOneOf(first.get(i), second.get(i), all.get(i), depth - 1)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static CompoundTag write(final SerializableChunkData chunk) {
        for (int i = 1; ; ++i) {
            try {
                return chunk.write();
            } catch (final RuntimeException e) {
                // only possible if somebody writes into the storage itself at this moment, see above; it is complete a moment later
                if (i == TRIES || !SWITCH.enabled()) {
                    throw e;
                }
                LOGGER.warn("Chunk {} changed while it was saved, trying again", chunk.chunkPos(), e);
            }
        }
    }

    private static String difference(final Tag expected, final @Nullable Tag tag) {
        final StringBuilder names = new StringBuilder();
        if (expected instanceof final CompoundTag all && tag instanceof final CompoundTag other) {
            final Set<String> keys = new TreeSet<>(all.getAllKeys());
            keys.addAll(other.getAllKeys());
            for (final String key : keys) {
                if (!Objects.equals(all.get(key), other.get(key))) {
                    names.append(key).append(" (").append(all.contains(key) ? difference(all.get(key), other.get(key)) : "only here").append(") ");
                }
            }
        } else if (expected instanceof final ListTag all && tag instanceof final ListTag other && all.size() == other.size()) {
            for (int i = 0; i < all.size(); ++i) {
                if (!all.get(i).equals(other.get(i))) {
                    names.append(i).append(" (").append(difference(all.get(i), other.get(i))).append(") ");
                }
            }
        } else {
            final String before = expected.toString(), now = String.valueOf(tag);
            names.append(before, 0, Math.min(100, before.length())).append(" / ").append(now, 0, Math.min(100, now.length()));
        }
        return names.toString();
    }

    /** The lists are usually all missing. */
    public static @Nullable ShortList[] copyOf(final @Nullable ShortList[] lists) {
        final ShortList[] copy = new ShortList[lists.length];
        for (int i = 0; i < lists.length; ++i) {
            if (lists[i] != null) {
                copy[i] = new ShortArrayList(lists[i]);
            }
        }
        return copy;
    }
}

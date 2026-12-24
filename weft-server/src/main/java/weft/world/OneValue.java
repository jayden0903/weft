package weft.world;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;
import weft.Switch;

/**
 * Five of six containers of blocks and biomes hold one value: air, deepslate, plains. In Minecraft each has its own data and palette for that. Here
 * all containers with the same value have the same data, as if somebody had lent it to them ({@link LentSection}): who writes to a container
 * makes data of its own first.
 */
public final class OneValue {

    /** Exact: only who has which object is different. */
    private static final Switch SWITCH = Switch.of("onevalue", true);
    /** More than there are blocks and biomes that fill whole sections. Only against a plugin that makes new values all the time. */
    private static final int MOST = 2048;

    /** By the value itself. Never changed, a new value makes a new table. */
    private static volatile Reference2ObjectOpenHashMap<Object, Shared<?>> shared = new Reference2ObjectOpenHashMap<>();

    private record Shared<T>(IdMap<T> registry, PalettedContainer.Strategy strategy, PalettedContainer.Data<T> data) {
    }

    private OneValue() {
    }

    /** Data that holds nothing but the value and that nobody may write to. Null: the container has to make its own. */
    @SuppressWarnings("unchecked")
    public static <T> PalettedContainer.@Nullable Data<T> of(final IdMap<T> registry, final PalettedContainer.Strategy strategy, final @Nullable T value) {
        if (value == null || !SWITCH.on()) {
            return null;
        }
        Shared<?> found = shared.get(value);
        if (found == null) {
            found = add(registry, strategy, value);
        }
        return found != null && found.registry == registry && found.strategy == strategy ? (PalettedContainer.Data<T>)found.data : null;
    }

    private static synchronized <T> @Nullable Shared<?> add(final IdMap<T> registry, final PalettedContainer.Strategy strategy, final T value) {
        final Shared<?> there = shared.get(value);
        if (there != null || shared.size() >= MOST) {
            return there;
        }
        final Shared<T> added = new Shared<>(registry, strategy, PalettedContainer.weft$oneValue(registry, strategy, value));
        final Reference2ObjectOpenHashMap<Object, Shared<?>> table = new Reference2ObjectOpenHashMap<>(shared);
        table.put(value, added);
        shared = table;
        return added;
    }
}

package weft.save;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;
import org.apache.commons.io.FileUtils;

/** The statistics of a player as they were, in the order of their map: the text comes out as in {@code ServerStatsCounter.toJson}. */
public record PlayerStatistics(File file, Stat<?>[] keys, int[] values, int count) implements PlayerFiles.Write {

    /** On the thread that may read the player. */
    public static PlayerStatistics of(final File file, final Object2IntMap<Stat<?>> stats) {
        synchronized (stats) { // the map is one of Object2IntMaps.synchronize, whose iterators are not
            final int size = stats.size();
            final Stat<?>[] keys = new Stat<?>[size];
            final int[] values = new int[size];
            int count = 0;
            for (final Object2IntMap.Entry<Stat<?>> entry : stats.object2IntEntrySet()) {
                keys[count] = entry.getKey();
                values[count++] = entry.getIntValue();
            }
            return new PlayerStatistics(file, keys, values, count);
        }
    }

    @Override
    public Path path() {
        return this.file.toPath();
    }

    @Override
    public void write() {
        try {
            FileUtils.writeStringToFile(this.file, this.toJson());
        } catch (final IOException e) {
            LogUtils.getLogger().error("Couldn't save stats", e);
        }
    }

    String toJson() {
        final Map<StatType<?>, JsonObject> types = new HashMap<>();
        for (int i = 0; i < this.count; ++i) {
            types.computeIfAbsent(this.keys[i].getType(), type -> new JsonObject()).addProperty(key(this.keys[i]).toString(), this.values[i]);
        }
        final JsonObject stats = new JsonObject();
        for (final Map.Entry<StatType<?>, JsonObject> type : types.entrySet()) {
            stats.add(BuiltInRegistries.STAT_TYPE.getKey(type.getKey()).toString(), type.getValue());
        }
        final JsonObject all = new JsonObject();
        all.add("stats", stats);
        all.addProperty("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
        return all.toString();
    }

    private static <T> ResourceLocation key(final Stat<T> stat) {
        return stat.getType().getRegistry().getKey(stat.getValue());
    }
}

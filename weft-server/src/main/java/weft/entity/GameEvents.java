package weft.entity;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gameevent.GameEventListenerRegistry;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.world.GenericGameEvent;
import weft.Switch;

/**
 * Game events that nobody listens to. Every step and every flap of a wing asks the listeners (sculk sensors, wardens,
 * allays) of up to 27 sections, and Bukkit's event is created for it. Nearly always there is neither a plugin nor a listener.
 */
public final class GameEvents {

    public static final Switch SWITCH = Switch.of("gameevent", true);

    private GameEvents() {
    }

    /**
     * Whether nobody would hear a game event: no plugin listens to the Bukkit event, which could also change the radius, and
     * no section in range has a listener. The same sections as in {@code GameEventDispatcher.post}.
     */
    public static boolean isUnheard(final ServerLevel level, final Vec3 pos, final int radius) {
        if (!SWITCH.on() || GenericGameEvent.getHandlerList().getRegisteredListeners().length != 0) {
            return false;
        }
        final int x = Mth.floor(pos.x);
        final int y = Mth.floor(pos.y);
        final int z = Mth.floor(pos.z);
        final int minY = SectionPos.blockToSectionCoord(y - radius);
        final int maxY = SectionPos.blockToSectionCoord(y + radius);
        for (int chunkX = SectionPos.blockToSectionCoord(x - radius), maxX = SectionPos.blockToSectionCoord(x + radius); chunkX <= maxX; ++chunkX) {
            for (int chunkZ = SectionPos.blockToSectionCoord(z - radius), maxZ = SectionPos.blockToSectionCoord(z + radius); chunkZ <= maxZ; ++chunkZ) {
                final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
                if (chunk == null || !chunk.weft$hasGameEventListeners()) {
                    continue;
                }
                for (int section = minY; section <= maxY; ++section) {
                    final GameEventListenerRegistry registry = chunk.weft$listenerRegistryIfPresent(section);
                    if (registry != null && !registry.isEmpty()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}

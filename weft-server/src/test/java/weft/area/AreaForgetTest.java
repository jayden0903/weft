package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelTicks;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** Who is dead still points to the area in which it died, and items and plugins keep the dead. An area that is over must not keep all the others for them. */
class AreaForgetTest {

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private final ServerLevel level = Mockito.mock(ServerLevel.class);
    private final ServerPlayer player = Mockito.mock(ServerPlayer.class);
    private final Dolphin entity = Mockito.mock(Dolphin.class);

    @SuppressWarnings("unchecked")
    private Area area(final int id) throws ReflectiveOperationException {
        final ServerChunkCache source = Mockito.mock(ServerChunkCache.class);
        final Field map = ServerChunkCache.class.getField("chunkMap");
        map.setAccessible(true);
        map.set(source, Mockito.mock(ChunkMap.class));
        final LevelTicks<Block> blocks = Mockito.mock(LevelTicks.class);
        final LevelTicks<Fluid> fluids = Mockito.mock(LevelTicks.class);
        Mockito.when(this.level.getChunkSource()).thenReturn(source);
        Mockito.when(this.level.getBlockTicks()).thenReturn(blocks);
        Mockito.when(this.level.getFluidTicks()).thenReturn(fluids);
        return new Area(this.level, id, true);
    }

    private List<String> paths(final Object from) throws ReflectiveOperationException {
        final List<String> found = new ArrayList<>();
        this.walk(from, "area", new IdentityHashMap<>(), found);
        return found;
    }

    private List<String> pathsOrNone(final Object from) {
        try {
            return this.paths(from);
        } catch (final ReflectiveOperationException e) {
            return List.of(e.toString());
        }
    }

    private void walk(final Object at, final String path, final Map<Object, Object> seen, final List<String> found) throws ReflectiveOperationException {
        if (at == this.player || at == this.entity) {
            found.add(path); // every way, not only the first
            return;
        }
        if (at == null || at == this.level || at instanceof Enum<?> || seen.put(at, at) != null) {
            return;
        }
        if (at instanceof final Collection<?> all) {
            for (final Object one : all) {
                this.walk(one, path + "[]", seen, found);
            }
        } else if (at.getClass().isArray() && !at.getClass().getComponentType().isPrimitive()) {
            for (int i = 0; i < Array.getLength(at); ++i) {
                this.walk(Array.get(at, i), path + "[]", seen, found);
            }
        } else if (at.getClass().getName().matches("(weft|ca\\.spottedleaf|net\\.minecraft\\.world\\.level\\.entity)\\..*") && !Mockito.mockingDetails(at).isMock()) {
            for (Class<?> type = at.getClass(); type != null && !type.getName().startsWith("java."); type = type.getSuperclass()) {
                for (final Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive() && !Thread.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        this.walk(field.get(at), path + "." + field.getName(), seen, found);
                    }
                }
            }
        }
    }

    @Test
    void nobodyIsKept() throws ReflectiveOperationException {
        final Area area = this.area(1);
        final Area next = this.area(2);
        final List<ServerPlayer> players = new ArrayList<>(List.of(this.player));
        area.players = players;
        area.entities.add(this.entity);
        area.tracked.add(this.entity);
        area.idleScan().start(area.tracked.getRawDataUnchecked(), 1, area.view());
        final Field own = weft.net.ViewTracker.class.getDeclaredField("own");
        own.setAccessible(true);
        own.set(area.view(), new ArrayList<>(players));
        assertEquals(true, this.paths(area).size() >= 4, () -> "the test finds only " + this.pathsOrNone(area));
        area.join(next);
        area.forget();
        assertEquals(List.of(), this.paths(area));
        assertSame(next, area.current());
        assertEquals(true, area.ownsLists()); // whoever still has it goes on to the one that it has joined
    }

    /** Whoever lives on and is not written any more still has the cards of the area in which he was last. */
    @Test
    void theCardsOfAnAreaThatIsOverKeepNobody() throws ReflectiveOperationException {
        final Area area = this.area(4);
        area.entities.add(this.entity);
        final java.lang.reflect.Method of = weft.team.Cards.class.getDeclaredMethod("of", net.minecraft.world.level.entity.EntityTickList.class);
        of.setAccessible(true);
        final Object cards = of.invoke(null, area.entities);
        assertEquals(true, !this.paths(cards).isEmpty(), () -> "the test finds nobody");
        area.join(this.area(5));
        area.forget();
        assertEquals(List.of(), this.paths(cards));
    }

    @Test
    void afterThePassOfTheTrackerNobodyIsKept() throws ReflectiveOperationException {
        final Area area = this.area(3);
        final weft.net.IdleScan scan = new weft.net.IdleScan();
        final Field own = weft.net.ViewTracker.class.getDeclaredField("own");
        own.setAccessible(true);
        own.set(area.view(), List.of(this.player));
        scan.start(new net.minecraft.world.entity.Entity[]{this.entity}, 1, area.view());
        scan.finish();
        assertEquals(List.of(), this.paths(scan));
    }
}

package weft.area;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.entity.Unsafely;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** With many threads the second half of an area comes after the end of its tick, with one it is a part of it. Nothing that the next tick starts from may depend on that. */
class SecondHalfTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** How many ids the area asks for at each front. */
    private static List<Integer> wanted(final boolean later) throws ReflectiveOperationException {
        final AreaMap map = Unsafely.allocate(AreaMap.class);
        final Slate slate = new Slate();
        Unsafely.set(AreaMap.class, "slate", map, slate);
        final Area area = new Area(Unsafely.allocate(ServerLevel.class), 0, false);
        slate.begin(List.of(area));
        final SplittableRandom random = new SplittableRandom(7L);
        final List<Integer> all = new ArrayList<>();
        for (int tick = 0; tick < 2_000; ++tick) {
            all.add(slate.ids[0]);
            if (slate.ids[0] != 0) {
                area.giveEntityIds(slate.ids[0]);
                slate.ids[0] = 0;
            }
            area.readSlate(map);
            use(area, random.nextInt(12));
            final int second = random.nextInt(4) == 0 ? random.nextInt(60) : 0; // a player dies and drops what he has
            if (later) {
                area.writeSlate(map);
                use(area, second);
                slate.write(area);
            } else {
                use(area, second);
                area.writeSlate(map);
            }
        }
        return all;
    }

    private static void use(final Area area, final int ids) {
        for (int i = 0; i < ids; ++i) {
            area.nextEntityId();
        }
    }

    @Test
    void entityIdsDoNotDependOnTheNumberOfThreads() throws ReflectiveOperationException {
        assertEquals(wanted(false), wanted(true));
    }
}

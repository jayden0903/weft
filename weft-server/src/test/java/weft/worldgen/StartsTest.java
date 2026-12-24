package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.EndCityPieces;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import weft.entity.Unsafely;

/** Fortresses, strongholds and end cities count their pieces while they are planned: many threads at once plan the same ones as a single thread. */
class StartsTest {

    private static final int STARTS = 400;

    private static StructureTemplateManager templates;

    /** The game's own templates, without a server. */
    private static final class Templates extends StructureTemplateManager {
        private static final Map<ResourceLocation, StructureTemplate> LOADED = new ConcurrentHashMap<>();

        private Templates() {
            super(null, null, null, null);
        }

        @Override
        public StructureTemplate getOrCreate(final ResourceLocation id) {
            return LOADED.computeIfAbsent(id, name -> {
                final StructureTemplate template = new StructureTemplate();
                try (final InputStream in = Bootstrap.class.getResourceAsStream("/data/" + name.getNamespace() + "/structure/" + name.getPath() + ".nbt")) {
                    template.load(BuiltInRegistries.BLOCK, NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()));
                } catch (final java.io.IOException failed) {
                    throw new java.io.UncheckedIOException(failed);
                }
                return template;
            });
        }
    }

    @BeforeAll
    static void bootstrap() throws InstantiationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        templates = Unsafely.allocate(Templates.class);
    }

    static Stream<Arguments> kinds() {
        final IntFunction<String> fortress = seed -> {
            final RandomSource random = RandomSource.create(seed);
            final StructurePiecesBuilder pieces = new StructurePiecesBuilder();
            final NetherFortressPieces.StartPiece start = new NetherFortressPieces.StartPiece(random, 2, 2);
            pieces.addPiece(start);
            start.addChildren(start, pieces, random);
            while (!start.pendingChildren.isEmpty()) {
                start.pendingChildren.remove(random.nextInt(start.pendingChildren.size())).addChildren(start, pieces, random);
            }
            return text(pieces.build().pieces());
        };
        final IntFunction<String> stronghold = seed -> {
            final RandomSource random = RandomSource.create(seed);
            final StructurePiecesBuilder pieces = new StructurePiecesBuilder();
            StrongholdPieces.resetPieces();
            final StrongholdPieces.StartPiece start = new StrongholdPieces.StartPiece(random, 2, 2);
            pieces.addPiece(start);
            start.addChildren(start, pieces, random);
            while (!start.pendingChildren.isEmpty()) {
                start.pendingChildren.remove(random.nextInt(start.pendingChildren.size())).addChildren(start, pieces, random);
            }
            return text(pieces.build().pieces());
        };
        final IntFunction<String> city = seed -> {
            final RandomSource random = RandomSource.create(seed);
            final List<StructurePiece> pieces = new ArrayList<>();
            EndCityPieces.startHouseTower(templates, new BlockPos(0, 70, 0), Rotation.getRandom(random), pieces, random);
            return text(pieces);
        };
        return Stream.of(Arguments.of("fortress", fortress), Arguments.of("stronghold", stronghold), Arguments.of("end city", city));
    }

    private static String text(final List<StructurePiece> pieces) {
        final StringBuilder text = new StringBuilder();
        for (final StructurePiece piece : pieces) {
            text.append(piece.getClass().getSimpleName()).append(piece.getBoundingBox()).append(piece.getOrientation()).append('\n');
        }
        return text.toString();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kinds")
    void theSameOnManyThreads(final String kind, final IntFunction<String> plan) throws Exception {
        final List<String> alone = new ArrayList<>();
        for (int seed = 0; seed < STARTS; ++seed) {
            alone.add(plan.apply(seed));
        }
        assertTrue(alone.stream().distinct().count() > STARTS / 2, "the plans say nothing");
        final AtomicInteger next = new AtomicInteger();
        final AtomicInteger different = new AtomicInteger();
        final ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            final List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < 4; ++i) {
                running.add(threads.submit(() -> {
                    for (int at = next.getAndIncrement(); at < STARTS * 4; at = next.getAndIncrement()) {
                        String planned;
                        try {
                            planned = plan.apply(at % STARTS);
                        } catch (final RuntimeException failed) { // a list changed by another thread
                            planned = failed.toString();
                        }
                        if (!planned.equals(alone.get(at % STARTS))) {
                            different.incrementAndGet();
                        }
                    }
                }));
            }
            for (final Future<?> one : running) {
                one.get();
            }
        } finally {
            threads.shutdownNow();
        }
        assertEquals(0, different.get(), "of " + STARTS * 4 + " " + kind + " plans");
    }
}

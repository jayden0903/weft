package weft.net;

import ca.spottedleaf.moonrise.patches.chunk_system.util.ParallelSearchRadiusIteration;
import io.papermc.paper.adventure.PaperAdventure;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.network.config.SynchronizeRegistriesTask;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import weft.Switch;
import weft.entity.ItemCriteria;

/**
 * Does once at the end of the startup what only depends on the server and otherwise makes the main thread stop when the
 * first player joins: the tables of all packets, the order in which chunks are searched for every view distance, loading
 * classes, and compiling the code that handles all advancements and registries.
 */
public final class JoinWarmup {

    private static final Switch SWITCH = Switch.of("join.warmup", true);

    private static final Switch CLASSES = Switch.of("join.classes", true);
    private static final Switch PRACTICE = Switch.of("join.practice", true);
    private static final long PRACTICE_NANOS = 150_000_000L;

    private JoinWarmup() {
    }

    public static void run(final MinecraftServer server) {
        if (CLASSES.enabled()) {
            loadClasses();
        }
        if (SWITCH.enabled()) {
            // the first use of a class runs its static initializer, which does the work
            ConfigurationProtocols.CLIENTBOUND.id();
            GameProtocols.CLIENTBOUND_TEMPLATE.id();
            ParallelSearchRadiusIteration.getSearchIteration(0);
            try {
                new SynchronizeRegistriesTask(List.of(), server.registries()).handleResponse(List.of(), packet -> {});
            } catch (final RuntimeException exception) {
                // an element that cannot be written: must not stop the startup, Paper reports it to every player who joins
            }
        }
        if (PRACTICE.enabled()) {
            practise(server);
        }
    }

    /**
     * Repeats the longest parts of a login that have no effects, so that they are compiled before the first player comes:
     * the interpreter takes ten times as long.
     */
    private static void practise(final MinecraftServer server) {
        final List<KnownPack> packs = server.getResourceManager().listPacks().flatMap(pack -> pack.location().knownPackInfo().stream()).toList();
        final ServerAdvancementManager advancements = server.getAdvancements();
        // Otherwise loading would award it, or call code of a plugin.
        final boolean onlyRegisters = advancements.getAllAdvancements().stream().allMatch(advancement -> !advancement.value().criteria().isEmpty()
            && advancement.value().criteria().values().stream().allMatch(criterion -> criterion.trigger().getClass().getClassLoader() == MinecraftServer.class.getClassLoader()));
        final Path noFile = server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve("weft-none.json");
        final ItemStack stack = new ItemStack(Items.STONE);
        final long start = System.nanoTime();
        try {
            for (int i = 0; i < 50 && System.nanoTime() - start < PRACTICE_NANOS; ++i) {
                PaperAdventure.asVanilla(PaperAdventure.asAdventure(Component.translatable("multiplayer.player.joined", Component.literal("")).withStyle(ChatFormatting.YELLOW)));
                if (i % 4 == 0) {
                    new SynchronizeRegistriesTask(packs, server.registries()).handleResponse(packs, packet -> {});
                }
                if (onlyRegisters) {
                    final PlayerAdvancements player = new PlayerAdvancements(server.getFixerUpper(), server.getPlayerList(), advancements, noFile, null);
                    if ((Object) player.criterionData.get(CriteriaTriggers.INVENTORY_CHANGED) instanceof final ItemCriteria.Listeners listeners) {
                        listeners.candidates(stack);
                    }
                }
            }
        } catch (final RuntimeException exception) {
            // as above
        }
    }

    /** Loads and initializes the classes that were not used before the first player joins. The list comes from scripts/join-classes.sh. */
    private static void loadClasses() {
        try (final var lines = new BufferedReader(new InputStreamReader(JoinWarmup.class.getResourceAsStream("/weft/join-classes.txt"), StandardCharsets.UTF_8))) {
            for (String name; (name = lines.readLine()) != null; ) {
                try {
                    Class.forName(name);
                } catch (final ClassNotFoundException | LinkageError e) {
                    // renamed, or not on this system: whoever needs it will load it or report the error
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

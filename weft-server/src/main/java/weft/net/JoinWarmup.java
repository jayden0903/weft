package weft.net;

import ca.spottedleaf.moonrise.patches.chunk_system.util.ParallelSearchRadiusIteration;
import io.papermc.paper.adventure.PaperAdventure;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.network.config.SynchronizeRegistriesTask;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.entity.ItemCriteria;

/**
 * Does once after the startup what only depends on the server and otherwise makes the main thread stop when the
 * first player joins: the tables of all packets, the order in which chunks are searched for every view distance, loading
 * classes, and compiling the code that handles all advancements and registries.
 *
 * <p>The server is ready before that. A thread of its own reads the classes. Then the server thread initializes them and does everything once,
 * between ticks and as long as nobody is there: if two threads initialize classes that need each other, both wait for ever. What is left for the other
 * thread are the repetitions that make the compiler look at this code. They have no effects, and read nothing of a world.</p>
 *
 * <p>When a player comes, both stop and never go on. He finds what is done until then, and causes the rest himself as in Paper.</p>
 */
public final class JoinWarmup {

    private static final Switch SWITCH = Switch.of("join.warmup", true);

    private static final Switch CLASSES = Switch.of("join.classes", true);
    private static final Switch PRACTICE = Switch.of("join.practice", true);
    private static final long PRACTICE_NANOS = 500_000_000L;
    private static final int PRACTICE_ROUNDS = 100;
    private static final long MARGIN = 5_000_000L; // before the next tick

    /**
     * What the first plugin starts that looks at a block, in the middle of a tick: the first makes the text and the Bukkit object of all 27,000 states
     * (about 100 ms), the second the table of all block entities (about 20 ms). Rather now than with players in the game.
     */
    private static final String[] USED_BY_PLUGINS = {"org.bukkit.craftbukkit.block.data.CraftBlockData", "org.bukkit.craftbukkit.block.CraftBlockStates"};

    private static volatile boolean stopped;
    /** Null before {@link #start} and when there is nothing left to do. Server thread. */
    private static @Nullable JoinWarmup running;

    private final MinecraftServer server;
    private final ArrayDeque<Runnable> steps = new ArrayDeque<>(); // of the server thread, once loaded is open
    private final CountDownLatch loaded = new CountDownLatch(1);
    private final CountDownLatch doneOnce = new CountDownLatch(1);
    private @Nullable Practice practice; // before doneOnce

    private JoinWarmup(final MinecraftServer server) {
        this.server = server;
    }

    /** On the server thread, when the server is ready. */
    public static void start(final MinecraftServer server) {
        if (stopped || !CLASSES.enabled() && !SWITCH.enabled() && !PRACTICE.enabled()) {
            return;
        }
        final JoinWarmup warmup = new JoinWarmup(server);
        running = warmup;
        final Thread thread = new Thread(warmup::beside, "Weft join warm-up");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /** Somebody logs in, or the server stops. Any thread. */
    public static void stop() {
        if (!stopped) {
            stopped = true;
        }
    }

    /** Between two ticks, on the server thread. */
    public static void step(final MinecraftServer server) {
        final JoinWarmup warmup = running;
        if (warmup == null) {
            return;
        }
        if (stopped) {
            running = null;
            warmup.doneOnce.countDown();
            return;
        }
        if (warmup.loaded.getCount() != 0L) {
            return;
        }
        while (System.nanoTime() < server.weft$nextTickTime() - MARGIN && !stopped) {
            final Runnable step = warmup.steps.poll();
            if (step == null) {
                running = null;
                warmup.doneOnce.countDown();
                return;
            }
            step.run();
        }
    }

    private void beside() {
        final List<Class<?>> classes = CLASSES.enabled() ? loadClasses() : List.of();
        for (final Class<?> loaded : classes) {
            this.steps.add(() -> initialize(loaded));
        }
        if (SWITCH.enabled()) {
            // the first use of a class runs its static initializer, which does the work
            this.steps.add(() -> ConfigurationProtocols.CLIENTBOUND.id());
            this.steps.add(() -> GameProtocols.CLIENTBOUND_TEMPLATE.id());
            this.steps.add(() -> ParallelSearchRadiusIteration.getSearchIteration(0));
        }
        if (PRACTICE.enabled()) {
            this.steps.add(() -> this.practice = new Practice(this.server));
            this.steps.add(() -> this.practice.registries());
            this.steps.add(() -> this.practice.player());
        }
        if (CLASSES.enabled()) {
            for (final String name : USED_BY_PLUGINS) { // last, they take longest
                final Class<?> loaded = load(name);
                if (loaded != null) this.steps.add(() -> initialize(loaded));
            }
        }
        this.loaded.countDown();
        try {
            this.doneOnce.await();
        } catch (final InterruptedException e) {
            return;
        }
        final Practice practice = this.practice;
        final long start = System.nanoTime();
        for (int i = 0; practice != null && i < PRACTICE_ROUNDS && !stopped && System.nanoTime() - start < PRACTICE_NANOS; ++i) {
            if (i % 4 == 0) {
                practice.registries();
            }
            practice.player();
        }
    }

    /**
     * The longest parts of a login that have no effects: the interpreter takes ten times as long. What it needs from the server is read by the
     * server thread. The registries and advancements are replaced and not changed when they are loaded again, except for tags, and then this fails or not
     * without anybody noticing.
     */
    private static final class Practice {

        private final MinecraftServer server;
        private final List<KnownPack> packs;
        private final LayeredRegistryAccess<RegistryLayer> registries;
        private final ServerAdvancementManager advancements;
        private final boolean onlyRegisters;
        private final Path noFile;
        private final ItemStack stack = new ItemStack(Items.STONE);

        Practice(final MinecraftServer server) {
            this.server = server;
            this.packs = server.getResourceManager().listPacks().flatMap(pack -> pack.location().knownPackInfo().stream()).toList();
            this.registries = server.registries();
            this.advancements = server.getAdvancements();
            // Otherwise loading would award it, or call code of a plugin.
            this.onlyRegisters = this.advancements.getAllAdvancements().stream().allMatch(advancement -> !advancement.value().criteria().isEmpty()
                && advancement.value().criteria().values().stream().allMatch(criterion -> criterion.trigger().getClass().getClassLoader() == MinecraftServer.class.getClassLoader()));
            this.noFile = server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve("weft-none.json");
        }

        void registries() {
            try {
                new SynchronizeRegistriesTask(this.packs, this.registries).handleResponse(this.packs, packet -> {});
            } catch (final RuntimeException e) {
                // an element that cannot be written: Paper reports it to every player who joins
            }
        }

        void player() {
            try {
                PaperAdventure.asVanilla(PaperAdventure.asAdventure(Component.translatable("multiplayer.player.joined", Component.literal("")).withStyle(ChatFormatting.YELLOW)));
                if (this.onlyRegisters) {
                    final PlayerAdvancements player = new PlayerAdvancements(this.server.getFixerUpper(), this.server.getPlayerList(), this.advancements, this.noFile, null);
                    if ((Object) player.criterionData.get(CriteriaTriggers.INVENTORY_CHANGED) instanceof final ItemCriteria.Listeners listeners) {
                        listeners.candidates(this.stack);
                    }
                }
            } catch (final RuntimeException e) {
                // as above
            }
        }
    }

    /** Reads and checks the classes that were not used before the first player joins, without running anything of them. The list comes from scripts/join-classes.sh. */
    private static List<Class<?>> loadClasses() {
        final List<Class<?>> classes = new ArrayList<>();
        try (final var lines = new BufferedReader(new InputStreamReader(JoinWarmup.class.getResourceAsStream("/weft/join-classes.txt"), StandardCharsets.UTF_8))) {
            for (String name; (name = lines.readLine()) != null && !stopped; ) {
                final Class<?> loaded = load(name);
                if (loaded != null) classes.add(loaded);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return classes;
    }

    private static @Nullable Class<?> load(final String name) {
        try {
            final Class<?> loaded = Class.forName(name, false, JoinWarmup.class.getClassLoader());
            loaded.getDeclaredConstructors(); // has the class linked
            return loaded;
        } catch (final ClassNotFoundException | LinkageError e) {
            return null; // renamed, or not on this system: whoever needs it will load it or report the error
        }
    }

    private static void initialize(final Class<?> loaded) {
        try {
            Class.forName(loaded.getName(), true, loaded.getClassLoader());
        } catch (final ClassNotFoundException | LinkageError e) {
            // as above
        }
    }
}

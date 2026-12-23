package weft.lane;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Looks at the server thread and the network threads every 10 ms and finds code of plugins that nobody announced: called by the server
 * itself (entities, goals, menus of plugins) or as handler in a connection's pipeline. Rows of kind "sampled": calls = samples, nanos = share of the time.
 */
final class PluginSampler {

    private static final long PERIOD = 10L;
    private static Map<String, PluginCount.Row> rows = new HashMap<>();
    private static int samples;
    private static long since = System.nanoTime();

    private PluginSampler() {
    }

    static void start(final Thread main) {
        final Thread thread = new Thread(() -> run(main), "Weft plugin sampler");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run(final Thread main) {
        List<Thread> threads = List.of();
        for (int round = 0; ; ++round) {
            try {
                Thread.sleep(PERIOD);
            } catch (final InterruptedException e) {
                return;
            }
            if (round % 500 == 0) {
                threads = new ArrayList<>();
                final Thread[] all = new Thread[Thread.activeCount() + 100];
                ThreadGroup group = main.getThreadGroup();
                while (group.getParent() != null) group = group.getParent();
                final int count = group.enumerate(all, true);
                for (int i = 0; i < count; ++i) if (all[i].getName().startsWith("Netty")) threads.add(all[i]);
            }
            look(main.getStackTrace(), true);
            for (final Thread thread : threads) if (thread.getState() == Thread.State.RUNNABLE) look(thread.getStackTrace(), false);
            synchronized (PluginSampler.class) {
                ++samples;
            }
        }
    }

    private static String plugin(final String name) {
        final String plugin = PluginWeave.CLASSES.get(name);
        return plugin != null ? plugin : name.startsWith("me.lucko.luckperms.") ? "LuckPerms" : null;
    }

    /** Around tasks and commands the counters stand beside the call, not in its stack. */
    private static boolean counted(final String name, final String method) {
        return name.equals("weft.lane.PluginCount") && (method.equals("call") || method.equals("hand"))
            || method.equals("weft$count")
            || name.startsWith("io.papermc.paper.threadedregions.scheduler.Folia")
            || name.startsWith("io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode");
    }

    private static void look(final StackTraceElement[] stack, final boolean main) {
        if (main) {
            boolean known = false;
            for (int i = stack.length - 1; i >= 0; --i) { // from the outside: who called the plugin?
                final String name = stack[i].getClassName();
                known |= counted(name, stack[i].getMethodName());
                final String plugin = plugin(name);
                if (plugin != null) {
                    // what the counters time is sampled too: the difference shows how far the samples can be trusted
                    if (known) add(plugin, "known", "", PluginCount.phase); else add(plugin, "server", name + "." + stack[i].getMethodName(), PluginCount.phase);
                    return;
                }
            }
            return;
        }
        for (final StackTraceElement element : stack) { // from the inside: whose code is this?
            final String name = element.getClassName();
            final String plugin = plugin(name);
            if (plugin != null) {
                add(plugin, "network", "", PluginCount.ELSEWHERE);
                return;
            }
            if (name.startsWith("net.minecraft.") || name.startsWith("io.netty.channel.") || name.startsWith("io.netty.handler.")) return;
        }
    }

    private static synchronized void add(final String plugin, final String kind, final String name, final int phase) {
        ++rows.computeIfAbsent(plugin + '\t' + kind + '\t' + name, key -> new PluginCount.Row(plugin, "sampled " + kind, name, phase)).calls;
    }

    static synchronized Map<String, PluginCount.Row> rows(final int ticks) {
        final Map<String, PluginCount.Row> result = rows;
        final long now = System.nanoTime();
        for (final PluginCount.Row row : result.values()) {
            row.timed = row.calls;
            row.nanos = row.own = samples == 0 ? 0L : (now - since) * row.calls / samples;
        }
        rows = new HashMap<>();
        samples = 0;
        since = now;
        return result;
    }
}

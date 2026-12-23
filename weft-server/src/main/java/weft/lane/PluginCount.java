package weft.lane;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.block.CraftBlockState;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.hanging.HangingEvent;
import org.bukkit.event.inventory.InventoryEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.vehicle.VehicleEvent;
import org.bukkit.event.world.ChunkEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.slf4j.Logger;

/**
 * What plugins do on this server, with {@code -Dweft.plugins.count=true}: for each plugin and each event type, task and command how often it
 * is called, how long it takes, in which part of the tick, and how far it reaches from the place of its event. Every
 * {@code -Dweft.plugins.window} ticks (600) the sums go to {@code weft-plugins.tsv} in the server folder.
 *
 * <p>Calls into the API and into server classes are seen where they are written in the code of the plugin: {@link PluginWeave} puts a
 * call of {@link #touch} before them. These are only looked at in every eighth tick, and the time only counts in the others. Code that a
 * plugin loads with a class loader of its own (LuckPerms does) is timed but not woven. {@link PluginSampler} finds what the server calls
 * without event or task, for example the turns of a plugin's own entities or handlers in the network pipeline.</p>
 */
public final class PluginCount {

    public static final boolean ON = Boolean.getBoolean("weft.plugins.count");
    static final Logger LOGGER = LogUtils.getLogger();
    private static final int WINDOW = Integer.getInteger("weft.plugins.window", 600);
    private static final int EVERY = 8;

    /** Parts of a tick. */
    public static final int BETWEEN = 0, FRONT = 1, WORLD = 2, PLAYERS = 3, ELSEWHERE = 4;
    private static final String[] PHASES = {"between", "front", "world", "players", "other thread"};
    /** How far a call reaches. The areas of the design are at least 64 blocks apart. */
    static final int NOTHING = 0, OWN = 1, HERE = 2, NEAR = 3, FAR = 4, ALL = 5;
    private static final String[] REACH = {"nothing", "own", "within16", "within64", "farther", "everything"};

    static int phase = BETWEEN;
    private static Thread main;
    static boolean recording;
    private static int ticks, playerTicks, loggedAt;
    private static long clock; // what two readings of the clock take

    private static final Map<String, Row> ROWS = new HashMap<>();
    private static final Reference2ObjectOpenHashMap<RegisteredListener, Row[]> LISTENERS = new Reference2ObjectOpenHashMap<>();
    private static final Reference2ObjectOpenHashMap<Class<?>, String> NAMES = new Reference2ObjectOpenHashMap<>();

    private PluginCount() {
    }

    static final class Row {
        final String plugin, kind, name;
        final int phase;
        Class<?> type;
        long calls, timed, nanos, own, skipped;
        long recorded, server, players;
        final long[] reach = new long[REACH.length];
        final Object2IntOpenHashMap<String> beyond = new Object2IntOpenHashMap<>();

        Row(final String plugin, final String kind, final String name, final int phase) {
            this.plugin = plugin;
            this.kind = kind;
            this.name = name;
            this.phase = phase;
        }
    }

    /** One running call of a plugin on the server thread. */
    private static final class Frame {
        Row row;
        long start, inner;
        boolean timed;
        int reach;
        boolean server, players, placed;
        Object own, own2;
        Object level;
        int x, z;
    }

    private static Frame[] frames = new Frame[16];
    private static int depth;

    // ---- where the tick is

    public static void phase(final int now) {
        phase = now;
        if (now != FRONT) {
            return;
        }
        if (main == null) {
            main = Thread.currentThread();
            long least = Long.MAX_VALUE;
            for (int round = 0; round < 200; ++round) {
                final long from = System.nanoTime();
                for (int i = 0; i < 1000; ++i) System.nanoTime();
                least = Math.min(least, System.nanoTime() - from);
            }
            clock = least / 1000;
            PluginSampler.start(main);
        }
        playerTicks += Bukkit.getOnlinePlayers().size();
        if (++ticks >= WINDOW) {
            write();
        }
        recording = ticks % EVERY == 0;
    }

    // ---- calls

    /** In place of {@code registration.callEvent(event)}. */
    public static void call(final RegisteredListener listener, final Event event) throws EventException {
        if (event.isAsynchronous() || Thread.currentThread() != main) {
            final long start = System.nanoTime();
            try {
                listener.callEvent(event);
            } finally {
                other(listener.getPlugin(), "event", eventName(event), System.nanoTime() - start);
            }
            return;
        }
        Row[] rows = LISTENERS.get(listener);
        if (rows == null) {
            LISTENERS.put(listener, rows = new Row[PHASES.length]);
        }
        Row row = rows[phase];
        if (row == null || row.type != event.getClass()) {
            row = row(listener.getPlugin().getName(), "event", eventName(event), phase);
            row.type = event.getClass();
            rows[phase] = row;
        }
        if (listener.isIgnoringCancelled() && event instanceof final Cancellable cancellable && cancellable.isCancelled()) {
            ++row.skipped;
            return;
        }
        final Frame frame = begin(row, event);
        try {
            listener.callEvent(event);
        } finally {
            end(frame);
        }
    }

    /** Around a task or a command. The answer goes to {@link #end(Object)}. */
    public static Object begin(final Plugin plugin, final String kind, final Object code) {
        final String name = plugin.getName();
        if (Thread.currentThread() != main) {
            return new Object[]{plugin, kind, className(code), System.nanoTime()};
        }
        return begin(row(name, kind, className(code), phase), null);
    }

    public static Object begin(final Command command) {
        if (!(command instanceof final PluginIdentifiableCommand of) || Thread.currentThread() != main) return null;
        return begin(row(of.getPlugin().getName(), "command", command.getName(), phase), null);
    }

    /** In place of {@code channel.eventLoop().execute(task)}: ProtocolLib puts its own channel there and runs its listeners in this call. */
    public static void hand(final io.netty.channel.Channel channel, final Runnable task) {
        final String plugin = Thread.currentThread() == main ? PluginWeave.CLASSES.get(channel.getClass().getName()) : null;
        if (plugin == null) {
            channel.eventLoop().execute(task);
            return;
        }
        final Frame frame = begin(row(plugin, "server", "packet handed to its channel", phase), null);
        try {
            channel.eventLoop().execute(task);
        } finally {
            end(frame);
        }
    }

    public static void end(final Object call) {
        if (call instanceof final Frame frame) {
            end(frame);
        } else if (call instanceof final Object[] other) {
            other((Plugin) other[0], (String) other[1], (String) other[2], System.nanoTime() - (Long) other[3]);
        }
    }

    private static Frame begin(final Row row, final Event event) {
        if (depth == frames.length) frames = java.util.Arrays.copyOf(frames, depth * 2);
        Frame frame = frames[depth];
        if (frame == null) frame = frames[depth] = new Frame();
        ++depth;
        frame.row = row;
        frame.inner = 0L;
        frame.reach = NOTHING;
        frame.server = frame.players = frame.placed = false;
        frame.own = frame.own2 = frame.level = null;
        frame.timed = !recording;
        if (recording && event != null) origin(frame, event);
        ++row.calls;
        frame.start = System.nanoTime();
        return frame;
    }

    private static void end(final Frame frame) {
        final long took = Math.max(0L, System.nanoTime() - frame.start - clock);
        // an exception may have left inner frames behind
        while (depth > 0 && frames[--depth] != frame) ;
        if (depth > 0) frames[depth - 1].inner += took + clock;
        final Row row = frame.row;
        if (frame.timed) {
            ++row.timed;
            row.nanos += took;
            row.own += Math.max(0L, took - frame.inner);
        } else {
            ++row.recorded;
            ++row.reach[frame.reach];
            if (frame.server) ++row.server;
            if (frame.players) ++row.players;
            // what a plugin causes inside another plugin's call stays with the inner one
        }
        frame.own = frame.own2 = frame.level = null;
    }

    private static Row row(final String plugin, final String kind, final String name, final int phase) {
        return ROWS.computeIfAbsent(plugin + '\t' + kind + '\t' + name + '\t' + phase, key -> new Row(plugin, kind, name, phase));
    }

    private static final Map<String, Row> OTHERS = new HashMap<>();

    private static void other(final Plugin plugin, final String kind, final String name, final long took) {
        synchronized (OTHERS) {
            final Row row = OTHERS.computeIfAbsent(plugin.getName() + '\t' + kind + '\t' + name, key -> new Row(plugin.getName(), kind, name, ELSEWHERE));
            ++row.calls;
            ++row.timed;
            row.nanos += took;
            row.own += took;
        }
    }

    private static String eventName(final Event event) {
        return event.getClass().getSimpleName();
    }

    private static String className(final Object code) {
        final Class<?> type = code instanceof final Class<?> c ? c : code.getClass();
        synchronized (NAMES) {
            return NAMES.computeIfAbsent(type, c -> {
                final String name = ((Class<?>) c).getName();
                final int lambda = name.indexOf("$$Lambda");
                return lambda < 0 ? name : name.substring(0, lambda) + "$$Lambda";
            });
        }
    }

    // ---- reach

    private static void origin(final Frame frame, final Event event) {
        switch (event) {
            case PlayerEvent e -> own(frame, e.getPlayer());
            case EntityDamageByEntityEvent e -> {
                own(frame, e.getEntity());
                frame.own2 = ((CraftEntity) e.getDamager()).getHandleRaw();
            }
            case EntityEvent e -> own(frame, e.getEntity());
            case BlockEvent e -> own(frame, e.getBlock());
            case VehicleEvent e -> own(frame, e.getVehicle());
            case HangingEvent e -> own(frame, e.getEntity());
            case InventoryMoveItemEvent e -> own(frame, e.getInitiator().getLocation());
            case InventoryPickupItemEvent e -> own(frame, e.getItem());
            case InventoryEvent e -> own(frame, e.getView().getPlayer());
            case ChunkEvent e -> own(frame, new Location(e.getWorld(), (e.getChunk().getX() << 4) + 8, 0, (e.getChunk().getZ() << 4) + 8));
            default -> {
                if (event instanceof final io.papermc.paper.event.entity.EntityMoveEvent e) own(frame, e.getEntity());
            }
        }
    }

    private static void own(final Frame frame, final Object thing) {
        switch (thing) {
            case CraftEntity e -> {
                final Entity entity = e.getHandleRaw();
                frame.own = entity;
                place(frame, entity.level(), entity.getBlockX(), entity.getBlockZ());
            }
            case CraftBlock b -> {
                frame.own = b.getPosition();
                place(frame, b.getHandle().getMinecraftWorld(), b.getX(), b.getZ());
            }
            case Location l when l.getWorld() != null -> {
                frame.own = new BlockPos(l.getBlockX(), l.getBlockY(), l.getBlockZ());
                place(frame, ((CraftWorld) l.getWorld()).getHandle(), l.getBlockX(), l.getBlockZ());
            }
            case null, default -> {
            }
        }
    }

    private static void place(final Frame frame, final Object level, final int x, final int z) {
        frame.level = level;
        frame.x = x;
        frame.z = z;
        frame.placed = true;
    }

    /** Woven into the code of plugins before a call on something of the server. */
    public static void touch(final Object thing, final String method) {
        if (recording && thing != null && Thread.currentThread() == main && depth > 0) look(frames[depth - 1], thing, method);
    }

    /** The same for a call of a world with a place as arguments. */
    public static void touchAt(final Object world, final int x, final int z, final String method) {
        if (recording && Thread.currentThread() == main && depth > 0 && world instanceof final CraftWorld w) {
            final int shift = method.contains("Chunk") ? 4 : 0;
            at(frames[depth - 1], w.getHandle(), x << shift, z << shift, null, method);
        }
    }

    private static void look(final Frame frame, final Object thing, final String method) {
        if (thing instanceof final Entity entity) {
            frame.server = true;
            at(frame, entity.level(), entity.getBlockX(), entity.getBlockZ(), entity, method);
        } else if (thing instanceof final Level level) {
            frame.server = true;
            if (method.startsWith("getEntities") || method.equals("players")) reach(frame, ALL, method);
        } else if (thing instanceof final BlockEntity block) {
            frame.server = true;
            at(frame, block.getLevel(), block.getBlockPos().getX(), block.getBlockPos().getZ(), block.getBlockPos(), method);
        } else if (thing instanceof final net.minecraft.world.level.chunk.ChunkAccess chunk) {
            frame.server = true;
            at(frame, frame.placed && !(chunk instanceof net.minecraft.world.level.chunk.LevelChunk) ? frame.level : ((net.minecraft.world.level.chunk.LevelChunk) chunk).level, chunk.getPos().getMiddleBlockX(), chunk.getPos().getMiddleBlockZ(), null, method);
        } else if (thing.getClass().getName().startsWith("net.minecraft.")) {
            frame.server = true;
        } else if (FREE.contains(method)) {
            return;
        } else if (thing instanceof final CraftEntity e) {
            final Entity entity = e.getHandleRaw();
            at(frame, entity.level(), entity.getBlockX(), entity.getBlockZ(), entity, method);
        } else if (thing instanceof final CraftBlock b) {
            at(frame, b.getHandle().getMinecraftWorld(), b.getX(), b.getZ(), b.getPosition(), method);
        } else if (thing instanceof final CraftBlockState b) {
            if (b.isPlaced() && !SNAPSHOT.contains(method)) at(frame, b.getWorldHandle().getMinecraftWorld(), b.getX(), b.getZ(), b.getPosition(), method);
        } else if (thing instanceof final org.bukkit.craftbukkit.CraftChunk c) {
            at(frame, c.getCraftWorld().getHandle(), (c.getX() << 4) + 8, (c.getZ() << 4) + 8, null, method);
        } else if (thing instanceof final Location l) {
            if (l.getWorld() instanceof final CraftWorld w && (method.startsWith("getNearby") || method.equals("getChunk") || method.startsWith("getHighest"))) {
                at(frame, w.getHandle(), l.getBlockX(), l.getBlockZ(), null, "Location." + method);
            }
        } else if (thing instanceof World) {
            if (WHOLE_WORLD.contains(method)) reach(frame, ALL, method);
            else if (method.equals("getPlayers")) frame.players = true;
        } else if (thing instanceof final Inventory inventory) {
            final Location place = inventory.getLocation();
            if (inventory instanceof final org.bukkit.craftbukkit.inventory.CraftInventoryPlayer own && own.getHolder() instanceof final CraftEntity holder) look(frame, holder, "Inventory." + method);
            else if (place != null && place.getWorld() instanceof final CraftWorld w) at(frame, w.getHandle(), place.getBlockX(), place.getBlockZ(), new BlockPos(place.getBlockX(), place.getBlockY(), place.getBlockZ()), "Inventory." + method);
        } else if (thing instanceof org.bukkit.Server) {
            serverCall(frame, method);
        }
    }

    /** Woven before static calls of {@link Bukkit}. */
    public static void touchServer(final String method) {
        if (recording && Thread.currentThread() == main && depth > 0) serverCall(frames[depth - 1], method);
    }

    private static void serverCall(final Frame frame, final String method) {
        if (method.equals("getOnlinePlayers") || method.equals("matchPlayer")) frame.players = true;
    }

    private static void at(final Frame frame, final Object level, final int x, final int z, final Object thing, final String method) {
        if (!frame.placed) { // a task or a command has no event: the first thing it touches is its place
            place(frame, level, x, z);
            frame.own = thing;
        }
        if (thing != null && (thing == frame.own || thing == frame.own2 || !(thing instanceof Entity) && thing.equals(frame.own) && level == frame.level)) {
            reach(frame, OWN, null);
            return;
        }
        if (level != frame.level) {
            reach(frame, FAR, method);
            return;
        }
        final int distance = Math.max(Math.abs(x - frame.x), Math.abs(z - frame.z));
        reach(frame, distance <= 16 ? HERE : distance <= 64 ? NEAR : FAR, method);
    }

    private static void reach(final Frame frame, final int reach, final String method) {
        if (reach > frame.reach) frame.reach = reach;
        if (reach >= NEAR && frame.row.beyond.size() < 40) frame.row.beyond.addTo(REACH[reach] + ':' + method, 1);
    }

    /** What nobody can change during a tick, or what goes to a connection only. */
    private static final java.util.Set<String> FREE = java.util.Set.of("getName", "getUniqueId", "getEntityId", "getServer", "getWorld", "hashCode", "equals", "toString",
        "sendMessage", "sendActionBar", "sendRawMessage", "sendTitle", "showTitle", "sendPlayerListHeaderAndFooter", "playSound", "spigot", "hasPermission", "isOp", "isPermissionSet",
        "isOnline", "getScheduler", "hasMetadata", "getMetadata", "setMetadata", "getAddress", "locale", "getLocale", "getPlayerProfile", "getMinHeight", "getMaxHeight",
        "getX", "getY", "getZ", "getState", "getHandle", "getRelative", "getBlock", "getBlockKey");
    /** Methods of a block's snapshot that go to the world after all. */
    private static final java.util.Set<String> SNAPSHOT = java.util.Set.of("getType", "getBlockData", "getData", "getRawData", "setType", "setBlockData", "getLocation", "getLine", "line", "getSide", "getOwningPlayer");
    private static final java.util.Set<String> WHOLE_WORLD = java.util.Set.of("getEntities", "getLivingEntities", "getEntitiesByClass", "getEntitiesByClasses", "getLoadedChunks");

    // ---- result

    private static void write() {
        final Path file = Path.of("weft-plugins.tsv");
        final boolean fresh = !Files.exists(file) || loggedAt == 0;
        final int window = ++loggedAt;
        try (BufferedWriter out = fresh ? Files.newBufferedWriter(file) : Files.newBufferedWriter(file, java.nio.file.StandardOpenOption.APPEND)) {
            if (fresh) {
                out.write("window\tticks\tplayerticks\tplugin\tkind\tname\tphase\tcalls\tskipped\ttimed\tnanos\tself\trecorded\tserver\tplayers\t" + String.join("\t", REACH) + "\tbeyond\n");
            }
            synchronized (OTHERS) {
                for (final Map<String, Row> rows : java.util.List.of(ROWS, OTHERS, PluginSampler.rows(ticks))) {
                    for (final Row row : rows.values()) {
                        if (row.calls + row.skipped == 0) continue;
                        out.write(window + "\t" + ticks + "\t" + playerTicks + "\t" + row.plugin + "\t" + row.kind + "\t" + row.name + "\t" + PHASES[row.phase] + "\t" + row.calls + "\t" + row.skipped
                            + "\t" + row.timed + "\t" + row.nanos + "\t" + row.own + "\t" + row.recorded + "\t" + row.server + "\t" + row.players + "\t"
                            + java.util.Arrays.stream(row.reach).mapToObj(Long::toString).collect(Collectors.joining("\t")) + "\t"
                            + row.beyond.object2IntEntrySet().stream().sorted((a, b) -> b.getIntValue() - a.getIntValue()).limit(8).map(e -> e.getKey() + "=" + e.getIntValue()).collect(Collectors.joining(",")) + "\n");
                    }
                }
                OTHERS.clear();
            }
        } catch (final IOException e) {
            LOGGER.warn("Could not write {}", file, e);
        }
        if (fresh) {
            LOGGER.info(String.format(Locale.ROOT, "[weft] counting plugins, sums go to %s every %d ticks, reading the clock takes %d ns", file.toAbsolutePath(), WINDOW, clock));
        }
        ROWS.clear();
        LISTENERS.clear();
        ticks = playerTicks = 0;
    }
}

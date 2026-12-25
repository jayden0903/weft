package weft.compat.grim;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import weft.net.PacketWatcher;

/**
 * Which of the listeners in GrimAC does something with a packet that is sent. All others ask it for its type and return. Made from the class
 * files of the version in {@link PassPart}, whose sums are compared before any of this is used.
 *
 * <p>One of these belongs to one list of listeners. A single one that is not known, and nothing is left out for anybody.</p>
 */
public final class Listeners {

    private static final String PACKAGE = "ac.grim.grimac.";

    /**
     * Class: the types of packets that it acts on. With a star: only if the packet is about the player himself or what he rides, whose number
     * comes first in the packet; for any other it reads the packet at most. With a plus: it can be told what is in the packet, see {@link Moves}.
     */
    private static final String TABLE = """
        events.packets.BedStateTracker: USE_BED ENTITY_ANIMATION*
        events.packets.PacketBlockAction: BLOCK_ACTION
        events.packets.PacketEntityAction:
        events.packets.PacketHidePlayerInfo: PLAYER_INFO PLAYER_INFO_UPDATE
        events.packets.PacketPingListener: WINDOW_CONFIRMATION PING
        events.packets.PacketPlayerAttack:
        events.packets.PacketPlayerCooldown: SET_COOLDOWN
        events.packets.PacketPlayerDigging:
        events.packets.PacketPlayerJoinQuit:
        events.packets.PacketPlayerRespawn: JOIN_GAME RESPAWN UPDATE_HEALTH
        events.packets.PacketPlayerSteer:
        events.packets.PacketPlayerTick:
        events.packets.PacketPluginMessage:
        events.packets.PacketSelfMetadataListener: ENTITY_METADATA*
        events.packets.PacketServerPlayerRotation: PLAYER_ROTATION
        events.packets.PacketServerTags: TAGS
        events.packets.PacketServerTeleport: VEHICLE_MOVE PLAYER_POSITION_AND_LOOK
        events.packets.ProxyAlertMessenger:
        events.packets.worldreader.PacketWorldReaderEighteen: MAP_CHUNK_BULK ACKNOWLEDGE_PLAYER_DIGGING BLOCK_CHANGE MULTI_BLOCK_CHANGE UNLOAD_CHUNK CHANGE_GAME_STATE CHUNK_DATA ACKNOWLEDGE_BLOCK_CHANGES
        shaded.io.github.retrooper.packetevents.manager.InternalBukkitPacketListener: JOIN_GAME RESPAWN CONFIGURATION_START
        events.packets.CheckManagerListener: @checks
        events.packets.PreViaCheckManagerListener: OPEN_HORSE_WINDOW OPEN_WINDOW BUNDLE @early
        """;

    /** The same for the checks that every player has of his own. */
    private static final String CHECKS = """
        checks.impl.badpackets.BadPacketsO: KEEP_ALIVE
        checks.impl.badpackets.BadPacketsP: OPEN_WINDOW
        checks.impl.crash.CrashD: OPEN_WINDOW
        checks.impl.misc.Post: ENTITY_ANIMATION*
        checks.impl.velocity.ExplosionHandler: EXPLOSION
        checks.impl.velocity.KnockbackHandler: ENTITY_VELOCITY*
        events.packets.PacketChangeGameState: CHANGE_GAME_STATE
        events.packets.PacketEntityReplication: SPAWN_LIVING_ENTITY SPAWN_PAINTING PLAYER_INFO SPAWN_PLAYER WINDOW_CONFIRMATION SPAWN_ENTITY WINDOW_ITEMS SET_SLOT ENTITY_STATUS OPEN_HORSE_WINDOW ENTITY_RELATIVE_MOVE+ ENTITY_RELATIVE_MOVE_AND_ROTATION+ ENTITY_ROTATION+ OPEN_WINDOW PING DESTROY_ENTITIES REMOVE_ENTITY_EFFECT ENTITY_METADATA ATTACH_ENTITY ENTITY_EQUIPMENT SET_PASSENGERS ENTITY_TELEPORT UPDATE_ATTRIBUTES ENTITY_EFFECT PLAYER_INFO_REMOVE PLAYER_INFO_UPDATE ENTITY_POSITION_SYNC+
        events.packets.PacketPlayerAbilities: PLAYER_ABILITIES
        events.packets.PacketWorldBorder: WORLD_BORDER INITIALIZE_WORLD_BORDER WORLD_BORDER_CENTER WORLD_BORDER_LERP_SIZE WORLD_BORDER_SIZE
        utils.latency.CompensatedInventory: CLOSE_WINDOW WINDOW_ITEMS SET_SLOT OPEN_HORSE_WINDOW OPEN_WINDOW SET_PLAYER_INVENTORY
        utils.team.TeamHandler: TEAMS
        """;

    /** And for those of them that see the packet as the client gets it. */
    private static final String EARLY_CHECKS = """
        checks.impl.badpackets.BadPacketsM: COMBAT_EVENT CHANGE_GAME_STATE DEATH_COMBAT_EVENT
        utils.latency.CompensatedCameraEntity: CAMERA
        """;

    private static final Map<String, Set<String>> EARLY_CHECK_ACTS = read(EARLY_CHECKS, Map.of());
    private static final Map<String, Set<String>> CHECK_ACTS = read(CHECKS, Map.of());
    private static final Map<String, Set<String>> ACTS = read(TABLE, Map.of("@checks", all(CHECK_ACTS), "@early", all(EARLY_CHECK_ACTS)));

    private static Map<String, Set<String>> read(final String table, final Map<String, Set<String>> others) {
        final Map<String, Set<String>> out = new HashMap<>();
        for (final String line : table.split("\n")) {
            final int end = line.indexOf(':');
            final Set<String> types = new HashSet<>();
            for (final String type : line.substring(end + 1).trim().split(" ")) {
                if (type.startsWith("@")) {
                    types.addAll(others.get(type));
                } else if (!type.isEmpty()) {
                    types.add(type);
                }
            }
            out.put(PACKAGE + line.substring(0, end), Set.copyOf(types));
        }
        return Map.copyOf(out);
    }

    private static Set<String> all(final Map<String, Set<String>> table) {
        final Set<String> out = new HashSet<>();
        table.values().forEach(out::addAll);
        return out;
    }

    /** Names of the classes in the tables, for the test. */
    static List<Map<String, Set<String>>> tables() {
        return List.of(ACTS, CHECK_ACTS, EARLY_CHECK_ACTS);
    }

    /** What this one does with this type of packet, as in {@link PacketWatcher}. */
    private static int look(final Map<String, Set<String>> table, final Object listener, final String type) {
        final Set<String> types = table.get(listener.getClass().getName());
        if (types == null || types.contains(type)) {
            return PacketWatcher.ACTS;
        }
        final boolean asks = types.contains(type + '*'), does = types.contains(type + '+');
        return asks && does ? PacketWatcher.ACTS : asks ? PacketWatcher.ASKS : does ? PacketWatcher.DOES : PacketWatcher.IGNORES;
    }

    private final Object[] all;
    /** Whether every one of them is known. */
    private final boolean complete;
    private final Object version;
    private final Object[][] early; // who acts, by type
    private final Object[][] late;
    private final byte[] lookEarly; // by the number of the packet
    private final byte[] lookLate;
    private final byte[] moves; // which of Moves it is

    /**
     * @param all     the listeners in their order, asked for by identity later
     * @param early   which of them see the packets as the client gets them
     * @param types   all types of packets
     * @param numbers which of them has this number, -1 for none
     * @param version of the client that these numbers are for
     */
    public Listeners(final Object[] all, final boolean[] early, final String[] types, final int[] numbers, final Object version) {
        this.all = all;
        this.version = version;
        final ClassLoader loader = version.getClass().getClassLoader();
        String unknown = null;
        for (final Object listener : all) {
            if (listener.getClass().getClassLoader() != loader || !ACTS.containsKey(listener.getClass().getName())) {
                unknown = listener.getClass().getName();
            }
        }
        this.complete = unknown == null;
        if (unknown != null) {
            PassPart.report(unknown);
        }
        this.early = acting(all, early, true, types);
        this.late = acting(all, early, false, types);
        this.lookEarly = looks(this.early, types, numbers);
        this.lookLate = looks(this.late, types, numbers);
        this.moves = new byte[numbers.length];
        for (int number = 0; number < numbers.length; ++number) {
            final boolean isAlone = this.lookLate[number] == PacketWatcher.DOES && this.lookEarly[number] == PacketWatcher.IGNORES;
            this.moves[number] = (byte) (isAlone ? Moves.TYPES.indexOf(types[numbers[number]]) : -1);
            if (this.complete && numbers[number] >= 0) { // it is known who they are, so each of them can be given the packet
                this.lookEarly[number] = given(this.lookEarly[number]);
                this.lookLate[number] = given(this.lookLate[number]);
            }
        }
    }

    private static Object[][] acting(final Object[] all, final boolean[] early, final boolean which, final String[] types) {
        final Object[][] out = new Object[types.length][];
        for (int type = 0; type < types.length; ++type) {
            final Object[] found = Arrays.copyOf(all, all.length); // of the same class
            int count = 0;
            for (int i = 0; i < all.length; ++i) {
                if (early[i] == which && look(ACTS, all[i], types[type]) != PacketWatcher.IGNORES) {
                    found[count++] = all[i];
                }
            }
            out[type] = Arrays.copyOf(found, count);
        }
        return out;
    }

    private byte[] looks(final Object[][] acting, final String[] types, final int[] numbers) {
        final byte[] out = new byte[numbers.length];
        for (int number = 0; number < out.length; ++number) {
            final int type = numbers[number];
            int look = type < 0 || !this.complete ? PacketWatcher.ACTS : PacketWatcher.IGNORES;
            if (look != PacketWatcher.ACTS) {
                for (final Object listener : acting[type]) {
                    look = both(look, look(ACTS, listener, types[type]));
                }
            }
            out[number] = (byte) look;
        }
        return out;
    }

    private static byte given(final byte look) {
        return look == PacketWatcher.ACTS ? PacketWatcher.DOES : look;
    }

    /** What the two passes need together: whoever is given the packet does both. */
    private static int given(final int one, final int other) {
        return one == PacketWatcher.ACTS || other == PacketWatcher.ACTS ? PacketWatcher.ACTS : one == PacketWatcher.DOES || other == PacketWatcher.DOES ? PacketWatcher.DOES : both(one, other);
    }

    private static int both(final int one, final int other) {
        if (one == PacketWatcher.IGNORES || other == PacketWatcher.IGNORES) {
            return one == PacketWatcher.IGNORES ? other : one;
        }
        return one == PacketWatcher.ASKS && other == PacketWatcher.ASKS ? PacketWatcher.ASKS : PacketWatcher.ACTS;
    }

    /** Whether this was made for this list. */
    public boolean isFor(final Object[] listeners) {
        return this.all == listeners;
    }

    public boolean isComplete() {
        return this.complete;
    }

    /** Those that have to be called, in their order, in an array of the same class. */
    public Object[] acting(final int type, final boolean isEarly) {
        return (isEarly ? this.early : this.late)[type];
    }

    /**
     * @param isLate  the packet goes to those who see it as the server has made it
     * @param isEarly the packet goes to those who see it as the client gets it
     * @param client  the version of the client
     */
    public int look(final int packet, final boolean isLate, final boolean isEarly, final @Nullable Object client) {
        if (packet >= this.lookLate.length || isEarly && client != this.version) {
            return PacketWatcher.ACTS;
        }
        final int late = isLate ? this.lookLate[packet] : PacketWatcher.IGNORES;
        final int look = isEarly ? given(late, this.lookEarly[packet]) : late;
        return look == PacketWatcher.DOES && !PassPart.DIRECT.on() && this.move(packet, client) < 0 ? PacketWatcher.ACTS : look;
    }

    /** Which of the {@link Moves} has this number, -1 for none. */
    public int move(final int packet, final @Nullable Object client) {
        return client == this.version && Moves.SWITCH.on() ? this.moves[packet] : -1;
    }

    /** Those checks of a player that have to be called, in their order, in an array of the same class. An unknown one always is. */
    public static Object[] checks(final Object[] all, final String type) {
        final Object[] found = Arrays.copyOf(all, all.length);
        int count = 0;
        for (final Object check : all) {
            if (look(CHECK_ACTS, check, type) != PacketWatcher.IGNORES) {
                found[count++] = check;
            }
        }
        return Arrays.copyOf(found, count);
    }

    /** Whether the check with this name is in the tables: all of them have to be, as nobody is asked before a packet goes past them. */
    static boolean isKnown(final String check) {
        return CHECK_ACTS.containsKey(check) || EARLY_CHECK_ACTS.containsKey(check);
    }
}

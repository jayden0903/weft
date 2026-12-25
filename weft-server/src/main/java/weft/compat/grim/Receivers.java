package weft.compat.grim;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import weft.Switch;

/**
 * Which of the listeners and checks in GrimAC does something with a packet that a client has sent, as {@link Listeners} for what is sent to it. A player has about eighty
 * checks, each of them asks for the type of every packet, and most of them return then.
 *
 * <p>Made by {@code weft.compat.grim.ReceiveTable} from the class files of the version in {@link PassPart}. One that is not known is always called.</p>
 */
public final class Receivers {

    public static final Switch SWITCH = Grim.part("receive");

    private static final String PACKAGE = "ac.grim.grimac.";
    private static final String ALL = "@all";

    /** Class: the types of packets that it acts on. */
    private static final String LISTENERS = """
        events.packets.BedStateTracker:
        events.packets.CheckManagerListener: @all
        events.packets.PacketBlockAction:
        events.packets.PacketEntityAction: ENTITY_ACTION
        events.packets.PacketHidePlayerInfo:
        events.packets.PacketPingListener: PONG WINDOW_CONFIRMATION
        events.packets.PacketPlayerAttack: ATTACK INTERACT_ENTITY PLAYER_DIGGING SPECTATE_ENTITY
        events.packets.PacketPlayerCooldown:
        events.packets.PacketPlayerDigging: @all
        events.packets.PacketPlayerJoinQuit:
        events.packets.PacketPlayerRespawn:
        events.packets.PacketPlayerSteer: PLAYER_INPUT PLAYER_ROTATION STEER_VEHICLE
        events.packets.PacketPlayerTick: CLIENT_TICK_END PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION
        events.packets.PacketPluginMessage: PLUGIN_MESSAGE
        events.packets.PacketSelfMetadataListener:
        events.packets.PacketServerPlayerRotation:
        events.packets.PacketServerTags:
        events.packets.PacketServerTeleport: @all
        events.packets.PreViaCheckManagerListener: @all
        events.packets.ProxyAlertMessenger: PLUGIN_MESSAGE
        events.packets.worldreader.BasePacketWorldReader:
        events.packets.worldreader.PacketWorldReaderEight:
        events.packets.worldreader.PacketWorldReaderEighteen: @all
        shaded.com.github.retrooper.packetevents.event.PacketListener$1: @all
        shaded.com.github.retrooper.packetevents.manager.InternalPacketListener: @all
        shaded.io.github.retrooper.packetevents.manager.InternalBukkitPacketListener: @all
        """;

    /** The same for the checks that every player has of his own. */
    private static final String CHECKS = """
        checks.impl.badpackets.BadPacketsD: @all
        checks.impl.badpackets.BadPacketsE: @all
        checks.impl.badpackets.BadPacketsH: @all
        checks.impl.badpackets.BadPacketsJ: @all
        checks.impl.badpackets.BadPacketsL: PLAYER_DIGGING
        checks.impl.badpackets.BadPacketsO: KEEP_ALIVE
        checks.impl.badpackets.BadPacketsP: CLICK_WINDOW
        checks.impl.badpackets.BadPacketsQ: ENTITY_ACTION
        checks.impl.badpackets.BadPacketsR: PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PONG STEER_VEHICLE VEHICLE_MOVE WINDOW_CONFIRMATION
        checks.impl.badpackets.BadPacketsS: WINDOW_CONFIRMATION
        checks.impl.badpackets.BadPacketsV: @all
        checks.impl.badpackets.BadPacketsX: @all
        checks.impl.combat.InvalidInteractCursor: @all
        checks.impl.combat.MultiInteractA: @all
        checks.impl.combat.MultiInteractB: @all
        checks.impl.combat.Reach: @all
        checks.impl.crash.CrashB: CREATIVE_INVENTORY_ACTION
        checks.impl.crash.CrashD: CLICK_WINDOW
        checks.impl.crash.CrashE: CLIENT_SETTINGS
        checks.impl.crash.CrashF: CLICK_WINDOW
        checks.impl.crash.CrashG: @all
        checks.impl.crash.CrashH: TAB_COMPLETE
        checks.impl.elytra.ElytraB: CLIENT_TICK_END ENTITY_ACTION PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION PONG WINDOW_CONFIRMATION
        checks.impl.elytra.ElytraC: @all
        checks.impl.elytra.ElytraD: ENTITY_ACTION
        checks.impl.elytra.ElytraE: ENTITY_ACTION
        checks.impl.elytra.ElytraF: ENTITY_ACTION
        checks.impl.elytra.ElytraG: ENTITY_ACTION
        checks.impl.elytra.ElytraH: ENTITY_ACTION
        checks.impl.elytra.ElytraI: ENTITY_ACTION
        checks.impl.exploit.ExploitA: NAME_ITEM PLUGIN_MESSAGE
        checks.impl.exploit.ExploitB: @all
        checks.impl.groundspoof.NoFall: PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION
        checks.impl.misc.ClientBrand: @all
        checks.impl.misc.Post: @all
        checks.impl.movement.SetbackBlocker: @all
        checks.impl.multiactions.MultiActionsC: CLICK_WINDOW
        checks.impl.multiactions.MultiActionsD: CLOSE_WINDOW
        checks.impl.multiactions.MultiActionsF: @all
        checks.impl.multiactions.MultiActionsG: @all
        checks.impl.packetorder.PacketOrderA: CLICK_WINDOW
        checks.impl.packetorder.PacketOrderE: HELD_ITEM_CHANGE
        checks.impl.packetorder.PacketOrderF: ATTACK CLIENT_STATUS INTERACT_ENTITY PICK_ITEM PLAYER_BLOCK_PLACEMENT PLAYER_DIGGING SPECTATE_ENTITY USE_ITEM
        checks.impl.packetorder.PacketOrderG: CLIENT_STATUS PLAYER_DIGGING
        checks.impl.packetorder.PacketOrderI: @all
        checks.impl.packetorder.PacketOrderJ: PLAYER_BLOCK_PLACEMENT USE_ITEM
        checks.impl.packetorder.PacketOrderK: CLICK_WINDOW CLIENT_STATUS CLOSE_WINDOW
        checks.impl.packetorder.PacketOrderL: CLIENT_STATUS PLAYER_DIGGING
        checks.impl.packetorder.PacketOrderM: @all
        checks.impl.packetorder.PacketOrderN: @all
        checks.impl.packetorder.PacketOrderO: @all
        checks.impl.packetorder.PacketOrderProcessor: @all
        checks.impl.scaffolding.MultiPlace: @all
        checks.impl.sprint.SprintD: ENTITY_ACTION
        checks.impl.sprint.SprintE: ENTITY_ACTION
        checks.impl.timer.NegativeTimer: @all
        checks.impl.vehicle.VehicleD: ENTITY_ACTION
        checks.impl.vehicle.VehicleF: CLIENT_TICK_END PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION STEER_BOAT
        events.packets.PacketEntityReplication: CLIENT_TICK_END PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION
        events.packets.PacketPlayerAbilities: PLAYER_ABILITIES
        manager.AttackCooldownHandler: ANIMATION CLIENT_TICK_END PLAYER_DIGGING PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION PUNCH
        utils.latency.CompensatedInventory: CLICK_WINDOW CLIENT_TICK_END CLOSE_WINDOW CREATIVE_INVENTORY_ACTION HELD_ITEM_CHANGE PLAYER_DIGGING PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION USE_ITEM
        """;

    /** And for those of them that see the packet as the client has sent it. */
    private static final String EARLY_CHECKS = """
        checks.impl.badpackets.BadPacketsA: HELD_ITEM_CHANGE
        checks.impl.badpackets.BadPacketsC: ENTITY_ACTION
        checks.impl.badpackets.BadPacketsF: ENTITY_ACTION
        checks.impl.badpackets.BadPacketsG: ENTITY_ACTION
        checks.impl.badpackets.BadPacketsI: PLAYER_ABILITIES
        checks.impl.badpackets.BadPacketsK: SPECTATE
        checks.impl.badpackets.BadPacketsM: CLIENT_STATUS
        checks.impl.badpackets.BadPacketsU: PLAYER_BLOCK_PLACEMENT
        checks.impl.badpackets.BadPacketsY: HELD_ITEM_CHANGE
        checks.impl.badpackets.BadPacketsZ: CLIENT_TICK_END PLAYER_INPUT
        checks.impl.breaking.FastBreak: @all
        checks.impl.breaking.MultiBreak: @all
        checks.impl.breaking.NoSwingBreak: ANIMATION CLIENT_TICK_END PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION PUNCH
        checks.impl.chat.ChatA: TAB_COMPLETE
        checks.impl.chat.ChatB: CHAT_COMMAND CHAT_COMMAND_UNSIGNED CHAT_MESSAGE
        checks.impl.chat.ChatC: CHAT_COMMAND CHAT_COMMAND_UNSIGNED CHAT_MESSAGE
        checks.impl.chat.ChatD: CHAT_COMMAND CHAT_COMMAND_UNSIGNED CHAT_MESSAGE CLIENT_SETTINGS
        checks.impl.combat.SelfInteract: ATTACK INTERACT_ENTITY SPECTATE_ENTITY
        checks.impl.crash.CrashI: SELECT_BUNDLE_ITEM
        checks.impl.multiactions.MultiActionsA: @all
        checks.impl.multiactions.MultiActionsE: @all
        checks.impl.packetorder.PacketOrderB: ADVANCEMENT_TAB ANIMATION ATTACK CHANGE_GAME_MODE CHAT_ACK CHAT_COMMAND CHAT_COMMAND_UNSIGNED CHAT_MESSAGE CHAT_PREVIEW CHAT_SESSION_UPDATE CLICK_WINDOW CLICK_WINDOW_BUTTON CLIENT_SETTINGS CLIENT_STATUS CLIENT_TICK_END CLOSE_WINDOW CONFIGURATION_ACK COOKIE_RESPONSE CRAFT_RECIPE_REQUEST CREATIVE_INVENTORY_ACTION CUSTOM_CLICK_ACTION DEBUG_PING DEBUG_SAMPLE_SUBSCRIPTION DEBUG_SUBSCRIPTION_REQUEST EDIT_BOOK ENTITY_ACTION GENERATE_STRUCTURE HELD_ITEM_CHANGE INTERACT_ENTITY LOCK_DIFFICULTY NAME_ITEM PICK_ITEM PICK_ITEM_FROM_BLOCK PICK_ITEM_FROM_ENTITY PLAYER_ABILITIES PLAYER_BLOCK_PLACEMENT PLAYER_DIGGING PLAYER_FLYING PLAYER_INPUT PLAYER_LOADED PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION PLUGIN_MESSAGE PONG PUNCH QUERY_BLOCK_NBT QUERY_ENTITY_NBT RECIPE_BOOK_DATA SELECT_BUNDLE_ITEM SELECT_TRADE SET_BEACON_EFFECT SET_DIFFICULTY SET_DISPLAYED_RECIPE SET_GAME_RULE SET_RECIPE_BOOK_STATE SET_TEST_BLOCK SLOT_STATE_CHANGE SPECTATE SPECTATE_ENTITY STEER_BOAT STEER_VEHICLE TAB_COMPLETE TELEPORT_CONFIRM TEST_INSTANCE_BLOCK_ACTION UPDATE_COMMAND_BLOCK UPDATE_COMMAND_BLOCK_MINECART UPDATE_JIGSAW_BLOCK UPDATE_SIGN UPDATE_STRUCTURE_BLOCK USE_ITEM VEHICLE_MOVE WINDOW_CONFIRMATION
        checks.impl.packetorder.PacketOrderC: INTERACT_ENTITY PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION
        checks.impl.packetorder.PacketOrderD: CLIENT_TICK_END INTERACT_ENTITY PLAYER_FLYING PLAYER_POSITION PLAYER_POSITION_AND_ROTATION PLAYER_ROTATION
        checks.impl.packetorder.PacketOrderH: ENTITY_ACTION
        checks.impl.vehicle.VehicleA: STEER_VEHICLE
        checks.impl.vehicle.VehicleB: STEER_VEHICLE
        checks.impl.vehicle.VehicleE: STEER_BOAT
        """;

    private static final List<Map<String, Set<String>>> TABLES = List.of(read(LISTENERS), read(CHECKS), read(EARLY_CHECKS));

    public static final int LISTENER = 0;
    public static final int CHECK = 1;
    public static final int EARLY_CHECK = 2;

    private Receivers() {
    }

    private static Map<String, Set<String>> read(final String table) {
        final Map<String, Set<String>> out = new HashMap<>();
        for (final String line : table.split("\n")) {
            final int end = line.indexOf(':');
            final String types = line.substring(end + 1).trim();
            out.put(PACKAGE + line.substring(0, end), types.isEmpty() ? Set.of() : Set.of(types.split(" ")));
        }
        return Map.copyOf(out);
    }

    /** Names of the classes in the tables, for the test. */
    static List<Map<String, Set<String>>> tables() {
        return TABLES;
    }

    static String text(final int table) {
        return (table == LISTENER ? LISTENERS : table == CHECK ? CHECKS : EARLY_CHECKS);
    }

    /**
     * Those that have to be called, in their order, in an array of the same class.
     *
     * @param what which of the three kinds they are
     */
    public static Object[] acting(final Object[] all, final int what, final String type) {
        final Object[] found = Arrays.copyOf(all, all.length);
        int count = 0;
        for (final Object one : all) {
            final Set<String> types = TABLES.get(what).get(one.getClass().getName());
            if (types == null || types.contains(ALL) || types.contains(type)) {
                found[count++] = one;
            }
        }
        return count == all.length ? all : Arrays.copyOf(found, count);
    }
}

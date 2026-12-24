package weft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import weft.area.Areas;
import weft.engine.WeftEngine;

/** {@code /weft}: what the optimizations are doing right now. */
public final class WeftCommand extends Command {

    private static final List<String> TOPICS = List.of("timings", "flags", "verify", "engine", "areas", "lane", "team", "plugins", "net");

    public WeftCommand(final String name) {
        super(name);
        this.description = "View the state of the Weft optimizations";
        this.usageMessage = "/weft <" + String.join("|", TOPICS) + ">";
        this.setPermission("bukkit.command.weft");
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String alias, final String[] args, final Location location) {
        if (args.length != 1 || !this.testPermissionSilent(sender)) {
            return List.of();
        }
        return TOPICS.stream().filter(topic -> topic.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (!this.testPermission(sender)) {
            return true;
        }
        switch (args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "") {
            case "timings" -> {
                if (Weft.TIMINGS) {
                    json(sender, "Milliseconds per tick, last complete window", Timings.last());
                } else {
                    title(sender, "Start the server with -Dweft.timings=true to measure the phases of a tick");
                }
            }
            case "flags" -> {
                title(sender, "Switches used so far, change with -Dweft.<name>=true|false");
                for (final Map.Entry<String, Boolean> flag : Weft.switches().entrySet()) {
                    row(sender, flag.getKey(), flag.getValue() ? "on" : "off");
                }
            }
            case "verify" -> {
                if (Weft.VERIFY) {
                    json(sender, "Fast paths compared with the original code", Verify.json());
                } else {
                    title(sender, "Start the server with -Dweft.verify=true to compare the fast paths with the original code");
                }
            }
            case "net" -> {
                title(sender, "Network threads");
                lines(sender, weft.net.NetLoops.describe());
            }
            case "engine" -> {
                title(sender, "Parallel loops");
                lines(sender, WeftEngine.describe());
            }
            case "lane" -> {
                title(sender, "What plugins cost the other cores, since the last look");
                for (final String line : weft.lane.LaneStats.describe()) {
                    sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
                }
            }
            case "areas" -> {
                title(sender, "Areas that tick on their own");
                lines(sender, Areas.describe());
            }
            case "team" -> {
                title(sender, "Turns of one area on several threads, since the last look");
                lines(sender, weft.team.Team.describe());
            }
            case "plugins" -> { // Weft - quiet
                title(sender, "What plugins are called for");
                for (final String line : weft.compat.quiet.QuietReport.describe()) {
                    sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
                }
                for (final String line : weft.lane.TaskSpread.describe()) { // Weft - lane
                    sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
                }
            }
            default -> title(sender, this.usageMessage);
        }
        return true;
    }

    private static void json(final CommandSender sender, final String title, final String json) {
        title(sender, title);
        final JsonObject object = JsonParser.parseString(json).getAsJsonObject();
        for (final Map.Entry<String, JsonElement> entry : object.entrySet()) {
            row(sender, entry.getKey(), entry.getValue().toString());
        }
    }

    private static void lines(final CommandSender sender, final List<String> lines) {
        for (final String line : lines) {
            sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
        }
    }

    private static void title(final CommandSender sender, final String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.GOLD));
    }

    private static void row(final CommandSender sender, final String name, final String value) {
        sender.sendMessage(Component.text(name + ": ", NamedTextColor.GRAY).append(Component.text(value, NamedTextColor.WHITE)));
    }
}

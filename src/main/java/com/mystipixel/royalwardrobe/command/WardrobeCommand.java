package com.mystipixel.royalwardrobe.command;

import com.mystipixel.royalcommon.config.ConfigFile;
import com.mystipixel.royalcommon.config.Yaml;
import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.admin.AdminCommands;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /wardrobe} opens the wardrobe; {@code /wardrobe equip <n>} swaps to a set without the GUI
 * (keybind/macro-friendly); {@code /wardrobe list} prints the sets; {@code /wardrobe reload}
 * re-reads config and {@link AdminCommands} looks after other players' wardrobes (permission
 * {@code royalwardrobe.admin}). Everything else needs
 * {@code royalwardrobe.use}.
 */
public final class WardrobeCommand implements CommandExecutor, TabCompleter {

    private final RoyalWardrobePlugin plugin;
    private final AdminCommands admin;

    public WardrobeCommand(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
        this.admin = new AdminCommands(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("royalwardrobe.admin")) {
                plugin.messages().sendPlain(sender, "command.reload-no-permission", Map.of());
                return true;
            }
            // a typo would swap in defaults (a different scope placeholder, fewer pages), so check every
            // file first and change nothing if one doesn't parse
            java.util.List<String> broken = new java.util.ArrayList<>();
            for (ConfigFile file : plugin.configFiles()) {
                String error = Yaml.problem(file.file(), file.name());
                if (error != null) {
                    broken.add(file.name());
                    plugin.getLogger().severe("Nothing was reloaded: " + error);
                }
            }
            if (broken.isEmpty()) {
                // what is left to go wrong (a missing or empty file) keeps that one file's old copy and is logged
                plugin.configFiles().stream().filter(file -> !file.reload().ok()).forEach(file -> broken.add(file.name()));
            }
            if (!broken.isEmpty()) {
                plugin.messages().sendPlain(sender, "command.reload-failed",
                        Map.of("files", String.join(", ", broken)));
                return true;
            }
            // close open wardrobes first: a menu laid out for the old shape would index slots that no longer exist
            plugin.sessions().invalidateAll();
            plugin.menu().reload();
            plugin.reloadScopes();
            plugin.messages().sendPlain(sender, "command.reloaded", Map.of());
            return true;
        }
        if (args.length >= 1 && AdminCommands.NAMES.contains(args[0].toLowerCase(Locale.ROOT))) {
            if (!sender.hasPermission("royalwardrobe.admin")) {
                plugin.messages().sendPlain(sender, "command.reload-no-permission", Map.of());
                return true;
            }
            admin.run(sender, label, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().sendPlain(sender, "command.players-only", Map.of());
            return true;
        }
        if (!player.hasPermission("royalwardrobe.use")) {
            plugin.messages().sendPlain(player, "command.no-permission", Map.of());
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("list")) {
            plugin.menu().sendList(player);
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("equip")) {
            int number;
            try {
                number = Integer.parseInt(args[1]);
            } catch (NumberFormatException notANumber) {
                plugin.messages().sendPlain(player, "command.usage-equip", Map.of("label", label));
                return true;
            }
            plugin.menu().equipDirect(player, number - 1);
            return true;
        }
        plugin.menu().open(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String sub : List.of("equip", "list")) {
                if (sub.startsWith(prefix)) {
                    out.add(sub);
                }
            }
            if (sender.hasPermission("royalwardrobe.admin")) {
                List<String> subs = new ArrayList<>(AdminCommands.NAMES);
                subs.add("reload");
                for (String sub : subs) {
                    if (sub.startsWith(prefix)) {
                        out.add(sub);
                    }
                }
            }
        } else if (AdminCommands.NAMES.contains(args[0].toLowerCase(Locale.ROOT))) {
            return sender.hasPermission("royalwardrobe.admin") ? admin.complete(args) : out;
        } else if (args.length == 2 && args[0].equalsIgnoreCase("equip")) {
            for (int i = 1; i <= plugin.capacity(); i++) {
                String n = Integer.toString(i);
                if (n.startsWith(args[1])) {
                    out.add(n);
                }
            }
        }
        return out;
    }
}

package com.mystipixel.royalwardrobe.admin;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.scope.ScopeResolver;
import com.mystipixel.royalwardrobe.storage.RecoveryFile;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.mystipixel.royalwardrobe.wardrobe.ItemCodec;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /wardrobe view}, {@code failed} and {@code clear-damaged}, for {@code royalwardrobe.admin}. None of
 * them claims the player: an offline wardrobe is only read, so it stays free for the server they join next.
 */
public final class AdminCommands {

    public static final List<String> NAMES = List.of("view", "failed", "clear-damaged");

    private final RoyalWardrobePlugin plugin;

    public AdminCommands(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
    }

    /** Runs {@code args} if it is one of these commands; the caller has checked the permission. */
    public void run(CommandSender sender, String label, String[] args) {
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "view" -> view(sender, label, args);
            case "failed" -> failed(sender, label, args);
            default -> clearDamaged(sender, label, args);
        }
    }

    private void view(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player viewer)) {
            plugin.messages().sendPlain(sender, "command.players-only", Map.of());
            return;
        }
        if (args.length < 2) {
            plugin.messages().sendPlain(sender, "admin.usage-view", Map.of("label", label));
            return;
        }
        withWardrobe(sender, args[1], args.length > 2 ? args[2] : null, (owner, name, scope) -> {
            WardrobeData live = plugin.sessions().liveData(owner, scope);
            if (live != null) {
                plugin.menu().openView(viewer, name, live, plugin.getServer().getPlayer(owner));
                return;
            }
            plugin.storage().submit(() -> {
                WardrobeData data = plugin.storage().peek(owner, scope, plugin.capacity());
                onMain(() -> {
                    if (data == null) {
                        plugin.messages().sendPlain(sender, "admin.read-failed", Map.of());
                    } else if (viewer.isOnline()) {
                        Player online = plugin.getServer().getPlayer(owner);
                        boolean playing = online != null && scope.equals(plugin.scopes().scopeFor(online));
                        plugin.menu().openView(viewer, name, data, playing ? online : null);
                    }
                });
            });
        });
    }

    private void clearDamaged(CommandSender sender, String label, String[] args) {
        int slot = args.length < 3 ? 0 : number(args[2]);
        if (slot < 1) {
            plugin.messages().sendPlain(sender, "admin.usage-clear-damaged", Map.of("label", label));
            return;
        }
        withWardrobe(sender, args[1], args.length > 3 ? args[3] : null, (owner, name, scope) ->
                plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                    // a server sharing the database may have this wardrobe open
                    boolean free = plugin.storage().awaitHandoff(owner) == WardrobeStorage.Claim.READY;
                    onMain(() -> {
                        if (!free || plugin.sessions().hasUnsavedWrites(owner, scope)) {
                            plugin.messages().sendPlain(sender, "admin.wardrobe-busy", Map.of("player", name));
                            return;
                        }
                        plugin.sessions().drop(owner);
                        plugin.storage().submit(() -> {
                            WardrobeStorage.Cleared result = plugin.storage().clearDamaged(owner, scope, slot - 1);
                            onMain(() -> report(sender, name, slot, result));
                        });
                    });
                }));
    }

    private void report(CommandSender sender, String name, int slot, WardrobeStorage.Cleared result) {
        Map<String, String> values = Map.of("player", name, "slot", Integer.toString(slot),
                "file", result.file() == null ? "" : result.file());
        switch (result.outcome()) {
            case CLEARED -> plugin.messages().sendPlain(sender, "admin.damaged-cleared", values);
            case NOT_DAMAGED -> plugin.messages().sendPlain(sender, "admin.not-damaged", values);
            case BUSY -> plugin.messages().sendPlain(sender, "admin.wardrobe-busy", values);
            case FAILED -> plugin.messages().sendPlain(sender, "admin.read-failed", values);
        }
    }

    private void failed(CommandSender sender, String label, String[] args) {
        RecoveryFile recovery = plugin.storage().recovery();
        if (args.length < 2) {
            list(sender, label, recovery);
            return;
        }
        boolean give = args[1].equalsIgnoreCase("give");
        int id = args.length < 3 ? 0 : number(args[2]);
        if (id < 1 || (!give && !args[1].equalsIgnoreCase("discard"))) {
            plugin.messages().sendPlain(sender, "admin.usage-failed", Map.of("label", label));
            return;
        }
        RecoveryFile.Held entry = recovery.held().stream().filter(held -> held.id() == id).findFirst().orElse(null);
        if (entry == null) {
            plugin.messages().sendPlain(sender, "admin.failed-unknown", Map.of("id", Integer.toString(id)));
            return;
        }
        if (give) {
            give(sender, recovery, entry);
        } else if (take(sender, recovery, entry)) {
            plugin.messages().sendPlain(sender, "admin.failed-discarded", Map.of("id", Integer.toString(id)));
        }
    }

    private void list(CommandSender sender, String label, RecoveryFile recovery) {
        int retrying = plugin.storage().failingWardrobes();
        if (retrying > 0) {
            plugin.messages().sendPlain(sender, "admin.failed-retrying", Map.of("count", Integer.toString(retrying)));
        }
        List<RecoveryFile.Held> held = recovery.held();
        if (held.isEmpty()) {
            plugin.messages().sendPlain(sender, "admin.failed-none", Map.of());
            return;
        }
        plugin.messages().sendPlain(sender, "admin.failed-header", Map.of("label", label));
        for (RecoveryFile.Held entry : held) {
            String reason = switch (entry.reason()) {
                case CONFLICT -> plugin.messages().get("admin.reason.conflict");
                case UNCONFIRMED -> plugin.messages().get("admin.reason.unconfirmed");
                case REFUSED -> plugin.messages().get("admin.reason.refused");
            };
            plugin.messages().sendPlain(sender, "admin.failed-line", Map.of(
                    "id", Integer.toString(entry.id()), "player", nameOf(entry.owner()), "profile", entry.scope(),
                    "slot", Integer.toString(entry.idx() + 1), "pieces", pieces(entry), "reason", reason));
        }
    }

    private String pieces(RecoveryFile.Held entry) {
        try {
            return plugin.menu().pieces(new ArmorSet(ItemCodec.decode(entry.armor())));
        } catch (RuntimeException damaged) {
            return plugin.messages().get("list.state.damaged");
        }
    }

    // to the admin, not the owner: whether the owner already has these is what the admin has to find out
    private void give(CommandSender sender, RecoveryFile recovery, RecoveryFile.Held entry) {
        if (!(sender instanceof Player admin)) {
            plugin.messages().sendPlain(sender, "command.players-only", Map.of());
            return;
        }
        ItemStack[] items;
        try {
            items = Arrays.stream(ItemCodec.decode(entry.armor())).filter(item -> item != null && !item.isEmpty())
                    .toArray(ItemStack[]::new);
        } catch (RuntimeException damaged) {
            plugin.getLogger().log(Level.WARNING, "Held gear " + entry.id() + " can't be read", damaged);
            plugin.messages().sendPlain(sender, "admin.read-failed", Map.of());
            return;
        }
        long free = Arrays.stream(admin.getInventory().getStorageContents())
                .filter(item -> item == null || item.isEmpty()).count();
        if (free < items.length) {
            plugin.messages().sendPlain(sender, "admin.no-room", Map.of());
            return;
        }
        if (take(sender, recovery, entry)) {
            admin.getInventory().addItem(items);
            plugin.menu().savePlayerSoon(admin.getUniqueId());
            plugin.messages().sendPlain(sender, "admin.failed-given", Map.of("id", Integer.toString(entry.id()),
                    "player", nameOf(entry.owner())));
        }
    }

    private boolean take(CommandSender sender, RecoveryFile recovery, RecoveryFile.Held entry) {
        try {
            if (recovery.takeHeld(entry.id()) == null) {
                return false;
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not take held gear " + entry.id() + " off the list", e);
            plugin.messages().sendPlain(sender, "admin.read-failed", Map.of());
            return false;
        }
        plugin.getLogger().info(sender.getName() + " took held gear " + entry.id() + " off the list: " + entry);
        return true;
    }

    private interface Found {
        void accept(UUID owner, String name, String scope);
    }

    /** Finds the wardrobe an admin means, asking for a profile when there are several. Main thread, both ways. */
    private void withWardrobe(CommandSender sender, String who, String profile, Found found) {
        OfflinePlayer player = find(who);
        if (player == null) {
            plugin.messages().sendPlain(sender, "admin.unknown-player", Map.of("player", who));
            return;
        }
        UUID owner = player.getUniqueId();
        String name = player.getName() == null ? who : player.getName();
        if (profile != null) {
            found.accept(owner, name, profile);
            return;
        }
        if (!plugin.scopes().perProfile()) {
            found.accept(owner, name, ScopeResolver.GLOBAL);
            return;
        }
        String playing = player.getPlayer() == null ? null : plugin.scopes().scopeFor(player.getPlayer());
        if (playing != null) {
            found.accept(owner, name, playing);
            return;
        }
        plugin.storage().submit(() -> {
            List<String> scopes = plugin.storage().scopes(owner);
            onMain(() -> {
                if (scopes == null) {
                    plugin.messages().sendPlain(sender, "admin.read-failed", Map.of());
                } else if (scopes.isEmpty()) {
                    plugin.messages().sendPlain(sender, "admin.no-wardrobe", Map.of("player", name));
                } else if (scopes.size() == 1) {
                    found.accept(owner, name, scopes.getFirst());
                } else {
                    plugin.messages().sendPlain(sender, "admin.which-profile",
                            Map.of("player", name, "profiles", String.join(", ", scopes)));
                }
            });
        });
    }

    // only players this server has seen: no name lookup over the network on the main thread
    private OfflinePlayer find(String who) {
        try {
            return plugin.getServer().getOfflinePlayer(UUID.fromString(who));
        } catch (IllegalArgumentException aName) {
            Player online = plugin.getServer().getPlayerExact(who);
            return online != null ? online : plugin.getServer().getOfflinePlayerIfCached(who);
        }
    }

    private String nameOf(UUID owner) {
        String name = plugin.getServer().getOfflinePlayer(owner).getName();
        return name == null ? owner.toString() : name;
    }

    private void onMain(Runnable task) {
        if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException notANumber) {
            return 0;
        }
    }

    public List<String> complete(String[] args) {
        List<String> out = new ArrayList<>();
        Consumer<String> add = option -> {
            if (option.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))) {
                out.add(option);
            }
        };
        boolean failed = args[0].equalsIgnoreCase("failed");
        if (args.length == 2 && failed) {
            List.of("give", "discard").forEach(add);
        } else if (args.length == 3 && failed) {
            plugin.storage().recovery().held().forEach(held -> add.accept(Integer.toString(held.id())));
        } else if (args.length == 2) {
            plugin.getServer().getOnlinePlayers().forEach(player -> add.accept(player.getName()));
        }
        return out;
    }
}

package com.mystipixel.royalwardrobe.hooks;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.gui.WardrobeSessions;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code %royalwardrobe_active_name%}, {@code _active_slot%}, {@code _used%} and {@code _slots%}. Answered from
 * memory, never with a query: a wardrobe that isn't loaded yet is loaded in the background and shows as empty
 * until then. Off the main thread the last answer is given, at most a second or so old.
 */
public final class WardrobeExpansion extends PlaceholderExpansion implements Listener {

    private static final long LOAD_EVERY_MILLIS = 30_000;
    // for everyone, after a load the database failed: an outage must not fill the log once per player
    private static final long PAUSE_MILLIS = 60_000;
    private static final long REFRESH_EVERY_MILLIS = 1000;

    private final RoyalWardrobePlugin plugin;
    private final Map<UUID, Map<String, String>> answers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastLoad = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastAsked = new ConcurrentHashMap<>();
    private long pausedUntil;                    // main thread

    public WardrobeExpansion(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "royalwardrobe";
    }

    @Override
    public String getAuthor() {
        return "Mystipixel";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public String getRequiredPlugin() {
        return "RoyalWardrobe";                  // PlaceholderAPI drops the expansion when the plugin is disabled
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer who, String params) {
        String key = params.toLowerCase(Locale.ROOT);
        String empty = switch (key) {
            case "active_name" -> "";
            case "active_slot", "used", "slots" -> "0";
            default -> null;
        };
        if (empty == null || who == null) {
            return empty;
        }
        if (plugin.isEnabled() && who instanceof Player player && player.isOnline()) {
            if (plugin.getServer().isPrimaryThread()) {
                refresh(player);
            } else {
                refreshLater(player);
            }
        }
        return answers.getOrDefault(who.getUniqueId(), Map.of()).getOrDefault(key, empty);
    }

    private void refreshLater(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastAsked.get(player.getUniqueId());
        if (last != null && now - last < REFRESH_EVERY_MILLIS) {
            return;
        }
        lastAsked.put(player.getUniqueId(), now);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                refresh(player);
            }
        });
    }

    private void refresh(Player player) {
        UUID id = player.getUniqueId();
        String slots = Integer.toString(plugin.menu().allowedSlots(player));
        String scope = plugin.scopes().scopeFor(player);
        WardrobeData data = scope == null ? null : plugin.sessions().liveData(id, scope);
        if (data == null) {
            answers.put(id, Map.of("slots", slots));
            long now = System.currentTimeMillis();
            Long last = lastLoad.get(id);
            if (scope != null && now >= pausedUntil && (last == null || now - last >= LOAD_EVERY_MILLIS)) {
                lastLoad.put(id, now);
                plugin.sessions().preload(player, scope, plugin.capacity(), failure -> {
                    if (failure == WardrobeSessions.LoadFailure.UNREADABLE) {
                        pausedUntil = System.currentTimeMillis() + PAUSE_MILLIS;
                    }
                });
            }
            return;
        }
        int active = data.activeIndex();
        int used = 0;
        for (int i = 0; i < data.capacity(); i++) {
            if (i == active || data.isCorrupt(i) || !data.set(i).isEmpty()) {
                used++;
            }
        }
        answers.put(id, Map.of("slots", slots, "used", Integer.toString(used),
                "active_slot", Integer.toString(active + 1),
                "active_name", active < 0 ? "" : plugin.menu().setName(data, active)));
    }

    /** Answer and load afresh for this player, without the wait between two loads. */
    public void forget(UUID player) {
        answers.remove(player);
        lastLoad.remove(player);
        lastAsked.remove(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        forget(event.getPlayer().getUniqueId());
    }
}

package com.mystipixel.royalwardrobe.hooks;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code %royalwardrobe_active_name%}, {@code _active_slot%}, {@code _used%} and {@code _slots%}. Answered from
 * memory, never with a query: a wardrobe that isn't loaded yet is loaded in the background and shows as empty
 * until then. Off the main thread the last answer is given.
 */
public final class WardrobeExpansion extends PlaceholderExpansion implements Listener {

    private static final long LOAD_EVERY_MILLIS = 30_000;

    private final RoyalWardrobePlugin plugin;
    private final Map<UUID, Map<String, String>> answers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastLoad = new ConcurrentHashMap<>();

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
        if (plugin.getServer().isPrimaryThread() && who instanceof Player player && player.isOnline()) {
            refresh(player);
        }
        return answers.getOrDefault(who.getUniqueId(), Map.of()).getOrDefault(key, empty);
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
            if (scope != null && (last == null || now - last >= LOAD_EVERY_MILLIS)) {
                lastLoad.put(id, now);
                plugin.sessions().preload(player, scope, plugin.capacity());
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

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        answers.remove(event.getPlayer().getUniqueId());
        lastLoad.remove(event.getPlayer().getUniqueId());
    }
}

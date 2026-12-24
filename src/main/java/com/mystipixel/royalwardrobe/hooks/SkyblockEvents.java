package com.mystipixel.royalwardrobe.hooks;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.storage.RecoveryFile.Move;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Follows RoyalSkyblock profiles as they change hands, so sets saved on a co-op profile go where the rest
 * of the member's things go. By reflection: RoyalSkyblock is optional, and one too old for an event simply
 * never fires it.
 */
public final class SkyblockEvents implements Listener {

    private static final String PACKAGE = "com.mystipixel.royalskyblock.api.";

    @FunctionalInterface
    private interface Handler {
        void handle(Getters event) throws ReflectiveOperationException;
    }

    private record Getters(Event event, Map<String, Method> cache) {
        Object get(String name) throws ReflectiveOperationException {
            Method method = cache.get(name);
            if (method == null) {
                method = event.getClass().getMethod(name);
                cache.put(name, method);
            }
            return method.invoke(event);
        }

        String profile(String name) throws ReflectiveOperationException {
            return get(name).toString();
        }

        UUID player(String name) throws ReflectiveOperationException {
            return get(name) instanceof Player player ? player.getUniqueId() : (UUID) get(name);
        }
    }

    private final RoyalWardrobePlugin plugin;

    private SkyblockEvents(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
    }

    public static void register(RoyalWardrobePlugin plugin) {
        Plugin skyblock = plugin.getServer().getPluginManager().getPlugin("RoyalSkyblock");
        if (skyblock == null || !skyblock.isEnabled()) {
            return;
        }
        SkyblockEvents events = new SkyblockEvents(plugin);
        events.on(skyblock, "ProfileSwitchEvent",
                event -> plugin.sessions().profileSwitched((Player) event.get("getPlayer")));
        events.on(skyblock, "CoopPayoutEvent", event -> events.move(event.player("getPlayer"),
                event.profile("getFromProfile"), event.player("getPlayer"), event.profile("getToProfile")));
        events.on(skyblock, "CoopForfeitClaimEvent", event -> events.move(event.player("getFormerMember"),
                event.profile("getProfileId"), event.player("getPlayer"), event.profile("getProfileId")));
        events.on(skyblock, "CoopForfeitExpireEvent",
                event -> events.move(event.player("getFormerMember"), event.profile("getProfileId"), null, null));
        // former co-op members keep theirs until their payout
        events.on(skyblock, "ProfileDeleteEvent",
                event -> events.move(event.player("getOwner"), event.profile("getProfileId"), null, null));
    }

    private void move(UUID fromOwner, String fromScope, UUID toOwner, String toScope) {
        plugin.sessions().move(new Move(fromOwner, fromScope, toOwner, toScope));
    }

    private void on(Plugin skyblock, String name, Handler handler) {
        Class<? extends Event> type;
        try {
            type = Class.forName(PACKAGE + name, true, skyblock.getClass().getClassLoader()).asSubclass(Event.class);
        } catch (ClassNotFoundException | LinkageError older) {
            return;
        }
        Map<String, Method> getters = new HashMap<>();
        plugin.getServer().getPluginManager().registerEvent(type, this, EventPriority.NORMAL, (listener, event) -> {
            if (!type.isInstance(event) || !plugin.scopes().usesRoyalSkyblockIds()) {
                return;
            }
            try {
                handler.handle(new Getters(event, getters));
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not follow RoyalSkyblock's " + name
                        + "; wardrobes of that profile were left as they are.", e);
            }
        }, plugin);
    }
}

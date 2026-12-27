package com.mystipixel.royalwardrobe.scope;

import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileListener;
import com.mystipixel.royalcommon.profile.ProfileRows;
import com.mystipixel.royalcommon.profile.Skyblock;
import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import org.bukkit.entity.Player;

import java.util.UUID;

/** Keeps wardrobes in step with RoyalSkyblock's profiles: what is open, and who is told about moved sets. */
public final class WardrobeProfiles implements ProfileListener {

    private final RoyalWardrobePlugin plugin;

    public WardrobeProfiles(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void loaded(ProfileKey key, boolean join) {
        plugin.sessions().nowOn(key.player(), key.scope());
        plugin.forgetPlaceholders(key.player());
    }

    @Override
    public void forget(ProfileKey key) {
        plugin.sessions().dropScope(key.player(), key.scope());
    }

    /** RoyalSkyblock answers a save asked for here with the one it makes of the profile they leave. */
    @Override
    public void beforeSwitch(Skyblock.BeforeSwitch event) {
        Player player = plugin.getServer().getPlayer(event.player());
        if (player != null) {
            plugin.menu().saveLeavingPlayer(player);
        }
    }

    @Override
    public void oldDataWaits(UUID owner) {
        Player player = plugin.getServer().getPlayer(owner);
        if (player != null) {
            plugin.messages().send(player, "old-sets-wait");
        }
    }

    @Override
    public void oldDataMoved(ProfileKey to) {
        int sets = plugin.storage().takenFrom(new ProfileKey(to.player(), ScopeResolver.GLOBAL));
        if (sets == 0) {
            return;
        }
        plugin.getLogger().info("Moved " + sets + " saved set(s) of " + to.player()
                + " from before RoyalSkyblock to profile " + to.scope() + ".");
        Player player = plugin.getServer().getPlayer(to.player());
        if (player != null) {
            plugin.messages().send(player, "old-sets-moved");
        }
    }

    @Override
    public void moved(ProfileKey from, ProfileKey to, ProfileRows.Why why) {
        int sets = plugin.storage().takenFrom(from);
        if (sets == 0) {
            return;
        }
        if (to == null) {
            plugin.getLogger().info("Deleted " + sets + " wardrobe slot(s) of " + from + ".");
            return;
        }
        plugin.getLogger().info("Moved " + sets + " saved set(s) from " + from + " to " + to + ".");
        Player player = plugin.getServer().getPlayer(to.player());
        if (player != null) {
            plugin.menu().notifyMoved(player, sets);
        }
    }
}

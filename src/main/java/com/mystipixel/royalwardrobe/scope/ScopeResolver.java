package com.mystipixel.royalwardrobe.scope;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Decides which scope a player's wardrobe belongs to.
 *
 * <p>While RoyalSkyblock runs, the scope is the player's active profile id, asked from RoyalSkyblock itself
 * ({@code RoyalSkyblockApi.activeProfileId}); PlaceholderAPI isn't needed and a blank setting is not used. Only
 * a placeholder of another profile plugin, with PlaceholderAPI installed, is used instead. Without RoyalSkyblock
 * the placeholder decides: the active-profile id when its expansion is registered, otherwise one
 * {@link #GLOBAL} wardrobe per player.
 *
 * <p>In per-profile mode a player with no active profile gets {@code null}, never {@link #GLOBAL}: the global
 * wardrobe is shared by every profile, so falling back to it would move gear between profiles. Per-profile
 * mode stays latched once seen, across restarts (see {@link ScopeLatch}).
 */
public final class ScopeResolver {

    public static final String GLOBAL = "global";

    static final String SKYBLOCK_PLACEHOLDER = "%royalskyblock_profile_id%";

    /** RoyalSkyblock's answer for the active profile. */
    interface Profiles {
        /** Whether RoyalSkyblock is enabled and can be asked. */
        boolean running();

        /** The player's active profile id, or null while none is loaded. */
        UUID active(UUID player);
    }

    private final boolean placeholderApi;
    private final String placeholder;
    private final String expansion;
    private final Profiles skyblock;
    private final ScopeLatch latch;
    private final Logger logger;
    private boolean seenExpansion;
    private boolean seenSkyblock;
    private boolean warnedMissing;
    private boolean warnedUnused;

    /** {@code latch} keeps per-profile mode across restarts; null keeps it in memory only. */
    public ScopeResolver(String placeholder, ScopeResolver previous, ScopeLatch latch, Logger logger) {
        this(placeholder, previous, latch, logger, Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"),
                new SkyblockApi(logger));
    }

    ScopeResolver(String placeholder, ScopeResolver previous, ScopeLatch latch, Logger logger,
                  boolean placeholderApi, Profiles skyblock) {
        this.placeholder = placeholder == null ? "" : placeholder.trim();
        this.expansion = expansionOf(this.placeholder);
        this.placeholderApi = placeholderApi;
        this.skyblock = skyblock;
        this.latch = latch;
        this.logger = logger;
        // a reload with the same placeholder keeps the latch; so does a restart, through the file
        boolean same = previous != null && previous.placeholder.equals(this.placeholder);
        this.seenExpansion = (same && previous.seenExpansion)
                || (expansion != null && latch != null && latch.seen(this.placeholder));
        this.seenSkyblock = previous != null && previous.seenSkyblock;
        this.warnedUnused = same && previous.warnedUnused;
    }

    /** The scope for {@code player}'s wardrobe, or {@code null} if per-profile and no profile resolves. */
    public String scopeFor(Player player) {
        if (fromSkyblock()) {
            UUID id = skyblock.running() ? skyblock.active(player.getUniqueId()) : null;
            return id == null ? null : id.toString();
        }
        if (!perProfile()) {
            return GLOBAL;
        }
        if (!registered()) {
            // per-profile, but the expansion went away or never loaded this boot: refuse rather than share
            if (!warnedMissing) {
                warnedMissing = true;
                logger.warning("Wardrobes are per profile (" + placeholder + "), but that"
                        + " placeholder isn't available, so wardrobes stay closed until it is. Blank"
                        + " wardrobe.scope-placeholder in config.yml to use one wardrobe per player instead.");
            }
            return null;
        }
        warnedMissing = false;
        String resolved = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, placeholder);
        if (resolved != null) {
            resolved = resolved.trim();
            // still containing '%' means no expansion handled it
            if (!resolved.isEmpty() && !resolved.contains("%")) {
                return resolved;
            }
        }
        return null;
    }

    /**
     * Whether wardrobes are scoped per profile. Checked live rather than at enable, because expansions
     * register after plugins load, and latched once seen.
     */
    public boolean perProfile() {
        if (fromSkyblock()) {
            return true;
        }
        boolean registered = registered();
        seenExpansion = perProfile(registered, seenExpansion);
        if (registered && latch != null) {
            latch.remember(placeholder);
        }
        return seenExpansion;
    }

    /** Whether scopes are RoyalSkyblock's own profile ids, so its events can be matched to wardrobes. */
    public boolean usesRoyalSkyblockIds() {
        return fromSkyblock() || placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER);
    }

    /** Per-profile, but what names the profile isn't there: wardrobes stay closed until it is. */
    public boolean waitingForProfiles() {
        return fromSkyblock() ? !skyblock.running() : perProfile() && !registered();
    }

    // RoyalSkyblock answers, unless the owner chose another profile plugin's placeholder
    private boolean fromSkyblock() {
        if (otherProfilePlugin()) {
            return false;
        }
        if (!seenSkyblock && skyblock.running()) {
            seenSkyblock = true;
            boolean named = placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER);
            if (latch != null) {
                latch.remember(named ? placeholder : SKYBLOCK_PLACEHOLDER);   // it is compared as spelled
            }
            if (!warnedUnused && !named) {
                warnedUnused = true;
                logger.warning("wardrobe.scope-placeholder is "
                        + (placeholder.isEmpty() ? "blank" : "'" + placeholder + "'")
                        + ", but RoyalSkyblock is running: each profile has its own wardrobe.");
            }
        }
        return seenSkyblock;
    }

    // that needs PlaceholderAPI; wardrobes already kept by such a placeholder wait for it instead of changing hands
    private boolean otherProfilePlugin() {
        return expansion != null && !placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER)
                && (placeholderApi || seenExpansion);
    }

    static boolean perProfile(boolean registeredNow, boolean seenBefore) {
        return registeredNow || seenBefore;
    }

    // RoyalSkyblockApi, by reflection so RoyalSkyblock stays optional
    private static final class SkyblockApi implements Profiles {
        private final Method activeProfileId;

        SkyblockApi(Logger logger) {
            Method found = null;
            Plugin plugin = Bukkit.getPluginManager().getPlugin("RoyalSkyblock");
            if (plugin != null) {
                try {
                    found = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi", true,
                            plugin.getClass().getClassLoader()).getMethod("activeProfileId", UUID.class);
                } catch (ReflectiveOperationException | LinkageError tooOld) {
                    if (plugin.isEnabled()) {
                        logger.warning("This RoyalSkyblock can't tell RoyalWardrobe the active profile;"
                                + " update RoyalSkyblock.");
                    }
                }
            }
            this.activeProfileId = found;
        }

        @Override
        public boolean running() {
            return activeProfileId != null && Bukkit.getPluginManager().isPluginEnabled("RoyalSkyblock");
        }

        @Override
        public UUID active(UUID player) {
            try {
                return (UUID) activeProfileId.invoke(null, player);
            } catch (ReflectiveOperationException | ClassCastException e) {
                return null;
            }
        }
    }

    private boolean registered() {
        return placeholderApi && expansion != null
                && me.clip.placeholderapi.PlaceholderAPI.isRegistered(expansion);
    }

    // %royalskyblock_profile_id% -> "royalskyblock"
    static String expansionOf(String placeholder) {
        if (placeholder == null || !placeholder.startsWith("%")) {
            return null;
        }
        int underscore = placeholder.indexOf('_');
        if (underscore <= 1) {
            return null;
        }
        return placeholder.substring(1, underscore).toLowerCase(Locale.ROOT);
    }
}

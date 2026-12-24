package com.mystipixel.royalwardrobe.scope;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Locale;

/**
 * Decides which scope a player's wardrobe belongs to: the active-profile id when the scope placeholder's
 * PlaceholderAPI expansion is registered, otherwise one {@link #GLOBAL} wardrobe per player.
 *
 * <p>In per-profile mode an unresolved placeholder yields {@code null}, never {@link #GLOBAL}: the global
 * wardrobe is shared by every profile, so falling back to it would move gear between profiles. Per-profile
 * mode stays latched once the expansion has been seen, across restarts (see {@link ScopeLatch}).
 */
public final class ScopeResolver {

    public static final String GLOBAL = "global";

    private final boolean placeholderApi;
    private final String placeholder;
    private final String expansion;
    private final ScopeLatch latch;
    private boolean seenExpansion;
    private boolean warnedMissing;
    private final java.util.logging.Logger logger;

    /** {@code latch} keeps per-profile mode across restarts; null keeps it in memory only. */
    public ScopeResolver(String placeholder, ScopeResolver previous, ScopeLatch latch, java.util.logging.Logger logger) {
        this.placeholder = placeholder == null ? "" : placeholder.trim();
        this.expansion = expansionOf(this.placeholder);
        this.placeholderApi = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        this.latch = latch;
        this.logger = logger;
        // a reload with the same placeholder keeps the latch; so does a restart, through the file
        this.seenExpansion = (previous != null && previous.seenExpansion && previous.placeholder.equals(this.placeholder))
                || (expansion != null && latch != null && latch.seen(this.placeholder));
    }

    /** The scope for {@code player}'s wardrobe, or {@code null} if per-profile and no profile resolves. */
    public String scopeFor(Player player) {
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
     * register after plugins load, and latched once the expansion has been seen.
     */
    public boolean perProfile() {
        boolean registered = registered();
        seenExpansion = perProfile(registered, seenExpansion);
        if (registered && latch != null) {
            latch.remember(placeholder);
        }
        return seenExpansion;
    }

    /** Whether scopes are RoyalSkyblock's own profile ids, so its events can be matched to wardrobes. */
    public boolean usesRoyalSkyblockIds() {
        return placeholder.equalsIgnoreCase("%royalskyblock_profile_id%");
    }

    /** Per-profile, but the placeholder's expansion isn't registered: wardrobes stay closed until it is. */
    public boolean waitingForExpansion() {
        return perProfile() && !registered();
    }

    static boolean perProfile(boolean registeredNow, boolean seenBefore) {
        return registeredNow || seenBefore;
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

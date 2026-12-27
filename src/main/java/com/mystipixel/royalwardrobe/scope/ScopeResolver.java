package com.mystipixel.royalwardrobe.scope;

import com.mystipixel.royalcommon.profile.ProfileAnswer;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.Skyblock;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.logging.Logger;

/**
 * Decides which scope a player's wardrobe belongs to. {@link ProfileScope} is asked first: with RoyalSkyblock it
 * is the active profile's id, or nothing while that can't be told. Only on a server without RoyalSkyblock the
 * setting counts: another profile plugin's placeholder, or else one {@link #GLOBAL} wardrobe per player.
 *
 * <p>With such a placeholder a player it doesn't resolve for gets {@code null}, never {@link #GLOBAL}: the global
 * wardrobe is shared by every profile, so falling back to it would move gear between profiles. That stays so once
 * the placeholder has been seen, across restarts (see {@link ScopeLatch}).
 */
public final class ScopeResolver {

    public static final String GLOBAL = WardrobeStorage.PER_PLAYER;
    public static final String SKYBLOCK_PLACEHOLDER = "%royalskyblock_profile_id%";

    /** Why a player has no wardrobe right now. */
    public enum Closed {
        /** Their profile is still loading, or they have none. */
        NO_PROFILE,
        /** Their sets are being moved to another profile; it takes a moment. */
        MOVING,
        /** The profile plugin is missing or off; staff have to act. */
        UNAVAILABLE
    }

    private final ProfileScope profiles;
    private final boolean placeholderApi;
    private final String placeholder;
    // of another profile plugin; null when the setting names none
    private final String expansion;
    private final ScopeLatch latch;
    private final Logger logger;
    private boolean seenExpansion;
    private boolean warnedMissing;
    private boolean warnedUnused;

    /** {@code latch} keeps per-profile mode of another profile plugin across restarts; null keeps it in memory only. */
    public ScopeResolver(ProfileScope profiles, String placeholder, ScopeResolver previous, ScopeLatch latch,
                         Logger logger) {
        this(profiles, placeholder, previous, latch, logger, Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"));
    }

    ScopeResolver(ProfileScope profiles, String placeholder, ScopeResolver previous, ScopeLatch latch, Logger logger,
                  boolean placeholderApi) {
        this.profiles = profiles;
        this.placeholder = placeholder == null ? "" : placeholder.trim();
        this.expansion = isSkyblock(this.placeholder) ? null : expansionOf(this.placeholder);
        this.placeholderApi = placeholderApi;
        this.latch = latch;
        this.logger = logger;
        // a reload with the same placeholder keeps the latch; so does a restart, through the file
        boolean same = previous != null && previous.placeholder.equals(this.placeholder);
        this.seenExpansion = (same && previous.seenExpansion)
                || (expansion != null && latch != null && latch.seen(this.placeholder));
        this.warnedUnused = same && previous.warnedUnused;
    }

    public static boolean isSkyblock(String placeholder) {
        return placeholder != null && placeholder.trim().equalsIgnoreCase(SKYBLOCK_PLACEHOLDER);
    }

    /** The scope for {@code player}'s wardrobe, or {@code null} while there is none; see {@link #whyClosed}. */
    public String scopeFor(Player player) {
        ProfileAnswer answer = profiles.now(player.getUniqueId());
        if (answer.mode() != ProfileAnswer.Mode.PER_PLAYER) {
            warnUnused();
            return answer.ready() ? answer.key().scope() : null;
        }
        if (!otherPlugin()) {
            return answer.key().scope();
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

    /** Whether wardrobes are scoped per profile. */
    public boolean perProfile() {
        if (!profiles.isPerPlayer()) {
            warnUnused();
            return true;
        }
        return otherPlugin();
    }

    /** Why {@link #scopeFor} has no answer for this player. */
    public Closed whyClosed(Player player) {
        ProfileAnswer.Reason reason = profiles.now(player.getUniqueId()).reason();
        if (reason == null) {
            return otherPlugin() && !registered() ? Closed.UNAVAILABLE : Closed.NO_PROFILE;
        }
        if (reason == ProfileAnswer.Reason.PROFILE_LOADING) {
            return Closed.NO_PROFILE;
        }
        return reason.passing() ? Closed.MOVING : Closed.UNAVAILABLE;
    }

    // RoyalSkyblock is on this server, so the setting has no say
    private void warnUnused() {
        if (warnedUnused || isSkyblock(placeholder) || profiles.skyblock().state() != Skyblock.State.RUNNING) {
            return;
        }
        warnedUnused = true;
        logger.warning("wardrobe.scope-placeholder is " + (placeholder.isEmpty() ? "blank" : "'" + placeholder + "'")
                + ", but RoyalSkyblock is running: each profile has its own wardrobe, and the setting is not used."
                + (placeholder.isEmpty() ? "" : " Wardrobes saved under that placeholder before stay where they are;"
                + " see them with /wardrobe view <player> <its value>."));
    }

    // Checked live rather than at enable, because expansions register after plugins load, and latched once seen
    private boolean otherPlugin() {
        boolean registered = registered();
        seenExpansion = seenExpansion || registered;
        if (registered && latch != null) {
            latch.remember(placeholder);
        }
        return seenExpansion;
    }

    private boolean registered() {
        return placeholderApi && expansion != null
                && me.clip.placeholderapi.PlaceholderAPI.isRegistered(expansion);
    }

    // %myprofiles_current% -> "myprofiles"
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

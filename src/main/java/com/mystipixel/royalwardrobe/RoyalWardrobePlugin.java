package com.mystipixel.royalwardrobe;

import com.mystipixel.royalwardrobe.gui.SwapRules;
import com.mystipixel.royalwardrobe.gui.WardrobeMenu;
import com.mystipixel.royalwardrobe.message.MessageManager;
import com.mystipixel.royalwardrobe.gui.WardrobeMenuListener;
import com.mystipixel.royalwardrobe.gui.WardrobeSessions;
import com.mystipixel.royalcommon.config.MissingKeys;
import com.mystipixel.royalcommon.config.BadYamlException;
import com.mystipixel.royalcommon.config.ConfigFile;
import com.mystipixel.royalcommon.hooks.SkyblockSave;
import com.mystipixel.royalcommon.util.Startup;
import com.mystipixel.royalwardrobe.hooks.SkyblockEvents;
import com.mystipixel.royalwardrobe.scope.ScopeResolver;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import java.util.Locale;

import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * RoyalWardrobe: store armor sets and swap between them from a GUI. Scoped per RoyalSkyblock profile
 * when PlaceholderAPI resolves one (see {@link ScopeResolver}), otherwise one wardrobe per player.
 */
public final class RoyalWardrobePlugin extends JavaPlugin {

    // identifies the plugin, not the server, so it isn't configurable
    private static final int BSTATS_PLUGIN_ID = 32731;

    private WardrobeStorage storage;
    private ScopeResolver scopes;
    private com.mystipixel.royalwardrobe.scope.ScopeLatch scopeLatch;
    private WardrobeMenu menu;
    private WardrobeSessions sessions;
    private com.mystipixel.royalwardrobe.gui.TextInput textInput;
    private MessageManager messages;
    private org.bukkit.scheduler.BukkitTask heartbeatTask;
    private SkyblockSave skyblockSave;
    private ConfigFile config;
    private ConfigFile gui;

    @Override
    public void onEnable() {
        // a file with a typo must stop the start: on the shipped defaults a MySQL server would open an empty
        // local database, and gear stored there would be stranded once the typo is fixed
        try {
            this.config = ConfigFile.of(this, "config.yml").build();
            config.load();
            // without slots.max the limit is what the menu holds, which can be more than the shipped number
            MissingKeys.in(config).leaveOut("slots.max").applyAndLog();
            this.gui = ConfigFile.of(this, "gui/wardrobe.yml").build();
            gui.load();
            this.messages = new MessageManager(this);
        } catch (BadYamlException e) {
            Startup.fail(this, "RoyalWardrobe did not start", e);
            return;
        }
        this.skyblockSave = SkyblockSave.register(this);
        WardrobeStorage connecting = new WardrobeStorage(this);
        if (!connecting.connect()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        this.storage = connecting;
        reloadScopes();
        this.sessions = new WardrobeSessions(this);
        getServer().getPluginManager().registerEvents(sessions, this);
        this.textInput = new com.mystipixel.royalwardrobe.gui.TextInput(this, messages);
        getServer().getPluginManager().registerEvents(textInput, this);
        SwapRules swapRules = new SwapRules(System::currentTimeMillis);
        getServer().getPluginManager().registerEvents(swapRules, this);
        this.menu = new WardrobeMenu(this, textInput, swapRules);

        getServer().getPluginManager().registerEvents(new WardrobeMenuListener(this), this);
        if (getCommand("wardrobe") != null) {
            com.mystipixel.royalwardrobe.command.WardrobeCommand command =
                    new com.mystipixel.royalwardrobe.command.WardrobeCommand(this);
            getCommand("wardrobe").setExecutor(command);
            getCommand("wardrobe").setTabCompleter(command);
        }

        // keeps this server's claim on its players' wardrobes fresh for servers sharing the database, and
        // retries any release that failed
        long heartbeatTicks = WardrobeStorage.heartbeatInterval().toSeconds() * 20L;
        this.heartbeatTask = getServer().getScheduler().runTaskTimerAsynchronously(this,
                () -> storage.submit(storage::tick),
                heartbeatTicks, heartbeatTicks);
        getServer().getScheduler().runTaskTimer(this, sessions::runMoves, heartbeatTicks, heartbeatTicks);
        SkyblockEvents.register(this);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            var expansion = new com.mystipixel.royalwardrobe.hooks.WardrobeExpansion(this);
            expansion.register();
            getServer().getPluginManager().registerEvents(expansion, this);
        }

        setupMetrics();
        // expansions register after plugins enable, so per-profile mode is decided on each open instead
        getLogger().info("RoyalWardrobe enabled: capacity " + capacity() + " sets, per-profile when "
                + getConfig().getString("wardrobe.scope-placeholder", "") + " is available.");
    }

    @Override
    public void onDisable() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
        }
        if (textInput != null) {
            textInput.shutdown();
        }
        // the click listener is unregistered after this, so a menu left open would let its pieces be taken
        if (menu != null) {
            sessions.invalidateAll();
            sessions.flushFailedWrites();
        }
        if (storage != null) {
            // without RoyalSkyblock the server saves every player file after this; with it, only a save it
            // confirmed counts
            storage.shutdown(skyblockSave.canConfirm() && !skyblockSave.isActive());
        }
    }

    @Override
    public org.bukkit.configuration.file.FileConfiguration getConfig() {
        return config == null ? new org.bukkit.configuration.file.YamlConfiguration() : config.yaml();
    }

    @Override
    public void reloadConfig() {
        if (config != null) {
            config.reload();
        }
    }

    @Override
    public void saveDefaultConfig() {
        // ConfigFile.load() copies it out
    }

    /** {@code config.yml} and {@code gui/wardrobe.yml}, for the reload command. */
    public java.util.List<ConfigFile> configFiles() {
        return java.util.List.of(config, gui, messages.file());
    }

    /** The menu file in use. */
    public org.bukkit.configuration.file.YamlConfiguration gui() {
        return gui.yaml();
    }

    /** Number of set slots in the wardrobe menu (the mask's content region). */
    public int capacity() {
        return menu != null ? menu.capacity() : 0;
    }

    public WardrobeStorage storage() {
        return storage;
    }

    /** Re-read wardrobe.scope-placeholder. Open wardrobes must be closed first: their scope may change. */
    public void reloadScopes() {
        if (scopeLatch == null) {
            scopeLatch = new com.mystipixel.royalwardrobe.scope.ScopeLatch(
                    getDataFolder().toPath().resolve("per-profile-scope.txt"), getLogger());
        }
        this.scopes = new ScopeResolver(getConfig().getString("wardrobe.scope-placeholder", "%royalskyblock_profile_id%"),
                scopes, scopeLatch, getLogger());   // keep per-profile mode latched across reloads and restarts
    }

    public ScopeResolver scopes() {
        return scopes;
    }

    public MessageManager messages() {
        return messages;
    }

    public WardrobeMenu menu() {
        return menu;
    }

    public WardrobeSessions sessions() {
        return sessions;
    }

    /** Saves a player's RoyalSkyblock profile on request; does nothing without RoyalSkyblock. */
    public SkyblockSave skyblockSave() {
        return skyblockSave;
    }

    // opt out globally in plugins/bStats/config.yml
    private void setupMetrics() {
        Metrics metrics = new Metrics(this, BSTATS_PLUGIN_ID);
        metrics.addCustomChart(new SimplePie("storage_backend",
                () -> getConfig().getString("storage.type", "SQLITE").toUpperCase(Locale.ROOT)));
        metrics.addCustomChart(new SimplePie("wardrobe_capacity", () -> String.valueOf(capacity())));
        metrics.addCustomChart(new SimplePie("scope",
                () -> scopes.perProfile() ? "per-profile" : "per-player"));
    }

}

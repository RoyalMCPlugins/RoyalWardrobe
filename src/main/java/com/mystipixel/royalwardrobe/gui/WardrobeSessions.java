package com.mystipixel.royalwardrobe.gui;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.storage.FailedWrites;
import com.mystipixel.royalwardrobe.storage.RecoveryFile;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The one live copy of each online player's wardrobe. Every path (menu, commands, rename) must use it:
 * a second copy goes stale and lets a set's pieces be taken twice.
 *
 * <p>Main-thread only. Loads go through the storage writer thread, so they queue behind earlier writes.
 */
public final class WardrobeSessions implements Listener {

    /**
     * Why a wardrobe could not be opened. BUSY: another server sharing the database is still saving it.
     * The last three are found when a load finishes, after the request that started it: PROFILE_CHANGED,
     * the player switched profile meanwhile, so the loaded sets belong to a profile they no longer play;
     * SAVE_PENDING, a write queued before the load failed, so the loaded rows are older than the player's
     * gear; DEAD, the player died, and gear put on them now would be lost on respawn.
     */
    public enum LoadFailure { UNREADABLE, BUSY, PROFILE_CHANGED, SAVE_PENDING, DEAD }

    /** A player's live wardrobe for one scope. */
    public record Session(UUID owner, String scope, WardrobeData data) {
    }

    private static final class PendingLoad {
        private final String scope;
        private final int capacity;
        private final List<Consumer<Session>> ready = new ArrayList<>();
        private final List<Consumer<LoadFailure>> failed = new ArrayList<>();
        // set on quit: a load still waiting must not claim a player this server has already released
        private volatile boolean cancelled;

        private PendingLoad(String scope, int capacity) {
            this.scope = scope;
            this.capacity = capacity;
        }
    }

    private static final long RETRY_FIRST_TICKS = 100L;
    private static final long RETRY_MAX_TICKS = 1200L;

    private final RoyalWardrobePlugin plugin;
    private final Map<UUID, Session> live = new HashMap<>();
    private final Map<UUID, PendingLoad> loading = new HashMap<>();
    private final FailedWrites failedWrites = new FailedWrites();
    private final Set<FailedWrites.Key> retrying = new HashSet<>();

    public WardrobeSessions(RoyalWardrobePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Run {@code ready} with the player's live wardrobe for {@code scope}, loading it first if needed.
     * {@code failed} runs instead when the wardrobe can't be read. Both run on the main thread, and
     * neither runs if the player has left by then.
     */
    public void with(Player player, String scope, int capacity, Consumer<Session> ready, Consumer<LoadFailure> failed) {
        UUID id = player.getUniqueId();
        Session current = live.get(id);
        if (current != null) {
            if (current.scope().equals(scope) && current.data().capacity() >= capacity) {
                ready.accept(current);
                return;
            }
            // profile switched or the menu grew: close any menu still editing the old copy
            closeMenuFor(player, current.data());
            live.remove(id);
        }

        PendingLoad pending = loading.get(id);
        if (pending == null || !pending.scope.equals(scope) || pending.capacity != capacity) {
            if (pending != null) {
                pending.cancelled = true;        // replaced: it must not mark the player active after a quit
            }
            pending = new PendingLoad(scope, capacity);
            loading.put(id, pending);
            startLoad(id, pending);
        }
        pending.ready.add(ready);
        pending.failed.add(failed);
    }

    // waits for the server the player came from (off both the main and the writer thread), then loads
    // on the writer thread, behind this server's own earlier writes
    private void startLoad(UUID id, PendingLoad pending) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            WardrobeStorage.Claim claim = plugin.storage().awaitHandoff(id);
            if (claim != WardrobeStorage.Claim.READY) {
                finishLoad(id, pending, null, claim == WardrobeStorage.Claim.BUSY ? LoadFailure.BUSY : LoadFailure.UNREADABLE);
                return;
            }
            if (pending.cancelled || !plugin.isEnabled()) {
                return;
            }
            plugin.storage().submit(() -> {
                // the quit's release is queued behind this check, so a cancelled load never marks them active
                if (pending.cancelled || !plugin.isEnabled()) {
                    return;
                }
                WardrobeData data = plugin.storage().load(id, pending.scope, pending.capacity);
                finishLoad(id, pending, data, LoadFailure.UNREADABLE);
            });
        });
    }

    private void finishLoad(UUID id, PendingLoad pending, WardrobeData data, LoadFailure failure) {
        if (!plugin.isEnabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (loading.get(id) != pending) {
                    return;                      // superseded by a quit, a reload or another scope
                }
                loading.remove(id);
                Player player = plugin.getServer().getPlayer(id);
                if (player == null) {
                    // asked for while they were leaving, after their release: the load claimed them again
                    releaseIfGone(id);
                    return;
                }
                if (data == null) {
                    pending.failed.forEach(callback -> callback.accept(failure));
                    return;
                }
                // the request was checked a tick or more ago; what it asked for may no longer be safe to do
                LoadFailure stale = staleReason(pending.scope, plugin.scopes().scopeFor(player),
                        hasUnsavedWrites(id, pending.scope), player.isDead());
                if (stale == LoadFailure.PROFILE_CHANGED || stale == LoadFailure.SAVE_PENDING) {
                    pending.failed.forEach(callback -> callback.accept(stale));
                    return;                      // not kept: the next request loads afresh
                }
                Session session = new Session(id, pending.scope, data);
                live.put(id, session);
                if (stale != null) {
                    pending.failed.forEach(callback -> callback.accept(stale));
                    return;
                }
                pending.ready.forEach(callback -> callback.accept(session));
        });
    }

    /**
     * Why a finished load must not run the requests waiting on it, or null if they may run. A profile
     * switch or a failed write makes the loaded copy unusable; a dead player only makes this moment wrong.
     */
    static LoadFailure staleReason(String loadedScope, String currentScope, boolean unsavedWrites, boolean dead) {
        if (!loadedScope.equals(currentScope)) {
            return LoadFailure.PROFILE_CHANGED;
        }
        if (unsavedWrites) {
            return LoadFailure.SAVE_PENDING;
        }
        if (dead) {
            return LoadFailure.DEAD;
        }
        return null;
    }

    /** The live copy for this scope, or null when none is loaded. */
    public WardrobeData liveData(UUID owner, String scope) {
        Session session = live.get(owner);
        return session != null && session.scope().equals(scope) ? session.data() : null;
    }

    /** Load a wardrobe ahead of use. Does nothing while a change to it isn't saved. */
    public void preload(Player player, String scope, int capacity, Consumer<LoadFailure> failed) {
        if (!hasUnsavedWrites(player.getUniqueId(), scope) && loading.get(player.getUniqueId()) == null) {
            with(player, scope, capacity, session -> { }, failed);
        }
    }

    /** Whether {@code data} is still the live copy. A callback that outlived its session must not write. */
    public boolean isLive(UUID owner, WardrobeData data) {
        Session session = live.get(owner);
        return session != null && session.data() == data;
    }

    /** Close every open wardrobe and forget every live copy, e.g. before the menu's shape changes. */
    public void invalidateAll() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof WardrobeHolder
                    || player.getOpenInventory().getTopInventory().getHolder() instanceof WardrobeViewHolder) {
                player.closeInventory();
            }
        }
        live.clear();
        // dropped loads must not mark a player active after they quit, or the heartbeat keeps the claim
        loading.values().forEach(pending -> pending.cancelled = true);
        loading.clear();
    }

    /** Forget a player's live wardrobe and any load on its way, closing the menu first. */
    public void drop(UUID owner) {
        Session session = live.remove(owner);
        Player player = plugin.getServer().getPlayer(owner);
        if (session != null && player != null) {
            closeMenuFor(player, session.data());
        }
        PendingLoad pending = loading.remove(owner);
        if (pending != null) {
            pending.cancelled = true;
        }
    }

    /** The live copy belongs to the profile the player just left. */
    public void profileSwitched(Player player) {
        Session session = live.get(player.getUniqueId());
        if (session != null && !session.scope().equals(plugin.scopes().scopeFor(player))) {
            drop(player.getUniqueId());
        }
    }

    /** Remember to move (or delete) a whole wardrobe because its profile changed hands, and start on it. */
    public void move(RecoveryFile.Move move) {
        plugin.storage().addMove(move);
        runMoves();
    }

    /**
     * Try the outstanding moves. The live copies go first, in the same tick the moves are queued: a copy
     * loaded before a move would have its next save refused.
     */
    public void runMoves() {
        java.util.List<RecoveryFile.Move> moves = plugin.storage().moves();
        if (moves.isEmpty()) {
            return;
        }
        for (RecoveryFile.Move move : moves) {
            dropScope(move.fromOwner(), move.fromScope());
            if (move.toOwner() != null) {
                dropScope(move.toOwner(), move.toScope());
            }
        }
        plugin.storage().submit(() -> plugin.storage().runMoves(moves, (move, sets) -> {
            if (sets > 0 && move.toOwner() != null && plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Player player = plugin.getServer().getPlayer(move.toOwner());
                    if (player != null) {
                        plugin.menu().notifyMoved(player, sets);
                    }
                });
            }
        }));
    }

    private void dropScope(UUID owner, String scope) {
        Session session = live.get(owner);
        PendingLoad pending = loading.get(owner);
        if ((session != null && session.scope().equals(scope)) || (pending != null && pending.scope.equals(scope))) {
            drop(owner);
        }
    }

    private static void closeMenuFor(Player player, WardrobeData data) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof WardrobeHolder holder
                && holder.data() == data) {
            player.closeInventory();
        }
    }

    /** Whether a failed write for this wardrobe is still being retried; it must not be loaded or changed until then. */
    public boolean hasUnsavedWrites(UUID owner, String scope) {
        return failedWrites.isPending(new FailedWrites.Key(owner, scope));
    }

    /**
     * Record slots whose write failed and keep rewriting them from {@code data} until one commits.
     * The player's gear already matches {@code data}, so the table is rolled forward, not the player back.
     */
    public void writeFailed(UUID owner, String scope, WardrobeData data, int... indexes) {
        FailedWrites.Key key = failedWrites.failed(owner, scope, data, indexes);
        Player player = plugin.getServer().getPlayer(owner);
        if (player != null) {
            closeMenuFor(player, data);
        }
        scheduleRetry(key);
    }

    private void scheduleRetry(FailedWrites.Key key) {
        if (!retrying.add(key)) {
            return;                              // the retry in flight reschedules itself if still needed
        }
        int doublings = Math.min(failedWrites.failures(key) - 1, 4);
        long delay = Math.min(RETRY_MAX_TICKS, RETRY_FIRST_TICKS << doublings);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> retry(key), delay);
    }

    private void retry(FailedWrites.Key key) {
        FailedWrites.Retry retry = failedWrites.retry(key);
        plugin.storage().save(key.owner(), key.scope(), retry.writes(), WardrobeStorage.Change.RETRY, result -> {
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                retrying.remove(key);
                if (result == WardrobeStorage.SaveResult.CONFLICT) {
                    // another server owns newer data now; storage logged the refused slots
                    failedWrites.discard(key);
                    settle(key);
                    Session session = live.get(key.owner());
                    if (session != null && session.scope().equals(key.scope())) {
                        changedElsewhere(key.owner(), session.data());
                    }
                    releaseIfGone(key.owner());
                    return;
                }
                if (result == WardrobeStorage.SaveResult.SAVED) {
                    failedWrites.saved(retry);
                } else {
                    failedWrites.retryFailed(retry);
                }
                if (failedWrites.isPending(key)) {
                    if (plugin.storage().needsPlayerSave(key.owner(), key.scope())) {
                        plugin.menu().savePlayerSoon(key.owner());   // the last one failed or left the cursor out
                    }
                    scheduleRetry(key);
                    return;
                }
                settle(key);
                plugin.getLogger().info("Saved wardrobe " + key.owner() + "/" + key.scope() + " after an earlier failed write.");
                Player player = plugin.getServer().getPlayer(key.owner());
                if (player != null) {
                    plugin.menu().notifySaved(player);
                    // the table caught up with the player's gear; the player's own save must follow
                    plugin.menu().savePlayerSoon(key.owner());
                } else {
                    releaseIfGone(key.owner());
                }
            });
        });
    }

    /**
     * A save was refused because another server changed this wardrobe after it was loaded here. The
     * live copy is stale: close the menu, forget it and tell the player, so the next open reloads.
     */
    public void changedElsewhere(UUID owner, WardrobeData data) {
        Session session = live.get(owner);
        if (session != null && session.data() == data) {
            live.remove(owner);
        }
        Player player = plugin.getServer().getPlayer(owner);
        if (player != null) {
            closeMenuFor(player, data);
            plugin.menu().notifyChangedElsewhere(player);
        }
    }

    // once nothing for this player is left to write, another server sharing the database may load them
    private void releaseIfGone(UUID owner) {
        if (plugin.getServer().getPlayer(owner) == null && !failedWrites.hasOwner(owner)) {
            plugin.storage().submit(() -> plugin.storage().release(owner));
        }
    }

    /**
     * Queue one last write of every wardrobe still behind its player, then release every player whose
     * wardrobe is fully saved. Call on disable, before storage drains.
     */
    public void flushFailedWrites() {
        Set<UUID> owners = new HashSet<>();
        for (FailedWrites.Key key : failedWrites.keys()) {
            owners.add(key.owner());
            FailedWrites.Retry retry = failedWrites.retry(key);
            plugin.storage().save(key.owner(), key.scope(), retry.writes(), WardrobeStorage.Change.RETRY, result -> {
                if (result != WardrobeStorage.SaveResult.FAILED) {
                    plugin.storage().settled(key.owner(), key.scope());
                }
            });
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            plugin.menu().saveLeavingPlayer(player);
            owners.add(player.getUniqueId());
        }
        // behind every flush: storage keeps back any owner with a write that still failed
        for (UUID owner : owners) {
            plugin.storage().submit(() -> plugin.storage().release(owner));
        }
    }

    // queued, so it lands on the writer behind the save that settled the key
    private void settle(FailedWrites.Key key) {
        plugin.storage().submit(() -> plugin.storage().settled(key.owner(), key.scope()));
    }

    /**
     * Writes are already queued per action, so a quit drops the memory and, behind those writes,
     * lets another server load the wardrobe. A write still being retried holds that back until it lands.
     */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        plugin.menu().saveLeavingPlayer(event.getPlayer());
        live.remove(id);
        PendingLoad pending = loading.remove(id);
        if (pending != null) {
            pending.cancelled = true;
        }
        if (!failedWrites.hasOwner(id)) {
            plugin.storage().submit(() -> plugin.storage().release(id));
        }
    }
}

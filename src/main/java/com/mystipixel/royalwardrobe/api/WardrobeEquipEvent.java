package com.mystipixel.royalwardrobe.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jetbrains.annotations.NotNull;

/**
 * A player is about to put on a saved set, change to another one, or take theirs off. Fired on the main
 * thread before anything moves; cancelling it leaves everything as it is, and telling the player why is up
 * to the plugin that cancelled. Storing worn armor as a new set moves nothing and doesn't fire it.
 */
public final class WardrobeEquipEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final int fromSlot;
    private final int toSlot;
    private boolean cancelled;

    public WardrobeEquipEvent(@NotNull Player player, int fromSlot, int toSlot) {
        super(player);
        this.fromSlot = fromSlot;
        this.toSlot = toSlot;
    }

    /** The wardrobe slot of the set being taken off, from 1; 0 when no saved set is worn. */
    public int getFromSlot() {
        return fromSlot;
    }

    /** The wardrobe slot of the set being put on, from 1; 0 when the worn set is only taken off. */
    public int getToSlot() {
        return toSlot;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}

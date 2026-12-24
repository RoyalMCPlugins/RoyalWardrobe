package com.mystipixel.royalwardrobe.gui;

import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** An admin's read-only look at someone's wardrobe. Everything in it is a copy, so no click may take anything. */
public final class WardrobeViewHolder implements InventoryHolder {

    private final String ownerName;
    private final WardrobeData data;
    private final ArmorSet worn;
    private int page;
    private Inventory inventory;

    /** @param worn what the owner wears, for the active set; empty when they are offline */
    WardrobeViewHolder(String ownerName, WardrobeData data, ArmorSet worn) {
        this.ownerName = ownerName;
        this.data = data;
        this.worn = worn;
    }

    String ownerName() {
        return ownerName;
    }

    WardrobeData data() {
        return data;
    }

    ArmorSet worn() {
        return worn;
    }

    int page() {
        return page;
    }

    void show(int page, Inventory inventory) {
        this.page = page;
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}

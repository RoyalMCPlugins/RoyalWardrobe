package com.willfp.ecoitems.items;

import com.willfp.libreforge.Holder;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** Stand-in with the members the wardrobe reads from the real class (2026.51). */
public final class EcoItemFinder {

    public static final EcoItemFinder INSTANCE = new EcoItemFinder();

    public static List<Holder> found = List.of();
    public static ItemStack asked;

    public List<Holder> find(ItemStack item) {
        asked = item;
        return found;
    }
}

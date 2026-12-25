package com.willfp.ecoarmor.sets;

import org.bukkit.inventory.ItemStack;

/** Stand-in with the members the wardrobe reads from the real class (libreforge, EcoArmor and EcoItems 2026.30 to 2026.51). */
public final class ArmorUtils {

    public static ArmorSet set;
    public static boolean advanced;

    private ArmorUtils() {
    }

    public static ArmorSet getSetOnItem(ItemStack item) {
        return set;
    }

    public static boolean isAdvanced(ItemStack item) {
        return advanced;
    }
}

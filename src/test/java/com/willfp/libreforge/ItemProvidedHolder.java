package com.willfp.libreforge;

import org.bukkit.inventory.ItemStack;

/** Stand-in with the members the wardrobe reads from the real class (libreforge, EcoArmor and EcoItems 2026.30 to 2026.51). */
public class ItemProvidedHolder extends SimpleProvidedHolder {

    public ItemProvidedHolder(Holder holder, ItemStack provider) {
        super(holder);
    }
}

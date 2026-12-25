package com.willfp.ecoarmor.sets;

import com.willfp.libreforge.Holder;
import com.willfp.libreforge.ItemProvidedHolder;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** Stand-in with the members the wardrobe reads from the real class (libreforge, EcoArmor and EcoItems 2026.30 to 2026.51). */
public final class ArmorSet {

    public final List<String> whole;
    public final List<String> advanced;
    public final List<String> piece;

    public ArmorSet(List<String> whole, List<String> advanced, List<String> piece) {
        this.whole = whole;
        this.advanced = advanced;
        this.piece = piece;
    }

    public Holder getRegularHolder() {
        return () -> whole;
    }

    public Holder getAdvancedHolder() {
        return () -> advanced;
    }

    public ItemProvidedHolder getSpecificHolder(ItemStack item) {
        return piece == null ? null : new ItemProvidedHolder(() -> piece, item);
    }
}

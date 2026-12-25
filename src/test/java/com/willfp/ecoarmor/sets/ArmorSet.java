package com.willfp.ecoarmor.sets;

import com.willfp.libreforge.Holder;
import com.willfp.libreforge.ItemProvidedHolder;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** Stand-in with the members the wardrobe reads from the real class (2026.51). */
public final class ArmorSet {

    public int wholeChecks;

    public final List<String> whole;
    public final List<String> advanced;
    public final List<String> piece;
    private final Holder regularHolder;
    private final Holder advancedHolder;

    public ArmorSet(List<String> whole, List<String> advanced, List<String> piece) {
        this.whole = whole;
        this.advanced = advanced;
        this.piece = piece;
        this.regularHolder = () -> {
            wholeChecks++;
            return whole;
        };
        this.advancedHolder = () -> advanced;
    }

    public Holder getRegularHolder() {
        return regularHolder;
    }

    public Holder getAdvancedHolder() {
        return advancedHolder;
    }

    public ItemProvidedHolder getSpecificHolder(ItemStack item) {
        return piece == null ? null : new ItemProvidedHolder(() -> piece, item);
    }
}

package com.mystipixel.royalwardrobe.wardrobe;

import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;

import java.io.ByteArrayInputStream;
import java.util.Base64;

/**
 * Serializes an {@link ArmorSet}'s four pieces to text and back, empty slots included. New rows are
 * {@code v2:} and Base64 of Paper's own item format, which the game upgrades to newer versions. Rows from
 * before that are Base64 of Bukkit's object stream; they stay readable and change only when written again.
 */
public final class ItemCodec {

    private ItemCodec() {
    }

    private static final String V2 = "v2:";

    public static String encode(ItemStack[] pieces) {
        try {
            return V2 + Base64.getEncoder().encodeToString(
                    ItemStack.serializeItemsAsBytes(new ArmorSet(pieces).pieces()));
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialize armor set", e);
        }
    }

    public static ItemStack[] decode(String base64) {
        ItemStack[] pieces = new ItemStack[ArmorSet.SIZE];
        if (base64 == null || base64.isBlank()) {
            return pieces;
        }
        if (base64.startsWith(V2)) {
            ItemStack[] read = ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(base64.substring(V2.length())));
            for (int i = 0; i < Math.min(ArmorSet.SIZE, read.length); i++) {
                pieces[i] = read[i] == null || read[i].isEmpty() ? null : read[i];
            }
            return pieces;
        }
        byte[] data = Base64.getDecoder().decode(base64);
        try (BukkitObjectInputStream in = new BukkitObjectInputStream(new ByteArrayInputStream(data))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                ItemStack piece = (ItemStack) in.readObject();
                if (i < ArmorSet.SIZE) {
                    pieces[i] = piece;
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not deserialize armor set", e);
        }
        return pieces;
    }
}

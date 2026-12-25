package com.willfp.libreforge;

import org.bukkit.entity.Player;

import java.util.List;

/** Stand-in with the members the wardrobe reads from the real class (libreforge, EcoArmor and EcoItems 2026.30 to 2026.51). */
public interface ProvidedHolder {

    Holder getHolder();

    default List<String> getNotMetLines(Player player) {
        return getHolder().unmet();
    }
}

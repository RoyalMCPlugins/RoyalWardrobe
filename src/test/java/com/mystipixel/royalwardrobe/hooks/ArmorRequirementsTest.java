package com.mystipixel.royalwardrobe.hooks;

import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.willfp.ecoarmor.sets.ArmorUtils;
import com.willfp.ecoitems.items.EcoItemFinder;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArmorRequirementsTest {

    private final Server server = mock(Server.class);
    private final PluginManager plugins = mock(PluginManager.class);
    private final Player player = mock(Player.class);
    private final Logger logger = mock(Logger.class);
    private ArmorRequirements requirements;

    @BeforeEach
    void setUp() {
        when(server.getPluginManager()).thenReturn(plugins);
        requirements = new ArmorRequirements(server, logger);
    }

    @AfterEach
    void clear() {
        ArmorUtils.set = null;
        ArmorUtils.advanced = false;
        EcoItemFinder.found = List.of();
    }

    @Test
    void withoutThePluginsNothingIsMissing() {
        ArmorUtils.set = new com.willfp.ecoarmor.sets.ArmorSet(List.of("Combat 20"), List.of(), List.of());
        assertEquals(List.of(), requirements.unmet(player, worn(1)));
        verify(logger, never()).warning(anyString());
    }

    @Test
    void aLineOfTheWholeSetIsListedOnce() {
        install("EcoArmor");
        ArmorUtils.set = new com.willfp.ecoarmor.sets.ArmorSet(List.of("§cCombat 20"), List.of("Mage 5"),
                List.of("Mining 3", " "));
        assertEquals(List.of("&cCombat 20", "Mining 3"), requirements.unmet(player, worn(4)));
        ArmorUtils.advanced = true;
        assertEquals(List.of("Mage 5", "Mining 3"), requirements.unmet(player, worn(4)));
    }

    @Test
    void aPieceWithoutRequirementsOfItsOwnIsFine() {
        install("EcoArmor");
        ArmorUtils.set = new com.willfp.ecoarmor.sets.ArmorSet(List.of(), List.of(), null);
        assertEquals(List.of(), requirements.unmet(player, worn(4)));
    }

    @Test
    void ecoItemsArmorIsReadToo() {
        install("EcoItems");
        EcoItemFinder.found = List.of(() -> List.of("Farming 10"));
        assertEquals(List.of("Farming 10"), requirements.unmet(player, worn(2)));
    }

    @Test
    void aFailingRequirementLeavesTheOthersAndIsLoggedOnce() {
        install("EcoArmor");
        install("EcoItems");
        ArmorUtils.set = new com.willfp.ecoarmor.sets.ArmorSet(null, List.of(), List.of());
        EcoItemFinder.found = List.of(() -> List.of("Farming 10"));
        assertEquals(List.of("Farming 10"), requirements.unmet(player, worn(4)));
        verify(logger).log(any(), anyString(), any(Throwable.class));
    }

    private void install(String name) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugins.getPlugin(name)).thenReturn(plugin);
    }

    private static ArmorSet worn(int pieces) {
        ItemStack[] items = new ItemStack[ArmorSet.SIZE];
        for (int i = 0; i < pieces; i++) {
            items[i] = mock(ItemStack.class);
            when(items[i].clone()).thenReturn(items[i]);
        }
        ArmorSet set = mock(ArmorSet.class);
        when(set.pieces()).thenReturn(items);
        return set;
    }
}
